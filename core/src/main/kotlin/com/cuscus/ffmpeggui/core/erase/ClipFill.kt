package com.cuscus.ffmpeggui.core.erase

import com.cuscus.ffmpeggui.core.model.WatermarkMethod

/** Which of the two ways a clip was filled in. */
enum class FillPath {
    /** One frame filled and reused: a locked-off shot, where what is behind the box never changes. */
    STILL,

    /** Every frame filled on its own: a shot that moves, so the picture behind the box changes. */
    EVERY_FRAME,
}

/**
 * What filling one clip did, decided on that clip alone: a locked-off shot in
 * an otherwise moving project takes the still path, and the moving clips
 * around it fall back on their own. Kept per clip so the panel can say what
 * each one took, rather than only what the last one did.
 *
 * [method] is the model that actually ran: the chosen one when the still path
 * took it, and [FALLBACK] when a shot that moves sent an [WatermarkMethod.AI_STILL]
 * clip to the frame by frame path. Pure, tested.
 */
data class ClipFill(
    val path: FillPath,
    val method: WatermarkMethod,
    val frames: Int,
    /** True when the clip was sent frame by frame because it moves, not because it was asked for. */
    val fellBack: Boolean = false,
) {

    /** How long the clip takes, said in plain words by [InpaintTime.words]. */
    val estimateMillis: Long
        get() = when (path) {
            // Filled once and laid over the clip in one encode: no frame is
            // written out, so only the encoding grows with the clip.
            FillPath.STILL -> InpaintTime.OVERHEAD_MS + InpaintTime.ENCODE_MS_PER_FRAME * frames
            FillPath.EVERY_FRAME -> InpaintTime.estimate(method, frames) ?: InpaintTime.OVERHEAD_MS
        }

    companion object {

        /**
         * What a shot that moves falls back to when the still path was asked
         * for: MI-GAN, the practical one on a phone and on a laptop's own
         * graphics. LaMa stays what he chooses for a short clip on purpose.
         */
        val FALLBACK = WatermarkMethod.AI_FAST

        /**
         * The path [method] takes for one clip of [frames], given whether that
         * clip alone was found to be a [still] shot.
         */
        fun decide(method: WatermarkMethod, still: Boolean, frames: Int): ClipFill {
            val count = frames.coerceAtLeast(1)
            val frameByFrame = when (method) {
                WatermarkMethod.FILL, WatermarkMethod.BLUR -> return ClipFill(FillPath.EVERY_FRAME, method, count)
                WatermarkMethod.AI_STILL -> FALLBACK
                WatermarkMethod.AI_FAST, WatermarkMethod.AI_BEST -> method
            }
            // A still shot is filled once, with whichever model was chosen: one
            // frame is cheap even with the slow one, and it is the better fill.
            return if (still) ClipFill(FillPath.STILL, frameByFrame, count)
            else ClipFill(FillPath.EVERY_FRAME, frameByFrame, count, fellBack = method == WatermarkMethod.AI_STILL)
        }
    }
}
