package com.cuscus.ffmpeggui.core.model

import com.cuscus.ffmpeggui.core.command.boxIn
import com.cuscus.ffmpeggui.core.erase.InpaintArea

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

    /**
     * Filled in by an inpainting model, once for the whole shot: the clip is
     * checked first, and only a locked-off shot (the camera still, the mark
     * still) is filled this way, since what is behind the box is then the same
     * in every frame. One fill, reused: the closest to the mark never being
     * there that a phone can do. A shot that moves falls back to
     * [AI_FAST] or [AI_BEST], and the panel says which path ran.
     */
    AI_STILL,

    /**
     * Filled in by MI-GAN (MIT), frame by frame: what is behind the box is
     * worked out anew for each frame, so the picture moving behind the mark is
     * followed. About a second a frame on a phone.
     */
    AI_FAST,

    /**
     * Filled in by LaMa (Apache 2.0), frame by frame: better than [AI_FAST] on
     * large and structured holes, seconds a frame, so kept to short clips.
     */
    AI_BEST,
}

/**
 * What inside the watermark box is taken away.
 *
 * [AUTO] is the app deciding, and the default: the letters when it read them clearly in the
 * frames (see GlyphMask), the whole box when it did not.
 * [BOX] is every pixel in the box: the safe answer, and the one that cannot guess wrong.
 * [GLYPHS] is only the letters, whatever the read says: it keeps the background that did not
 * need touching, but it needs motion behind the mark and it can be wrong, so picking it
 * means the app does it and says what it thinks rather than refusing.
 */
enum class WatermarkMask {
    AUTO,
    BOX,
    GLYPHS,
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
    /** What inside the box is taken away: all of it, or just the letters found in it. */
    val mask: WatermarkMask = WatermarkMask.AUTO,
) {
    /** The only methods that can take the letters and nothing else. */
    val canTakeLetters: Boolean
        get() = method == WatermarkMethod.AI_STILL ||
            method == WatermarkMethod.AI_FAST ||
            method == WatermarkMethod.AI_BEST

    /**
     * What the fill may act on. Fill and Blur work on the box and nothing else, so a choice of
     * letters stored while an AI fill was picked cannot reach them: it reads as the box. The
     * choice itself is kept, so picking an AI fill again finds it as he left it.
     */
    val effectiveMask: WatermarkMask
        get() = if (canTakeLetters) mask else WatermarkMask.BOX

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

    /**
     * The box in the pixels of a [frameWidth] x [frameHeight] frame, as the AI
     * fills work on it: the same box the filters use, so switching from Fill to
     * an AI fill does not move it. Null when the frame is too small to hold one.
     */
    fun pixels(frameWidth: Int, frameHeight: Int): InpaintArea.Box? {
        val box = boxIn(frameWidth, frameHeight) ?: return null
        return InpaintArea.Box(box.x, box.y, box.x + box.width, box.y + box.height)
    }

    companion object {
        /** The box a new one starts as: where a logo usually sits, in the top right corner. */
        const val DEFAULT_LEFT = 0.66f
        const val DEFAULT_TOP = 0.04f
        const val DEFAULT_WIDTH = 0.30f
        const val DEFAULT_HEIGHT = 0.13f

        /**
         * A box is never thinner than this fraction of the frame's side: about
         * eight pixels across a 1280 wide frame, which is under a small logo
         * and still what delogo fills sensibly. A watermark box is drawn far
         * smaller than a crop, which keeps its own, much larger, minimum.
         */
        const val MIN_SIDE = 0.006f
    }
}
