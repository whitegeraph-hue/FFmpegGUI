package com.cuscus.ffmpeggui.settings

import android.app.ActivityManager
import android.content.Context
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import kotlinx.coroutines.delay
import java.io.File
import java.nio.ByteBuffer

/**
 * What this phone can do with the preview, measured on the phone itself.
 *
 * The check makes its own short clips, plays them through the same player the
 * editor uses, and counts the frames that actually reached the screen. It is a
 * diagnostic, not a setting: one button, one result, one copy.
 */
internal data class PhoneRun(
    /** Plain words for the copy block, e.g. "1080p, with a look". */
    val label: String,
    val width: Int,
    val height: Int,
    val withLook: Boolean,
    /** Frames that reached the screen per second, or -1 when the run gave no count. */
    val fps: Double,
    val dropped: Int,
)

internal data class PhoneReport(
    val facts: List<Pair<String, String>>,
    val runs: List<PhoneRun>,
    /** One sentence, plain words, for the screen. */
    val verdict: String,
    /** Everything, for the copy button. */
    val details: String,
)

/** How long each run plays, in seconds: long enough to settle, short enough to sit through. */
private const val RUN_SECONDS = 5

internal object PhoneCheck {

    /** The phone itself, without playing anything. */
    fun facts(context: Context): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        out += "Android" to (Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")")
        out += "Device" to (Build.MANUFACTURER + " " + Build.MODEL)
        val chip = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOfNotNull(Build.SOC_MANUFACTURER, Build.SOC_MODEL).joinToString(" ").ifBlank { Build.HARDWARE }
        } else Build.HARDWARE
        out += "Chip" to chip
        out += "Cores" to Runtime.getRuntime().availableProcessors().toString()
        val memory = runCatching {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(info)
            String.format(java.util.Locale.US, "%.1f GB", info.totalMem / 1073741824.0)
        }.getOrNull()
        if (memory != null) out += "Memory" to memory
        runCatching {
            val gl = (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).deviceConfigurationInfo.glEsVersion
            if (gl.isNotBlank()) out += "Graphics" to ("OpenGL ES " + gl)
        }
        out += "Video decoders" to decoders()
        return out
    }

    private fun decoders(): String {
        val names = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder }
                .filter { info -> info.supportedTypes.any { it.equals("video/avc", true) || it.equals("video/hevc", true) } }
                .map { it.name }
        }.getOrDefault(emptyList())
        return if (names.isEmpty()) "none reported" else names.joinToString(", ")
    }

    /**
     * Runs the whole check: a 720p and a 1080p clip, each played plain and with
     * a look on. [onStep] says, in plain words, what is happening now.
     */
    @OptIn(UnstableApi::class)
    suspend fun run(context: Context, view: TextureView, onStep: (String) -> Unit): PhoneReport {
        val facts = facts(context)
        val runs = mutableListOf<PhoneRun>()
        for (size in listOf(720 to 1280, 1080 to 1920)) {
            val (shortSide, longSide) = size
            onStep("Making a " + shortSide + "p test clip")
            val clip = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { makeClip(context, shortSide, longSide) }.getOrNull()
            }
            if (clip == null) {
                onStep("This phone would not make a test clip")
                continue
            }
            for (withLook in listOf(false, true)) {
                val label = shortSide.toString() + "p" + if (withLook) ", with a look" else ", plain"
                onStep("Playing " + label)
                val measured = measure(context, view, Uri.fromFile(clip), withLook)
                runs += PhoneRun(label, shortSide, longSide, withLook, measured.first, measured.second)
            }
        }
        val details = buildString {
            appendLine("FFmpegGUI preview check")
            for ((key, value) in facts) appendLine(key + ": " + value)
            for (run in runs) {
                append(run.label + ": ")
                append(if (run.fps < 0) "no frame count" else String.format(java.util.Locale.US, "%.1f frames a second", run.fps))
                if (run.dropped > 0) append(", " + run.dropped + " dropped")
                appendLine()
            }
        }
        return PhoneReport(facts, runs, verdict(runs), details)
    }

    /** The sentence the person reads, built from the measured numbers. */
    private fun verdict(runs: List<PhoneRun>): String {
        val measured = runs.filter { it.fps >= 0 }
        if (measured.isEmpty()) return "The check could not measure the preview on this phone."
        val slowest = measured.minOf { it.fps }
        val at1080 = measured.filter { it.height >= 1920 }
        val at1080Slow = at1080.isNotEmpty() && at1080.minOf { it.fps } < 24
        return when {
            slowest >= 27 -> "This phone plays the preview smoothly at 1080p, even with a look on. Heavier effects will still be approximated."
            slowest >= 22 -> "This phone plays the preview smoothly at 720p and holds up at 1080p. The heaviest looks will be approximated."
            at1080Slow -> "This phone plays the preview smoothly at 720p. At 1080p it drops frames, so the app shows a lighter preview there and the export still comes out at full quality."
            else -> "This phone struggles with the preview. Edit at 720p on it, and the export still comes out at full quality."
        }
    }

    /**
     * Plays one clip and counts the frames that reached the screen. The player
     * and the surface live on the main thread, so this must be called from it.
     */
    @OptIn(UnstableApi::class)
    private suspend fun measure(context: Context, view: TextureView, uri: Uri, withLook: Boolean): Pair<Double, Int> {
        if (withLook && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val matrix = ColorMatrix().apply { setSaturation(1.7f) }
            view.setRenderEffect(RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(matrix)))
        } else {
            view.setRenderEffect(null)
        }
        var frames = 0
        var dropped = 0
        val player = ExoPlayer.Builder(context).build()
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoFrameProcessingOffset(eventTime: AnalyticsListener.EventTime, totalProcessingOffsetUs: Long, frameCount: Int) {
                frames = frameCount
            }

            override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                dropped += droppedFrames
            }
        })
        player.setVideoTextureView(view)
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        player.playWhenReady = true
        val started = SystemClock.elapsedRealtime()
        // Let it open, decode and settle before the window we count.
        delay(1200)
        val countedFrom = SystemClock.elapsedRealtime()
        val framesAtStart = frames
        delay(RUN_SECONDS * 1000L)
        val elapsed = SystemClock.elapsedRealtime() - countedFrom
        val counted = frames - framesAtStart
        player.release()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) view.setRenderEffect(null)
        if (counted <= 0 || elapsed <= 0) return -1.0 to dropped
        return (counted * 1000.0 / elapsed) to dropped
    }

    /**
     * Makes a short clip of [shortSide] by [longSide] in the app's cache, once.
     * It is a moving pattern, so every frame differs and the decoder really works.
     */
    private fun makeClip(context: Context, shortSide: Int, longSide: Int): File {
        val out = File(context.cacheDir, "phone-check-" + shortSide + "p.mp4")
        if (out.exists() && out.length() > 1000) return out
        val width = longSide
        val height = shortSide
        val fps = 30
        val total = RUN_SECONDS * fps + 15
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, if (shortSide >= 1080) 9_000_000 else 4_500_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var muxer: MediaMuxer? = null
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val info = MediaCodec.BufferInfo()
            val frameBytes = width * height * 3 / 2
            var track = -1
            var started = false
            var frame = 0
            var fedAll = false
            var done = false
            val giveUpAt = SystemClock.elapsedRealtime() + 40_000
            while (!done && SystemClock.elapsedRealtime() < giveUpAt) {
                if (!fedAll) {
                    val inIndex = encoder.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = encoder.getInputBuffer(inIndex)
                        if (buffer != null) {
                            buffer.clear()
                            if (frame < total) {
                                fillYuv(buffer, width, height, frame)
                                encoder.queueInputBuffer(inIndex, 0, frameBytes, frame * 1_000_000L / fps, 0)
                                frame++
                            } else {
                                encoder.queueInputBuffer(inIndex, 0, 0, frame * 1_000_000L / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                fedAll = true
                            }
                        }
                    }
                }
                val outIndex = encoder.dequeueOutputBuffer(info, 10_000)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                    started = true
                } else if (outIndex >= 0) {
                    val buffer = encoder.getOutputBuffer(outIndex)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                    if (buffer != null && info.size > 0 && started && track >= 0) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        muxer.writeSampleData(track, buffer, info)
                    }
                    encoder.releaseOutputBuffer(outIndex, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) done = true
                }
            }
        } finally {
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
        return out
    }

    /** A moving brightness ramp, planar YUV, so consecutive frames differ. */
    private fun fillYuv(buffer: ByteBuffer, width: Int, height: Int, frame: Int) {
        buffer.clear()
        val shift = frame * 7
        val luma = ByteArray(width * height)
        for (row in 0 until height) {
            val rowBase = (row + shift) and 0xFF
            var at = row * width
            for (col in 0 until width) {
                luma[at] = ((rowBase + (col * 255 / width)) and 0xFF).toByte()
                at++
            }
        }
        buffer.put(luma)
        buffer.put(ByteArray(width * height / 2) { 128.toByte() })
        buffer.position(0)
    }
}
