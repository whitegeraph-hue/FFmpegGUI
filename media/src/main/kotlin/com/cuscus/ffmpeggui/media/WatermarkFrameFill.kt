package com.cuscus.ffmpeggui.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.cuscus.ffmpeggui.core.command.WatermarkFill
import com.cuscus.ffmpeggui.core.engine.ExecutionResult
import com.cuscus.ffmpeggui.core.engine.FfmpegExecutor
import com.cuscus.ffmpeggui.core.erase.ClipFillSlot
import com.cuscus.ffmpeggui.core.erase.FillPath
import com.cuscus.ffmpeggui.core.erase.FillPlan
import com.cuscus.ffmpeggui.core.erase.InpaintArea
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Fills a clip in with a model, frame by frame or once, and writes the video
 * back with its sound.
 *
 * The frames are taken out as the model's square around the box only ([crop]),
 * handed to [fill] one at a time (which is where the app's inpainting engine
 * runs), written back, and laid over the original at the end: a whole frame is
 * never written out and read back, which is what the pictures cost. A
 * clip the plan fills once ([FillPath.STILL]) is filled on its first frame and
 * that same picture is used for the rest of the clip, which is what a
 * locked-off shot is: the same thing behind the mark in every frame.
 *
 * Cancelling the calling coroutine stops FFmpeg, and the pictures are taken
 * away with the job.
 */
class WatermarkFrameFill(context: Context, private val executor: FfmpegExecutor) {

    private val appContext = context.applicationContext

    class Unreadable : IOException("The video cannot be read")
    class NoFrames : IOException("No frame could be taken out of the video")
    class Unwritable : IOException("The filled frame cannot be written")

    /**
     * [sourceUri] filled in as [plan] says and written to [output] at [fps].
     * [onProgress] is told how many frames are done, of how many, and the clip
     * the frame belongs to (null outside every clip).
     */
    suspend fun fill(
        sourceUri: String,
        output: File,
        fps: Double,
        plan: FillPlan,
        crop: InpaintArea.Box,
        tags: List<String> = emptyList(),
        onProgress: (done: Int, total: Int, slot: ClipFillSlot?) -> Unit = { _, _, _ -> },
        fill: suspend (Bitmap) -> Bitmap,
    ): ExecutionResult {
        val input = ffmpegReadablePath(appContext, Uri.parse(sourceUri)) ?: throw Unreadable()
        val work = File(output.parentFile ?: appContext.cacheDir, "wm_fill")
        work.deleteRecursively()
        work.mkdirs()
        val frames = File(work, WatermarkFill.FRAMES).apply { mkdirs() }
        output.parentFile?.mkdirs()
        output.delete()
        try {
            val extracted = executor.execute(WatermarkFill.extractPatch(input, frames.absolutePath, crop)) { }
            if (extracted !is ExecutionResult.Success) return extracted
            val pictures = frames.listFiles { file -> file.name.endsWith(".png") }
                ?.sortedBy { it.name } ?: emptyList()
            if (pictures.isEmpty()) throw NoFrames()
            // One filled picture per clip that is filled once, kept until the clip ends.
            val kept = HashMap<String, Bitmap>()
            try {
                pictures.forEachIndexed { index, picture ->
                    val slot = WatermarkFill.slotAt(index, fps, plan.slots)
                    val source = BitmapFactory.decodeFile(picture.absolutePath)
                    if (source == null) {
                        onProgress(index + 1, pictures.size, slot)
                        return@forEachIndexed
                    }
                    try {
                        val keptFill = slot?.let { kept[it.clipId] }
                        when {
                            slot == null -> Unit
                            // A locked-off shot: the one fill made on the clip's first
                            // frame, laid on every frame of it.
                            keptFill != null -> write(keptFill, picture)
                            slot.fill.path == FillPath.STILL -> {
                                val filled = fill(source)
                                // Kept for the clip's other frames, so it is copied out
                                // of this frame's picture before that one is let go: the
                                // fill changes the patch it is given, in place.
                                val keep = filled.copy(Bitmap.Config.ARGB_8888, false)
                                    ?: throw Unwritable()
                                kept[slot.clipId] = keep
                                write(keep, picture)
                                if (filled !== source) filled.recycle()
                            }
                            else -> {
                                val filled = fill(source)
                                write(filled, picture)
                                if (filled !== source) filled.recycle()
                            }
                        }
                    } finally {
                        source.recycle()
                    }
                    onProgress(index + 1, pictures.size, slot)
                }
            } finally {
                kept.values.forEach { it.recycle() }
                kept.clear()
            }
            return executor.execute(
                WatermarkFill.encodePatches(input, frames.absolutePath, fps, crop, output.absolutePath, tags),
            ) { }
        } finally {
            work.deleteRecursively()
        }
    }

    /** The picture written back over the frame it came from, losslessly. */
    private fun write(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { stream ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) throw Unwritable()
        }
    }
}
