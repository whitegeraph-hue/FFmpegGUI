package com.cuscus.ffmpeggui.core.preview

import com.cuscus.ffmpeggui.core.model.SpeedCurve
import com.cuscus.ffmpeggui.core.model.Transition
import com.cuscus.ffmpeggui.core.preview.PreviewTimeline.SegmentTiming
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One clip of the playing sequence, as the session holds it: what to load, how
 * long it is, and everything the editor can do to it that is not the engine's
 * business (speed, direction, pitch, level, fades, the transition after it).
 */
data class SessionClip(
    val clip: SinkClip,
    /** How much of the file this clip uses. */
    val lengthMs: Long,
    val speed: Float = 1f,
    val reversed: Boolean = false,
    val curve: SpeedCurve? = null,
    val keepPitch: Boolean = true,
    val gain: Float = 1f,
    val fadeInSeconds: Float = 0f,
    val fadeOutSeconds: Float = 0f,
    /** How this clip gives way to the next one. */
    val transition: Transition? = null,
)

/**
 * Where the picture is, at one instant, in every way the editor asks about it:
 * which clip, where in that clip's file, how far through its fade, and whether a
 * transition is handing over to the next clip right now.
 */
data class SessionSnapshot(
    val segment: Int = 0,
    val mediaMs: Long = 0L,
    /** Where the loaded clip is in its own file. */
    val fileMs: Long = 0L,
    /** How far into this clip's played length the playhead is, 0..1. */
    val progress: Float = 0f,
    /** The clip's own fade level, 0..1. */
    val fadeLevel: Float = 1f,
    val transition: Transition? = null,
    /** How far through the overlap, 0..1; 0 when no transition is running. */
    val transitionProgress: Float = 0f,
    /** The clip coming in, or -1. */
    val incoming: Int = -1,
    val incomingFileMs: Long = 0L,
    val finished: Boolean = false,
)

/**
 * How many frames a second the preview aims for.
 *
 * He asked for this to be automatic and adjustable by hand, so both are here and
 * neither is a cap hidden in an engine: [Automatic] follows what the machine
 * actually manages, [Manual] takes his number within what the engine can do.
 */
sealed interface Cadence {

    /** Follow the machine, between the ladder's rungs. */
    data object Automatic : Cadence

    /** His number, in frames a second. */
    data class Manual(val fps: Float) : Cadence

    /**
     * The rate to aim for now. [measured] is what the sink reported it is
     * managing, [ceiling] is the engine's own limit (0 when it has none).
     */
    fun target(measured: Float, ceiling: Float = 0f): Float {
        val top = if (ceiling > 0f) ceiling else STEPS.last()
        return when (this) {
            is Manual -> fps.coerceIn(minOf(STEPS.last(), top), top)
            Automatic -> {
                // Step down to the highest rung the machine can hold, with a little
                // headroom: aiming exactly at what it manages leaves no room for the
                // frame that arrives during a seek or a transition.
                val room = if (measured > 0f) measured * HEADROOM else top
                // Below the slowest rung, the honest answer is the rate the machine
                // really holds, not the ladder's floor: a preview showing four frames a
                // second that says fifteen is the flattery this ladder exists to avoid.
                STEPS.firstOrNull { it <= room && it <= top }
                    ?: if (measured > 0f) minOf(STEPS.last(), measured) else STEPS.last()
            }
        }
    }

    companion object {
        /** The rungs the automatic cadence may land on, fastest first. */
        val STEPS = listOf(60f, 48f, 30f, 24f, 15f)

        /** How much of what the machine manages to aim at. */
        const val HEADROOM = 0.9f
    }
}

/**
 * The part of the preview that is the same on every platform: the sequence, the
 * clock, the fades, the transition handover and the cadence. It talks to an
 * engine only through [PreviewSink].
 *
 * The engine is told what to play; it is never told what the timeline looks like.
 * That is why the phone and the laptop behave the same way: the rules live here,
 * and a missing engine feature ([SinkCapabilities]) changes which rung is used,
 * not what the picture is supposed to be.
 */
