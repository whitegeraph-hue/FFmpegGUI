package com.cuscus.ffmpeggui.core.model

/**
 * How what the box covers is taken away.
 */
enum class WatermarkMethod {
    /**
     * Filled in from the pixels around the box (FFmpeg's delogo): what was there
     * is gone, and the picture behind it is worked out from its border.
     */
    FILL,

    /**
     * Blurred over: the box's own copy, blurred, laid back where it was. For a
     * mark that moves (a fill smears across the frames it moves through), or a
     * background too busy to be guessed from its edges.
     */
    BLUR,
}

/**
 * A box over the whole video where a logo, or any other mark, is taken away,
 * as fractions (0..1) of the frame's width and height: the very box drawn on
 * the preview. It is applied once the frame is the one exported (after the
 * canvas and the output size), so the fractions are those of what is seen and
 * of what leaves the app.
 *
 * [method] says how the mark goes; [blurStrength] (0..1) how far the blur
 * reaches, and is used by [WatermarkMethod.BLUR] only.
 */
data class Watermark(
    val left: Float = DEFAULT_LEFT,
    val top: Float = DEFAULT_TOP,
    val width: Float = DEFAULT_WIDTH,
    val height: Float = DEFAULT_HEIGHT,
    val method: WatermarkMethod = WatermarkMethod.FILL,
    val blurStrength: Float = 0.5f,
) {
    /**
     * The box kept inside the frame, and never thinner than [MIN_SIDE] of it:
     * what the filter is built from, so that a box dragged over an edge, or a
     * sliver made by a tap, still takes something away instead of nothing.
     */
    fun clamped(): Watermark {
        val w = width.coerceIn(MIN_SIDE, 1f)
        val h = height.coerceIn(MIN_SIDE, 1f)
        return copy(
            width = w,
            height = h,
            left = left.coerceIn(0f, 1f - w),
            top = top.coerceIn(0f, 1f - h),
            blurStrength = blurStrength.coerceIn(0f, 1f),
        )
    }

    companion object {
        /** The box a new one starts as: where a logo usually sits, in the top right corner. */
        const val DEFAULT_LEFT = 0.66f
        const val DEFAULT_TOP = 0.04f
        const val DEFAULT_WIDTH = 0.30f
        const val DEFAULT_HEIGHT = 0.13f

        /** A box is never thinner than this fraction of the frame's side. */
        const val MIN_SIDE = 0.02f
    }
}
