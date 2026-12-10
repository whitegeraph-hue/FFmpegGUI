package com.cuscus.ffmpeggui.preview

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.cuscus.ffmpeggui.core.preview.EngineState
import com.cuscus.ffmpeggui.core.preview.PreviewSink
import com.cuscus.ffmpeggui.core.preview.PreviewSource
import com.cuscus.ffmpeggui.core.preview.SinkCapabilities
import com.cuscus.ffmpeggui.core.preview.SinkFrameStats
import com.cuscus.ffmpeggui.core.preview.SinkClip
import kotlin.math.abs

/**
 * The preview engine on Android: ExoPlayer, behind the same [PreviewSink] the
 * Linux preview puts in front of mpv.
 *
 * The players are made and owned by [EditorPreviewPlayer], because the editor's
 * sound effects, its spectrum and its recovery from a failed decoder all hang off
 * them; this class is the adapter that turns the session's instructions into
 * ExoPlayer calls, and nothing more. That split is deliberate: what the engine
 * does is here, what the edit means is in `PreviewSession` in the shared core.
 *
 * The playlist is the whole sequence at once, which is what makes a cut seamless:
 * ExoPlayer preloads the next clip on its own. Each item starts [heads] into its
 * clip, so that a clip coming in through a transition begins at its first showing
 * frame and the item's own time agrees with the timeline's.
 *
 * All calls must be made on the main thread, as with the player itself.
 */
