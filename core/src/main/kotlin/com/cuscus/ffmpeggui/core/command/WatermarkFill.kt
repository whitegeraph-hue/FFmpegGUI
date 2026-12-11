package com.cuscus.ffmpeggui.core.command

import com.cuscus.ffmpeggui.core.erase.ClipFillSlot
import com.cuscus.ffmpeggui.core.erase.FillPath
import com.cuscus.ffmpeggui.core.erase.InpaintArea

/**
 * The commands the AI fills run on a clip: the frames taken out as pictures,
 * the frames put back as a video, and the one frame a locked-off shot keeps
 * for the whole of itself. The frames themselves go through the model between
 * the two (the app's own inpainting engine), which is why none of this is a
 * filter: a filter cannot call a model. Pure, tested.
 */
object WatermarkFill {

    /** The folder the pictures of the frames are written to, under the job's own folder. */
    const val FRAMES = "frames"

    /** The pictures of the frames in [frameDir], numbered from one. */
    fun framePattern(frameDir: String): String = "$frameDir/%06d.png"

    /** The frames of [input] as numbered PNGs in [frameDir], every frame kept ([vsync] 0: none dropped or repeated). */
    fun extract(input: String, frameDir: String): FfmpegCommand = FfmpegCommand(
        listOf(
            "-hide_banner", "-y", "-i", input,
            "-vsync", "0", "-start_number", "1",
            "-qscale:v", "1",
            framePattern(frameDir),
        ),
    )

    /**
     * The frames of [input] cut to [crop] and squeezed to the model's square, in
     * [frameDir]: the patch is all the model needs, so a whole frame is never
     * written out and read back.
     */
    fun extractPatch(input: String, frameDir: String, crop: InpaintArea.Box): FfmpegCommand = FfmpegCommand(
        listOf(
            "-hide_banner", "-y", "-i", input,
            "-vf", "crop=${crop.width}:${crop.height}:${crop.left}:${crop.top}," +
                "scale=${InpaintArea.SIDE}:${InpaintArea.SIDE}:flags=bicubic",
            "-vsync", "0", "-start_number", "1",
            framePattern(frameDir),
        ),
    )

    /**
     * The filled patches in [frameDir] laid back over [input] at [crop], the
     * sound kept as it was and [tags] written by the muxer itself.
     */
    fun encodePatches(
        input: String,
        frameDir: String,
        fps: Double,
        crop: InpaintArea.Box,
        output: String,
        tags: List<String> = emptyList(),
    ): FfmpegCommand = FfmpegCommand(
        listOf(
            "-hide_banner", "-y",
            "-framerate", fmt("%.6f", fps), "-start_number", "1", "-i", framePattern(frameDir),
            "-i", input,
            "-filter_complex",
            "[0:v]scale=${crop.width}:${crop.height}:flags=bicubic[p];" +
                "[1:v][p]overlay=x=${crop.left}:y=${crop.top}:format=auto,format=yuv420p[v]",
            "-map", "[v]", "-map", "1:a?",
            "-c:v", "libx264", "-crf", "17", "-preset", "veryfast", "-pix_fmt", "yuv420p",
            "-c:a", "copy", "-shortest",
        ) + tags + listOf(output),
    )

    /**
     * The filled pictures in [frameDir] written back as a video, with [input]'s
     * sound kept as it was, and [tags] written by the muxer itself: what the
     * file says about itself is written with it, not added to it afterwards,
     * where a container may refuse.
     */
    fun encode(
        input: String,
        frameDir: String,
        fps: Double,
        output: String,
        tags: List<String> = emptyList(),
    ): FfmpegCommand = FfmpegCommand(
        listOf(
            "-hide_banner", "-y",
            "-framerate", fmt("%.6f", fps), "-start_number", "1", "-i", framePattern(frameDir),
            "-i", input,
            "-map", "0:v:0", "-map", "1:a?",
            "-c:v", "libx264", "-crf", "17", "-preset", "veryfast", "-pix_fmt", "yuv420p",
            "-c:a", "copy", "-shortest",
        ) + tags + listOf(output),
    )

    /**
     * The still path's whole job: [patch] (the filled crop, a PNG) laid over
     * the clip only, from [startMs] to [endMs] of the output, and nothing
     * touched outside it. Every frame of that range gets the same pixels,
     * which is exactly what a locked-off shot is.
     */
    fun still(
        input: String,
        patch: String,
        left: Int,
        top: Int,
        startMs: Long,
        endMs: Long,
        output: String,
    ): FfmpegCommand = FfmpegCommand(
        listOf(
            "-hide_banner", "-y", "-i", input, "-i", patch,
            "-filter_complex",
            "[0:v][1:v]overlay=x=$left:y=$top:enable='between(t,${fmt("%.3f", startMs / 1000.0)},${fmt("%.3f", endMs / 1000.0)})'[v]",
            "-map", "[v]", "-map", "0:a?",
            "-c:v", "libx264", "-crf", "17", "-preset", "veryfast", "-pix_fmt", "yuv420p",
            "-c:a", "copy", output,
        ),
    )

    /**
     * The slot a frame at [frameIndex] belongs to: its clip, and so whether it
     * is filled on its own or takes the clip's one fill. Frames outside every
     * slot (an open-ended clip, or a gap) are left alone.
     */
    fun slotAt(frameIndex: Int, fps: Double, slots: List<ClipFillSlot>): ClipFillSlot? {
        if (fps <= 0.0) return null
        val atMs = (frameIndex / fps * 1000.0).toLong()
        return slots.firstOrNull { atMs >= it.startMs && atMs < it.endMs }
            ?: slots.lastOrNull { atMs == it.endMs }
    }

    /** The crop the model is shown for [box] in a [width] × [height] frame, in pixels of that frame. */
    fun crop(box: InpaintArea.Box, width: Int, height: Int): InpaintArea.Box =
        InpaintArea.crop(box, width, height)

    /** True when the frame at [frameIndex] is the first of its clip: the one the still path fills. */
    fun isFirstOfClip(frameIndex: Int, fps: Double, slots: List<ClipFillSlot>): Boolean {
        val slot = slotAt(frameIndex, fps, slots) ?: return false
        if (slot.fill.path != FillPath.STILL) return false
        val previous = slotAt(frameIndex - 1, fps, slots)
        return previous?.clipId != slot.clipId
    }
}