class PreviewSession(
    private val sink: PreviewSink,
    clips: List<SessionClip>,
    val speed: Float = 1f,
    var cadence: Cadence = Cadence.Automatic,
) {
    private var clips: List<SessionClip> = clips

    private var timings: List<SegmentTiming> = timingsOf(clips)

    private var timeline = PreviewTimeline(timings, speed)

    private var starts: List<Long> = startsOf(timings)

    private var segment: Int = 0
    private var loaded: Int = -1
    private var playing: Boolean = false

    /** Where the picture is, in output time, while the preview plays. */
    private var outputClockMs: Double = 0.0

    /** True when the picture is shown by seeking from frame to frame rather than played. */
    var stepping: Boolean = false
        private set

    private var lastStepNanos = 0L
    private var lastSeekNanos = 0L
    private var appliedRate = Float.NaN

    // The ladder's own state: what the engine has dropped, and the rung held.
    private var statsNanos = 0L
    private var measured = 0f
    private var heldRung = 0f
    private var downReads = 0
    private var upReads = 0
    // Two things can go wrong, and each is counted on its own: the engine throwing frames
    // away, and the picture arriving late. One being healthy does not excuse the other.
    private var dropBad = 0
    private var dropGood = 0
    private var dropping = false
    private var lateBad = 0
    private var lateGood = 0
    private var late = false
    // Whether the picture is keeping time: the clock's own progress against the wall.
    private var clockWallNanos = 0L
    private var clockStartMs = 0.0
    /** When the clock and the engine were last compared for the report (see onTickReport). */
    private var reportNanos = 0L

    /**
     * Told about once a second how the clock and the engine compare while the preview
     * plays, and whether the engine had to be moved: the line a run reads to know the
     * picture is not being rewound. Nothing the preview does depends on it.
     */
    var onTickReport: ((clockMs: Long, engineMs: Long, gapMs: Long, sought: Boolean) -> Unit)? = null

    /** Length of the playing sequence, before speed. */
    val mediaDurationMs: Long get() = timeline.mediaDurationMs

    /** The whole sequence with the speed applied: what the editor's clock counts. */
    val outputDurationMs: Long get() = timeline.outputDurationMs

    fun setSequence(newClips: List<SessionClip>) {
        // A session is made empty and told its sequence afterwards, so everything
        // worked out from the clips is worked out again here, not only the list.
        clips = newClips
        timings = timingsOf(newClips)
        timeline = PreviewTimeline(timings, speed)
        starts = startsOf(timings)
        loaded = -1
        segment = 0
        if (sink.capabilities.preloadsSequence) sink.prepareSequence(newClips.map { it.clip }, heads())
        seekToMedia(0L)
    }

    private fun timingsOf(clips: List<SessionClip>): List<SegmentTiming> = clips.map {
        SegmentTiming(
            lengthMs = it.lengthMs,
            speed = it.speed,
            reversed = it.reversed,
            curve = it.curve,
            keepPitch = it.keepPitch,
            transition = it.transition,
        )
    }

    /** Where each segment starts in the sequence, before speed. */
    private fun startsOf(timings: List<SegmentTiming>): List<Long> =
        timings.map { it.lengthMs }.runningFold(0L) { sum, length -> sum + length }.dropLast(1)

    /**
     * Puts the playhead at [mediaMs] of the sequence and makes the engine match:
     * load the clip if it changed, seek inside it, and set its rate and level.
     */
    fun seekToMedia(mediaMs: Long) {
        if (clips.isEmpty()) return
        val clamped = mediaMs.coerceIn(0L, mediaDurationMs)
        val index = starts.indexOfLast { it <= clamped }.coerceAtLeast(0).coerceAtMost(clips.lastIndex)
        segment = index
        val clip = clips[index]
        val consumed = (clamped - starts[index]).coerceIn(0L, clip.lengthMs)
        val fileMs = clip.clip.inMs + consumed
        if (loaded != index) {
            sink.prepare(clip.clip)
            loaded = index
        }
        sink.seekTo(fileMs)
        val rate = timeline.rate(index)
        // Backwards is the engine's own mode, not a negative rate it may not understand.
        val playable = if (timeline.playsBackwards(index) && sink.capabilities.reverse) -rate else rate
        sink.setRate(playable, clip.keepPitch && sink.capabilities.keepPitch)
        sink.setGain(clip.gain)
    }

    fun play() {
        playing = true
        // The clock starts from the picture, not from wherever it was left.
        outputClockMs = timeline.outputMs(snapshot().mediaMs).toDouble()
        statsNanos = 0L
        sink.play()
    }

    fun pause() {
        if (playing) {
            playing = false
            // Leave the engine on the frame the clock had reached.
            seekToMedia(timeline.mediaMsForOutput(outputClockMs.toLong()))
        }
        sink.pause()
    }

    /**
     * Moves the clock on by [elapsedMs] and makes the engine follow it. This is the
     * part of the preview the phone and the laptop share: the engine is told where to
     * be, it is never asked what time it is. [nowNanos] is a monotonic clock, used to
     * pace seeks and to space the readings the frame-rate ladder is decided on.
     */
    fun advance(elapsedMs: Double, nowNanos: Long): SessionSnapshot {
        if (clips.isEmpty()) return SessionSnapshot(finished = true)
        if (!playing) return snapshot()
        val state = sink.engineState
        readFrameStats(nowNanos)
        // A loading engine holds the clock, so that it does not run ahead of the picture.
        val loading = !stepping && state == EngineState.Buffering
        // The clock is moved by the time that really went by. A slow machine hands
        // frames over late, and that time still passed: taking it away here would make
        // the clock fall behind the engine, and the engine would then be moved back to
        // it, which is a picture that rewinds itself twice a second (see below).
        if (!loading) outputClockMs += elapsedMs.coerceAtMost(AWAY_GAP_MS)
        // The end: the preview starts over, as a player on repeat would.
        val wrapped = outputClockMs >= timeline.outputDurationMs
        if (wrapped) outputClockMs = 0.0
        val targetMs = timeline.mediaMsForOutput(outputClockMs.toLong())
        val target = timeline.locate(targetMs)
        val rate = timeline.rateAt(targetMs)
        val targetClip = clips[target.segment.coerceIn(0, clips.lastIndex)]
        // Backwards, or faster than an engine plays: the picture is stepped instead.
        stepping = timeline.playsBackwards(target.segment) || rate < MIN_ENGINE_RATE || rate > MAX_ENGINE_RATE
        if (stepping) {
            // A stepped picture is not a window of anything: the engine is being moved
            // on purpose, so it says nothing about how fast this machine can play.
            measureKeepingTime(nowNanos, null)
            sink.pause()
            if (nowNanos - lastStepNanos >= STEP_INTERVAL_NANOS) {
                lastStepNanos = nowNanos
                seekPlayer(target)
            }
            return snapshotAt(targetMs)
        }
        if (appliedRate != rate) {
            appliedRate = rate
            sink.setRate(rate, targetClip.keepPitch && sink.capabilities.keepPitch)
        }
        sink.play()
        // Follow the engine while it is where the clock expects it, also across a cut,
        // which it plays on its own; otherwise move it there.
        val index = sink.clipIndex.coerceIn(0, clips.lastIndex)
        val engineClip = clips[index]
        val consumed = (sink.positionMs - engineClip.clip.inMs).coerceIn(0L, engineClip.lengthMs)
        val engineMediaMs = starts[index] + consumed
        val engineOutputMs = timeline.outputMs(engineMediaMs).toDouble()
        val drift = engineOutputMs - outputClockMs
        // An engine that falls behind a little is waited for: seeking it would make it
        // start decoding again and fall further behind.
        val behind = drift < 0 && -drift <= MAX_LAG_MS && state == EngineState.Ready
        // Ahead, the engine is the honest one and the clock takes its position: the
        // engine keeps its own time whatever the screen is doing, so a clock that is
        // behind it fell behind, and moving the engine back to it would cost a seek
        // (flush, decoder, keyframe) and throw away the picture it had already made.
        // That seek costs the same for a small picture as a large one, so a preview
        // that did it looked slow no matter what was playing.
        val adopt = drift > 0 || abs(drift) <= DRIFT_MS || behind
        var sought = false
        if (adopt) {
            outputClockMs = engineOutputMs
            segment = index
        } else if (nowNanos - lastSeekNanos >= RESEEK_NANOS) {
            // Only an engine that has fallen far behind is moved, which is what a seek
            // the user asked for leaves behind it (see seekToMedia, setRate).
            lastSeekNanos = nowNanos
            seekPlayer(target)
            sought = true
        }
        // Measured on the clock as it has settled, after the engine has had its say: the
        // picture the editor shows is the settled one, and a machine that cannot decode
        // shows its frames late, so the settled clock runs slower than the wall and that
        // is what the badge is about. Measured before the engine was heard, a slow player
        // would be hidden by the wall time the clock had just been given.
        measureKeepingTime(nowNanos, if (loading || wrapped) null else outputClockMs)
        if (nowNanos - reportNanos >= REPORT_NANOS) {
            reportNanos = nowNanos
            onTickReport?.invoke(outputClockMs.toLong(), engineOutputMs.toLong(), drift.toLong(), sought)
        }
        return if (adopt) snapshotAt(engineMediaMs) else snapshotAt(targetMs)
    }

    /** Puts the engine on [point], without loading anything: the sequence is already there. */
    private fun seekPlayer(point: PreviewTimeline.MediaPoint) {
        val clip = clips.getOrNull(point.segment) ?: return
        sink.seekTo(clip.clip.inMs + point.offsetMs)
        segment = point.segment
        loaded = point.segment
    }

    /**
     * Holds a rung of the ladder on the rate the clock has measured (see
     * measureKeepingTime), once a second. Stepping down happens quickly, stepping back
     * up only after a steady spell, so one slow moment does not move the picture down
     * and up again. Nothing here counts the engine's discarded frames: the machine this
     * ladder is for discards none.
     */
    private fun readFrameStats(nowNanos: Long) {
        if (statsNanos == 0L) {
            statsNanos = nowNanos
            // A first rate to aim at, until the clock has said what the machine really
            // manages (see measureKeepingTime): the footage's own, when it is known.
            val footage = footageFps()
            if (footage > 0f && measured <= 0f) measured = footage
            if (heldRung <= 0f) heldRung = cadence.target(measured, sink.capabilities.fpsCeiling)
            return
        }
        val seconds = (nowNanos - statsNanos) / 1_000_000_000.0
        if (seconds < STATS_WINDOW_SECONDS) return
        statsNanos = nowNanos
        // How fast the picture is really running comes from the clock (see
        // measureKeepingTime), never from the frames the engine says it threw away: a
        // machine that cannot decode shows frames late and throws nothing away, so a
        // count of discards flatters exactly the machine this is here for.
        val source = footageFps()
        if (source <= 0f || measured <= 0f) return
        // Is the picture being shown at the rate it is meant to run at? His own number
        // is the aim when he set one, but never above the footage's own rate.
        val aim = when (val asked = cadence) {
            is Cadence.Manual -> minOf(asked.fps, source)
            Cadence.Automatic -> source
        }
        if (aim > 0f) noteDropping(measured < aim * DEGRADED_SHARE)
        val wanted = cadence.target(measured, sink.capabilities.fpsCeiling)
        if (heldRung <= 0f) {
            heldRung = wanted
            return
        }
        when {
            wanted < heldRung - HALF_A_RUNG -> {
                upReads = 0
                downReads++
                if (downReads >= DOWN_AFTER) {
                    heldRung = wanted
                    downReads = 0
                }
            }
            wanted > heldRung + HALF_A_RUNG -> {
                downReads = 0
                upReads++
                if (upReads >= UP_AFTER) {
                    heldRung = wanted
                    upReads = 0
                }
            }
            else -> {
                downReads = 0
                upReads = 0
            }
        }
    }

    /**
     * How much of real time the picture actually advanced by, one window at a time:
     * 1 is keeping time, 0.2 is running at a fifth of the speed it should. A machine
     * that cannot decode a file shows the frames late rather than dropping them, so
     * this, and not the engine's discard count, is what says the preview is drowning.
     * A window the engine spent loading or stepping is not counted at all.
     */
    /** The footage's own rate, 0 while the engine has not said. */
    private fun footageFps(): Float = sink.frameStats.sourceFps

    private fun measureKeepingTime(nowNanos: Long, clockMs: Double?) {
        if (clockMs == null) {
            clockWallNanos = 0L
            return
        }
        if (clockWallNanos == 0L) {
            clockWallNanos = nowNanos
            clockStartMs = clockMs
            return
        }
        val seconds = (nowNanos - clockWallNanos) / 1_000_000_000.0
        if (seconds < STATS_WINDOW_SECONDS) return
        val share = (clockMs - clockStartMs) / 1000.0 / seconds
        clockWallNanos = nowNanos
        clockStartMs = clockMs
        // The one measurement of how fast the picture runs: how far the clock went per
        // second of wall time, in the footage's own frames. Everything that asks the
        // question reads this: the badge, the rate reported to the editor, the ladder,
        // and the smaller copy's gate. Two answers to it drift apart, and the flattered
        // one is always the one a drowning machine gets.
        val footage = footageFps()
        if (footage > 0f) {
            val shown = (share * footage).coerceIn(0.0, footage.toDouble()).toFloat()
            measured = if (measured <= 0f) shown else measured * (1f - SMOOTHING) + shown * SMOOTHING
        }
        noteLate(share < DEGRADED_SHARE)
    }

    /** Two bad readings put a signal up, four good ones take it down: one stutter moves nothing. */
    private fun noteDropping(bad: Boolean) {
        if (bad) {
            dropGood = 0
            dropBad++
            if (dropBad >= BAD_AFTER) dropping = true
        } else {
            dropBad = 0
            dropGood++
            if (dropGood >= GOOD_AFTER) dropping = false
        }
    }

    private fun noteLate(bad: Boolean) {
        if (bad) {
            lateGood = 0
            lateBad++
            if (lateBad >= BAD_AFTER) late = true
        } else {
            lateBad = 0
            lateGood++
            if (lateGood >= GOOD_AFTER) late = false
        }
    }

    /** What the engine is managing, in frames a second. */
    val measuredFps: Float get() = measured

    /** The rate the preview is holding now. */
    val frameRate: Float
        get() = if (heldRung > 0f) heldRung else cadence.target(measured, sink.capabilities.fpsCeiling)

    /**
     * True when the machine cannot show the footage at the rate it is meant to run at,
     * so frames are being thrown away. Decided on the readings, not on the aim: the
     * automatic cadence deliberately aims below what the machine manages, and that is
     * not a degraded picture. It takes two bad readings to say so and four good ones to
     * take it back, so a single stutter does not put a badge on his clip.
     */
    val degraded: Boolean get() = dropping || late

    /** The instant at [mediaMs] of the sequence, worked out from the timeline alone. */
    private fun snapshotAt(mediaMs: Long): SessionSnapshot {
        if (clips.isEmpty()) return SessionSnapshot(finished = true)
        val index = timeline.locate(mediaMs).segment.coerceIn(0, clips.lastIndex)
        val clip = clips[index]
        val timing = timings[index]
        val consumed = (mediaMs - starts[index]).coerceIn(0L, clip.lengthMs)
        val playedMs = timing.consumedOffsetMs(consumed.toDouble())
        val playedLength = timing.playedLengthMs()
        val progress = if (playedLength > 0.0) (playedMs / playedLength).coerceIn(0.0, 1.0).toFloat() else 0f
        val handover = handoverAt(consumed, clip, index)
        return SessionSnapshot(
            segment = index,
            mediaMs = mediaMs,
            fileMs = clip.clip.inMs + consumed,
            progress = progress,
            fadeLevel = clipFade(clip, playedMs, playedLength),
            transition = handover?.first,
            transitionProgress = handover?.second ?: 0f,
            incoming = handover?.third ?: -1,
            incomingFileMs = handover?.let { clips[it.third].clip.inMs } ?: 0L,
            finished = index == clips.lastIndex && consumed >= clip.lengthMs,
        )
    }

    /** The instant the picture is at now, worked out from where the engine actually is. */
    fun snapshot(): SessionSnapshot {
        if (clips.isEmpty()) return SessionSnapshot(finished = true)
        val clip = clips[segment]
        val fileMs = sink.positionMs.coerceAtLeast(0L)
        val consumed = (fileMs - clip.clip.inMs).coerceIn(0L, clip.lengthMs)
        val timing = timings[segment]
        val playedMs = timing.consumedOffsetMs(consumed.toDouble())
        val playedLength = timing.playedLengthMs()
        val progress = if (playedLength > 0.0) (playedMs / playedLength).coerceIn(0.0, 1.0).toFloat() else 0f
        val fade = clipFade(clip, playedMs, playedLength)
        val handover = handoverAt(consumed, clip)
        return SessionSnapshot(
            segment = segment,
            mediaMs = starts[segment] + consumed,
            fileMs = fileMs,
            progress = progress,
            fadeLevel = fade,
            transition = handover?.first,
            transitionProgress = handover?.second ?: 0f,
            incoming = handover?.third ?: -1,
            incomingFileMs = handover?.let { clips[it.third].clip.inMs } ?: 0L,
            finished = segment == clips.lastIndex && consumed >= clip.lengthMs,
        )
    }

    /**
     * How far into each clip the engine's playlist should start, so a clip coming
     * in through a transition begins at its first showing frame.
     */
    fun heads(): List<Long> = clips.indices.map { timeline.incomingFootageMs(it) }

    /** The rate to aim for, given what the engine says it is managing. */
    fun targetFps(measuredFps: Float): Float = cadence.target(measuredFps, sink.capabilities.fpsCeiling)

    /**
     * Whether this engine can show the transition after [segment] as a real
     * crossfade. When it cannot, the session asks for the dissolve instead; that
     * choice is what the badge on the clip reports.
     */
    fun canCrossfade(gap: Int = segment): Boolean =
        sink.capabilities.twoPictures && clips.getOrNull(gap)?.transition != null

    private fun clipFade(clip: SessionClip, playedMs: Double, playedLength: Double): Float {
        var level = 1f
        val fadeIn = clip.fadeInSeconds * 1000.0
        val fadeOut = clip.fadeOutSeconds * 1000.0
        if (fadeIn > 0.0 && playedMs < fadeIn) level *= (playedMs / fadeIn).coerceIn(0.0, 1.0).toFloat()
        if (fadeOut > 0.0 && playedMs > playedLength - fadeOut) {
            level *= ((playedLength - playedMs) / fadeOut).coerceIn(0.0, 1.0).toFloat()
        }
        return level
    }

    /** The transition running right now, if any: its kind, how far through it is, and the clip coming in. */
    private fun handoverAt(consumed: Long, clip: SessionClip, index: Int = segment): Triple<Transition, Float, Int>? {
        val transition = clip.transition ?: return null
        val overlap = timeline.overlaps.getOrNull(index) ?: 0L
        if (overlap <= 0L) return null
        val from = clip.lengthMs - overlap
        if (consumed < from) return null
        val progress = ((consumed - from).toFloat() / overlap.toFloat()).coerceIn(0f, 1f)
        val incoming = index + 1
        if (incoming > clips.lastIndex) return null
        return Triple(transition, progress, incoming)
    }
}

