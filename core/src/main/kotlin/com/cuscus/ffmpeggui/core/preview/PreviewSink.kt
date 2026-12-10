package com.cuscus.ffmpeggui.core.preview

/**
 * What a preview engine has to do for the editor, said in one place so that
 * every engine is held to the same contract.
 *
 * The Android player does all of this today with three ExoPlayers, and the Linux
 * preview does it with mpv; neither engine's types belong in the shared core, so
 * a clip is named by [PreviewSource] (a URI on Android, a path on Linux) and the
 * sink only ever speaks milliseconds, rates and levels.
 *
 * Everything a sink is asked for is something the editor can do to the picture or
 * the sound of one clip. What it is *not* asked for, on purpose: the timeline, the
 * fades, the transitions and the cadence. Those are [PreviewSession]'s, so that a
 * phone and a laptop behave the same way because they run the same code.
 */
/** What the engine is doing, so the session can decide whether its clock runs. */
enum class EngineState {
    /** Playing, or ready to: the picture moves. */
    Ready,

    /** Loading: the clock waits for it rather than running ahead of the picture. */
    Buffering,

    /** At the end of what it was given; it does not repeat on its own. */
    Ended,
}

/**
 * What the engine has thrown away: the only honest measure of whether the machine
 * can hold the frame rate. [sourceFps] is the footage's own rate, when the engine
 * knows it (0 when it does not).
 */
data class SinkFrameStats(val droppedFrames: Long = 0L, val sourceFps: Float = 0f)

data class PreviewSource(val id: String)

/** One clip as an engine loads it: which file, which part of it, and whether it is a still. */
data class SinkClip(
    val source: PreviewSource,
    /** Where the clip starts inside its file. */
    val inMs: Long = 0L,
    /** Where it ends inside its file; null plays to the file's end. */
    val outMs: Long? = null,
    /** A picture, not a video: the engine loops it and there is no sound. */
    val isStill: Boolean = false,
    /** For a still, how long it shows: the picture has no length of its own. */
    val stillDurationMs: Long = 0L,
)

/**
 * One engine's picture and sound. Every call is cheap and safe to repeat: the
 * session seeks, changes rate and pauses as the clock demands, without asking
 * the sink whether the last call finished.
 */
interface PreviewSink {

    /** Loads [clip] and leaves it ready at [clip]'s in point. A previous clip is dropped. */
    fun prepare(clip: SinkClip)

    /**
     * The whole sequence at once, for an engine that plays it as one playlist and
     * wants the next clip preloaded (Android does: it hands the three ExoPlayers a
     * media list, and the prewarmed decoder is what makes a cut seamless).
     *
     * [heads] is how far into each clip the playlist's item starts: a clip that
     * comes in through a transition starts at its first showing frame, so the
     * item's own time and the timeline's agree and the handover needs no seek.
     * Same length as [clips]; zeros when no clip overlaps another.
     *
     * An engine that loads one clip at a time ignores this and keeps using
     * [prepare]; the session calls it once per sequence either way.
     */
    fun prepareSequence(clips: List<SinkClip>, heads: List<Long>) = Unit

    fun play()

    fun pause()

    /** Jumps to [fileMs] inside the loaded clip's file. Exact, not keyframe-snapped. */
    fun seekTo(fileMs: Long)

    /**
     * Plays at [rate] (1 is the footage's own speed, negative plays backwards
     * where the engine can). [keepPitch] asks the engine to hold the voice's
     * pitch; an engine that cannot says so through [capabilities].
     */
    fun setRate(rate: Float, keepPitch: Boolean)

    /** The clip's own level, linear, 1 = as recorded. */
    fun setGain(gain: Float)

    /** Where the loaded clip is in its own file, in milliseconds. */
    val positionMs: Long

    /** What this engine can actually do, so the session never asks for the impossible. */
    val capabilities: SinkCapabilities

    /** Called when the loaded clip reaches its out point. */
    var onClipEnded: (() -> Unit)?

    /** The picture's size, once it is known. */
    var onVideoSize: ((width: Int, height: Int) -> Unit)?

    /** What the engine is doing now. */
    val engineState: EngineState get() = EngineState.Ready

    /** Which clip of the sequence the engine is on. */
    val clipIndex: Int get() = 0

    /** Frames it has dropped so far, and the footage's own rate. */
    val frameStats: SinkFrameStats get() = SinkFrameStats()

    fun release()
}

/**
 * The few things an engine either has or has not. The session degrades on these
 * rather than on a version number, so a missing feature becomes a badge or a
 * slower rung instead of a black frame.
 */
data class SinkCapabilities(
    /** Plays backwards (the reverse player on Android, a reverse span on mpv). */
    val reverse: Boolean = false,
    /** Holds the voice's pitch while the speed changes. */
    val keepPitch: Boolean = false,
    /** Draws two pictures at once, which is what a real crossfade needs. */
    val twoPictures: Boolean = false,
    /** Runs the look on the GPU rather than in the decoder's filter chain. */
    val gpuShaders: Boolean = false,
    /** How many frames a second this engine can be asked for at most, 0 when it decides itself. */
    val fpsCeiling: Float = 0f,
    /** The engine plays the sequence as one playlist, so [PreviewSink.prepareSequence] matters to it. */
    val preloadsSequence: Boolean = false,
)
