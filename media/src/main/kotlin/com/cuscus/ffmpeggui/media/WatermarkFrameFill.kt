package com.cuscus.ffmpeggui.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.cuscus.ffmpeggui.core.command.WatermarkFill
import com.cuscus.ffmpeggui.core.engine.ExecutionResult
import com.cuscus.ffmpeggui.core.engine.FfmpegExecutor
import com.cuscus.ffmpeggui.core.erase.ClipFillSlot
import com.cuscus.ffmpeggui.core.erase.FillPath
import com.cuscus.ffmpeggui.core.erase.FillPlan
import com.cuscus.ffmpeggui.core.erase.GlyphMask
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

    /** A frame as a picture the fill may write into: a decoded one is immutable. */
    private fun decode(path: String): Bitmap? = BitmapFactory.decodeFile(
        path,
        BitmapFactory.Options().apply { inMutable = true },
    )

    /**
     * The letters inside [crop], worked out from [atMsList] frames of [sourceUri]: what the
     * glyph mask is built from. Null when the frames cannot be taken out or read.
     */
    suspend fun letters(sourceUri: String, crop: InpaintArea.Box, atMsList: List<Long>): GlyphMask.Result? {
        if (atMsList.size < 3) return null
        val input = ffmpegReadablePath(appContext, Uri.parse(sourceUri)) ?: return null
        val dir = File(appContext.cacheDir, "wm_letters")
        dir.deleteRecursively()
        dir.mkdirs()
        val n = InpaintArea.SIDE
        val frames = ArrayList<IntArray>(atMsList.size)
        try {
            atMsList.forEachIndexed { i, at ->
                val folder = File(dir, "f$i").apply { mkdirs() }
                val taken = executor.execute(
                    WatermarkFill.extractOne(input, folder.absolutePath, crop, at),
                ) { line -> Log.i(TAG, line) }
                if (taken !is ExecutionResult.Success) return null
                val png = folder.listFiles { file -> file.name.endsWith(".png") }?.minByOrNull { it.name } ?: return null
                val picture = decode(png.absolutePath) ?: return null
                val square = if (picture.width == n && picture.height == n) picture
                else Bitmap.createScaledBitmap(picture, n, n, true)
                val pixels = IntArray(n * n)
                square.getPixels(pixels, 0, n, 0, 0, n, n)
                if (square !== picture) square.recycle()
                picture.recycle()
                frames += pixels
            }
        } finally {
            dir.deleteRecursively()
        }
        return GlyphMask.of(frames, n, n)
    }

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
        val stills = plan.slots.filter { it.fill.path == FillPath.STILL }
        val moving = plan.slots.filter { it.fill.path == FillPath.EVERY_FRAME }
        // The work is the frames the plan fills, not every frame of the file: a box on one clip
        // of a long video would otherwise walk the whole file before the bar moved at all.
        val framesToFill = plan.slots.sumOf { it.fill.frames }.coerceAtLeast(1)
        var filledFrames = 0
        try {
            // Nothing but locked-off shots: the frames are never taken out. One
            // picture is filled for each clip and laid over its own stretch, which
            // is the whole job in a single encode.
            if (moving.isEmpty() && stills.isNotEmpty()) {
                val pictures = ArrayList<WatermarkFill.StillPatch>(stills.size)
                // The count stays in frames, so the line he reads is in frames.
                val framesOf = { ms: Long -> if (fps > 0.0) (ms / 1000.0 * fps).toInt() else 0 }
                val totalFrames = framesOf(stills.maxOf { it.endMs }).coerceAtLeast(1)
                stills.forEachIndexed { i, slot ->
                    val folder = File(work, "one$i").apply { mkdirs() }
                    val taken = executor.execute(
                        WatermarkFill.extractOne(input, folder.absolutePath, crop, slot.startMs),
                    ) { line -> Log.i(TAG, line) }
                    if (taken !is ExecutionResult.Success) {
                        Log.w(TAG, "the one frame of a locked-off shot could not be taken out: $taken")
                        return taken
                    }
                    val picture = File(folder, "000001.png")
                    val source = (if (picture.isFile) decode(picture.absolutePath) else null)
                        ?: throw NoFrames()
                    val filled = fill(source)
                    val kept = File(work, "still$i.png")
                    write(filled, kept)
                    if (filled !== source) filled.recycle()
                    source.recycle()
                    pictures += WatermarkFill.StillPatch(kept.absolutePath, slot.startMs, slot.endMs)
                    filledFrames++
                    onProgress(filledFrames, framesToFill, slot)
                }
                return executor.execute(
                    WatermarkFill.encodeStills(input, crop, pictures, output.absolutePath, tags),
                ) { line -> Log.i(TAG, line) }
            }
            val extracted = executor.execute(WatermarkFill.extractPatch(input, frames.absolutePath, crop)) { line -> Log.i(TAG, line) }
            if (extracted !is ExecutionResult.Success) {
                Log.w(TAG, "the frames could not be taken out of the video: $extracted")
                return extracted
            }
            val pictures = frames.listFiles { file -> file.name.endsWith(".png") }
                ?.sortedBy { it.name } ?: emptyList()
            if (pictures.isEmpty()) throw NoFrames()
            // A clip that is filled once gets one picture of its own, laid over the
            // whole of it at the end: its frames are never written back, so a locked
            // -off shot costs one fill and nothing else.
            val stillPatches = ArrayList<WatermarkFill.StillPatch>()
            val filledOnce = HashSet<String>()
            pictures.forEachIndexed { index, picture ->
                val slot = WatermarkFill.slotAt(index, fps, plan.slots)
                val source = decode(picture.absolutePath)
                if (source == null) {
                    onProgress(filledFrames, framesToFill, slot)
                    return@forEachIndexed
                }
                try {
                    when {
                        slot == null -> Unit
                        slot.fill.path == FillPath.STILL -> if (filledOnce.add(slot.clipId)) {
                            val filled = fill(source)
                            filledFrames++
                            val kept = File(work, "still-${slot.clipId}.png")
                            write(filled, kept)
                            if (filled !== source) filled.recycle()
                            stillPatches += WatermarkFill.StillPatch(kept.absolutePath, slot.startMs, slot.endMs)
                        }
                        else -> {
                            val filled = fill(source)
                            filledFrames++
                            write(filled, picture)
                            if (filled !== source) filled.recycle()
                        }
                    }
                } finally {
                    source.recycle()
                }
                onProgress(filledFrames, framesToFill, slot)
            }
            return executor.execute(
                WatermarkFill.encodePatches(
                    input = input,
                    frameDir = frames.absolutePath,
                    fps = fps,
                    crop = crop,
                    output = output.absolutePath,
                    stills = stillPatches,
                    tags = tags,
                ),
            ) { line -> Log.i(TAG, line) }
        } finally {
            work.deleteRecursively()
        }
    }

    private companion object {
        /** Where a fill that stops says why, rather than only that it did. */
        const val TAG = "WatermarkFill"
    }

    /** The picture written back over the frame it came from, losslessly. */
    private fun write(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { stream ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) throw Unwritable()
        }
    }
}