/**
 * A gap longer than this between ticks is the app having been away, not a slow frame,
 * and nothing is played back for it. Shorter gaps are real time the picture had.
 */
private const val AWAY_GAP_MS = 1_500.0

/** How often the clock and the engine are reported (see onTickReport). */
private const val REPORT_NANOS = 1_000_000_000L
private const val MIN_ENGINE_RATE = 0.1f
private const val MAX_ENGINE_RATE = 6f
private const val DRIFT_MS = 300.0
private const val MAX_LAG_MS = 2_000.0
private const val RESEEK_NANOS = 500_000_000L
private const val STEP_INTERVAL_NANOS = 80_000_000L
private const val STATS_WINDOW_SECONDS = 1.0
private const val SMOOTHING = 0.4f
private const val DOWN_AFTER = 2
/**
 * How many bad readings in a row before the picture is called degraded: four seconds,
 * because a run that keeps time must never be told it is drowning for one excursion
 * (a stutter, a seek settling, a clip starting). The badge is what the user reads, and
 * a badge that comes and goes is worse than none.
 */
private const val BAD_AFTER = 4
private const val GOOD_AFTER = 4
private const val DEGRADED_SHARE = 0.9f
private const val UP_AFTER = 6
private const val HALF_A_RUNG = 0.5f

/** The frame rate the editor shows in its readout, as whole frames a second. */
fun Float.asFpsLabel(): String = "${roundToInt()} fps"
