package com.cuscus.ffmpeggui.core.preview

import com.cuscus.ffmpeggui.core.model.SpeedCurve
import com.cuscus.ffmpeggui.core.model.Transition
import com.cuscus.ffmpeggui.core.preview.PreviewTimeline.SegmentTiming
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
                STEPS.firstOrNull { it <= room && it <= top } ?: STEPS.last()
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
        sink.play()
    }

    fun pause() {
        playing = false
        sink.pause()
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
    private fun handoverAt(consumed: Long, clip: SessionClip): Triple<Transition, Float, Int>? {
        val transition = clip.transition ?: return null
        val overlap = timeline.overlaps.getOrNull(segment) ?: 0L
        if (overlap <= 0L) return null
        val from = clip.lengthMs - overlap
        if (consumed < from) return null
        val progress = ((consumed - from).toFloat() / overlap.toFloat()).coerceIn(0f, 1f)
        val incoming = segment + 1
        if (incoming > clips.lastIndex) return null
        return Triple(transition, progress, incoming)
    }
}

/** The frame rate the editor shows in its readout, as whole frames a second. */
fun Float.asFpsLabel(): String = "${roundToInt()} fps"
