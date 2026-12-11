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

    /** Where the pictures of the frames are written, under the job's own folder. */
    const val FRAMES = "frames"
    const val FRAME_PATTERN = "$FRAMES/%06d.png"

    /** The frames of [input] as numbered PNGs, every frame kept ([vsync] 0: no frame dropped or repeated). */
    fun extract(input: String, fps: Double): FfmpegCommand = FfmpegCommand(
        listOf(
            "-hide_banner", "-y", "-i", input,
            "-vsync", "0", "-start_number", "1",
            "-qscale:v", "1",
            FRAME_PATTERN,
        ),
    )

    /** The filled pictures written back as a video, with [input]'s sound kept as it was. */
    fun encode(input: String, fps: Double, output: String): FfmpegCommand = FfmpegCommand(
        listOf(
            "-hide_banner", "-y",
            "-framerate", fmt("%.6f", fps), "-start_number", "1", "-i", FRAME_PATTERN,
            "-i", input,
            "-map", "0:v:0", "-map", "1:a?",
            "-c:v", "libx264", "-crf", "17", "-preset", "veryfast", "-pix_fmt", "yuv420p",
            "-c:a", "copy", "-shortest", output,
        ),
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
