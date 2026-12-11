package com.cuscus.ffmpeggui.media

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import com.cuscus.ffmpeggui.core.command.FfmpegCommand
import com.cuscus.ffmpeggui.core.engine.ExecutionResult
import com.cuscus.ffmpeggui.core.engine.FfmpegExecutor
import com.cuscus.ffmpeggui.core.erase.InpaintArea
import com.cuscus.ffmpeggui.core.erase.StillShot
import com.cuscus.ffmpeggui.core.timeline.Timeline
import java.io.File
import kotlin.math.roundToInt

/**
 * Looks at each clip on its own and says whether it is a locked-off shot: a
 * few frames taken from across the clip, the band of picture just outside the
 * box compared between them, and nothing said about the box itself (the mark
 * covers it).
 *
 * Each clip is looked at in its own range of the source, so a locked-off shot
 * in a project of moving ones is found even though its neighbours move, and a
 * clip that cannot be read is reported as moving: nothing is reused without
 * having been looked at.
 */
class WatermarkStillCheck(context: Context, private val executor: FfmpegExecutor) {

    private val appContext = context.applicationContext

    /** The side of the small pictures the frames are compared at: enough to see a shot move. */
    private val sampleSide = 200

    /**
     * Whether each clip of [timeline] is a still shot, by clip id. [box] is the
     * watermark box in the pixels of a [frameWidth] x [frameHeight] frame.
     */
    suspend fun still(
        sourceUri: String,
        timeline: Timeline,
        box: InpaintArea.Box,
        frameWidth: Int,
        frameHeight: Int,
        trimStartMs: Long = 0L,
    ): Map<String, Boolean> {
        val input = ffmpegReadablePath(appContext, Uri.parse(sourceUri)) ?: return emptyMap()
        val work = File(appContext.cacheDir, "wm_still").apply { deleteRecursively(); mkdirs() }
        try {
            // The file looked at is the rendered one, so a clip is found where it sits on the
            // output's own clock (its place in the sequence, less what the trim took off the front).
            return timeline.clips.mapIndexedNotNull { index, clip ->
                if (clip.lengthMs <= 0L) return@mapIndexedNotNull null
                val at = timeline.startOf(index) - trimStartMs
                clip.id to isStill(input, at, clip.lengthMs, box, frameWidth, frameHeight, work)
            }.toMap()
        } finally {
            work.deleteRecursively()
        }
    }

    /** One clip looked at on its own: true only when every frame taken from it agrees. */
    private suspend fun isStill(
        input: String,
        clipStartMs: Long,
        clipLengthMs: Long,
        box: InpaintArea.Box,
        frameWidth: Int,
        frameHeight: Int,
        work: File,
    ): Boolean {
        val frames = ArrayList<IntArray>(StillShot.SAMPLES)
        var width = 0
        var height = 0
        for (i in 0 until StillShot.SAMPLES) {
            // Evenly across the clip, never at its very ends (a frame on a cut belongs to neither side).
            val at = clipStartMs + (clipLengthMs * (2L * i + 1) / (2 * StillShot.SAMPLES))
            val picture = File(work, "$clipStartMs-$i.png")
            val command = FfmpegCommand(
                listOf(
                    "-hide_banner", "-y", "-ss", "%.3f".format(at / 1000.0), "-i", input,
                    "-frames:v", "1", "-vf", "scale=$sampleSide:-2", picture.absolutePath,
                ),
            )
            val result = executor.execute(command) { }
            if (result !is ExecutionResult.Success) return false
            val bitmap = BitmapFactory.decodeFile(picture.absolutePath) ?: return false
            try {
                if (frames.isEmpty()) {
                    width = bitmap.width
                    height = bitmap.height
                }
                if (bitmap.width != width || bitmap.height != height) return false
                val pixels = IntArray(width * height)
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                frames.add(pixels)
            } finally {
                bitmap.recycle()
                picture.delete()
            }
        }
        if (frames.size < 2) return false
        // The box, at the size the frames were taken at.
        val scale = width.toFloat() / frameWidth.coerceAtLeast(1)
        val small = InpaintArea.Box(
            (box.left * scale).roundToInt().coerceIn(0, width),
            (box.top * scale).roundToInt().coerceIn(0, height),
            (box.right * scale).roundToInt().coerceIn(0, width),
            (box.bottom * scale).roundToInt().coerceIn(0, height),
        )
        return StillShot.still(frames, width, height, small)
    }
}