@OptIn(UnstableApi::class)
class Media3Sink(
    private val player: ExoPlayer,
    /** The second picture, for a real crossfade; null when the preview has only one. */
    private val incoming: ExoPlayer? = null,
    /** The player of a clip's reversed span, made by FFmpeg; null when there is none. */
    private val reverse: ExoPlayer? = null,
    /**
     * The fastest the screen can show a frame: the top of the ladder. Zero leaves the
     * ladder to the footage's own rate, which on a phone that cannot keep up is the one
     * number that must never be taken as a ceiling.
     */
    private val screenFps: Float = 0f,
) : PreviewSink {

    /** The clips the player holds, in order, as the session last set them. */
    private var clips: List<SinkClip> = emptyList()

    /** How far into each clip its item starts (see the class note). */
    private var heads: List<Long> = emptyList()

    override val capabilities: SinkCapabilities = SinkCapabilities(
        reverse = reverse != null,
        keepPitch = true,
        twoPictures = incoming != null,
        gpuShaders = false,
        // The screen's own rate is the ceiling; the player paces itself below it.
        fpsCeiling = screenFps,
        preloadsSequence = true,
    )

    override var onClipEnded: (() -> Unit)? = null

    override var onVideoSize: ((width: Int, height: Int) -> Unit)? = null

    override val positionMs: Long
        get() {
            val index = player.currentMediaItemIndex.coerceIn(0, (clips.size - 1).coerceAtLeast(0))
            val clip = clips.getOrNull(index) ?: return 0L
            val head = heads.getOrElse(index) { 0L }
            return clip.inMs + head + player.currentPosition.coerceAtLeast(0L)
        }

    /** What the session's clock and ladder are told the engine is doing. */
    override val engineState: EngineState
        get() = when (player.playbackState) {
            Player.STATE_BUFFERING -> EngineState.Buffering
            Player.STATE_ENDED -> EngineState.Ended
            else -> EngineState.Ready
        }

    /** Which clip of the sequence the player is on, so the clock knows where it is after a cut. */
    override val clipIndex: Int
        get() = player.currentMediaItemIndex.coerceAtLeast(0)

    /**
     * The frames the player has thrown away, and the footage's own rate: the only
     * honest measure of whether this phone can show the preview at the rate it is
     * meant to run at. Frames dropped are counted whatever the build, not only in a
     * debug one: the ladder is decided on them.
     */
    override val frameStats: SinkFrameStats
        get() = SinkFrameStats(droppedFrames = droppedFrames, sourceFps = sourceFps)

    private var droppedFrames = 0L
    private var sourceFps = 0f

    /** The rate and the pitch last handed to the player; they are applied together. */
    private var lastRate = 1f
    private var lastKeepPitch = true
    private var pitch = 1f

    init {
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, dropped: Int, elapsedMs: Long) {
                droppedFrames += dropped
            }

            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: androidx.media3.common.Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                if (format.frameRate > 0f) sourceFps = format.frameRate
            }
        })
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) onClipEnded?.invoke()
            }

            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    onVideoSize?.invoke(videoSize.width, videoSize.height)
                }
            }
        })
    }

    /**
     * The whole sequence, as one playlist. [heads] must be as long as [clips];
     * a shorter list is read as zeros for the clips it does not reach.
     */
    override fun prepareSequence(clips: List<SinkClip>, heads: List<Long>) {
        this.clips = clips
        this.heads = heads
        if (clips.isEmpty()) {
            player.clearMediaItems()
            return
        }
        player.setMediaItems(clips.mapIndexed { index, clip -> item(clip, heads.getOrElse(index) { 0L }) })
        player.prepare()
    }

    /** One clip on its own, for a caller that is not playing a sequence (the incoming player uses [prepareIncoming]). */
    override fun prepare(clip: SinkClip) {
        clips = listOf(clip)
        heads = listOf(0L)
        player.setMediaItem(item(clip, 0L))
        player.prepare()
    }

    /**
     * The clip coming in through a transition, on the second player, loaded a
     * little before it shows. Nothing happens when the preview has no second
     * player: the session then asks for the dissolve instead.
     */
    fun prepareIncoming(clip: SinkClip, fileMs: Long = clip.inMs) {
        val second = incoming ?: return
        second.setMediaItem(item(clip, 0L))
        second.prepare()
        second.seekTo((fileMs - clip.inMs).coerceAtLeast(0L))
    }

    override fun play() {
        // Only the first picture: the second is the editor's business, and it is started
        // and stopped around a transition by the player that owns it.
        player.playWhenReady = true
    }

    override fun pause() {
        player.playWhenReady = false
        incoming?.playWhenReady = false
        reverse?.playWhenReady = false
    }

    /** Jumps to [fileMs] inside whichever clip of the sequence holds it. Exact, not keyframe-snapped. */
    override fun seekTo(fileMs: Long) {
        val index = clips.indexOfLast { it.inMs <= fileMs }.coerceAtLeast(0)
        val clip = clips.getOrNull(index) ?: return
        val head = heads.getOrElse(index) { 0L }
        val within = (fileMs - clip.inMs - head).coerceAtLeast(0L)
        if (player.currentMediaItemIndex != index) {
            player.seekTo(index, within)
        } else {
            player.seekTo(within)
        }
    }

    override fun setRate(rate: Float, keepPitch: Boolean) {
        // Backwards is the reverse player's job (its file is reversed by FFmpeg);
        // the main player is only ever asked to go forwards.
        lastRate = abs(rate).coerceAtLeast(MIN_RATE)
        lastKeepPitch = keepPitch
        applyRate()
    }

    /**
     * The editor's own pitch, from its sound effects: the player takes the rate and the
     * pitch in one call, so the two are always handed over together.
     */
    fun setPitch(pitch: Float) {
        if (pitch == this.pitch) return
        this.pitch = pitch
        applyRate()
    }

    private fun applyRate() {
        player.setPlaybackParameters(
            PlaybackParameters(lastRate, if (lastKeepPitch) androidPitch(pitch) else lastRate * androidPitch(pitch)),
        )
    }

    /**
     * The clip's own level. Above 1 the player cannot go louder on its own: the
     * editor's gain booster does that, as it already does for the placed sounds.
     */
    override fun setGain(gain: Float) {
        player.volume = gain.coerceIn(0f, 1f)
    }

    /** The editor releases the players themselves; this only drops the callbacks. */
    override fun release() {
        onClipEnded = null
        onVideoSize = null
    }

    /** The item that plays [clip], starting [headMs] into it. */
    private fun item(clip: SinkClip, headMs: Long): MediaItem {
        val uri = Uri.parse(clip.source.id)
        if (clip.isStill) {
            val length = if (clip.stillDurationMs > 0L) clip.stillDurationMs else clip.inMs + MIN_CLIP_MS
            return MediaItem.Builder()
                .setUri(uri)
                .setMimeType(MimeTypes.IMAGE_PNG)
                .setImageDurationMs((length - headMs).coerceAtLeast(MIN_CLIP_MS))
                .build()
        }
        val start = clip.inMs.coerceAtLeast(0L) + headMs
        val end = clip.outMs
        val endPosition = when {
            end == null -> C.TIME_END_OF_SOURCE
            end <= start -> start + MIN_CLIP_MS
            else -> end
        }
        return MediaItem.Builder()
            .setUri(uri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(start)
                    .setEndPositionMs(endPosition)
                    .build(),
            )
            .build()
    }

    private companion object {
        /** Shortest clip the player is asked to show when the trim handles cross. */
        const val MIN_CLIP_MS = 500L

        /** Slower than this is a standstill; the player is never asked for zero. */
        const val MIN_RATE = 0.05f
    }
}

/** The sink's view of a clip, from the editor's own [PreviewClip]. */
fun PreviewClip.toSinkClip(): SinkClip = SinkClip(
    source = PreviewSource(uri.toString()),
    inMs = startMs,
    outMs = endMs,
    isStill = isStill,
    stillDurationMs = expectedLengthMs,
)
