package com.cuscus.ffmpeggui.core.erase

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/**
 * The letters inside a box, on frames built to behave like a video: a scene that moves behind
 * a logo that does not. The numbers here are the ones the panel's choice is decided on.
 */
class GlyphMaskTest {

    private val width = 120
    private val height = 80

    /** A rectangle of the box, in the box's own coordinates. */
    private class Mark(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun holds(x: Int, y: Int) = x in left until right && y in top until bottom
    }

    private fun argb(luma: Int): Int = (0xFF shl 24) or (luma shl 16) or (luma shl 8) or luma

    /**
     * [frames] frames of a scene sliding sideways, with [mark] laid on at [alpha] (1 = opaque).
     * The scene is a ramp plus a fixed pattern, so every frame differs from the last.
     */
    private fun frames(frames: Int, mark: Mark?, alpha: Double = 1.0, shift: Int = 7): List<IntArray> {
        val out = ArrayList<IntArray>(frames)
        for (f in 0 until frames) {
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    // A ramp sliding sideways, wrapping rather than clipping: a scene where every
                    // pixel really does change from frame to frame, so nothing stands still by
                    // accident (a clipped highlight would, and it would read as a mark).
                    val scene = (((x + f * shift) * 200 / width) % 200) + (y * 3) % 40
                    val value = if (mark != null && mark.holds(x, y)) {
                        (scene * (1.0 - alpha) + 255 * alpha).roundToInt().coerceIn(0, 255)
                    } else {
                        scene
                    }
                    pixels[y * width + x] = argb(value)
                }
            }
            out += pixels
        }
        return out
    }

    private fun iou(result: GlyphMask.Result, mark: Mark): Double {
        var inter = 0
        var union = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val truth = mark.holds(x, y)
                val said = result.mask[y * width + x]
                if (truth && said) inter++
                if (truth || said) union++
            }
        }
        return if (union == 0) 0.0 else inter.toDouble() / union
    }

    @Test
    fun aLogoOverAMovingSceneIsFoundAndIsConfident() {
        val mark = Mark(30, 20, 90, 44)
        val result = GlyphMask.of(frames(6, mark), width, height)
        assertTrue("the mask was not confident: ${result.note}", result.confident)
        assertTrue("IoU was ${iou(result, mark)} (${result.note})", iou(result, mark) > 0.9)
        // The point of the whole thing: only the letters are replaced, not the box.
        assertTrue("the mask covers ${result.share} of the box", result.share < 0.4f)
    }

    @Test
    fun aLockedOffShotIsNotConfident() {
        // Six identical frames: the mark cannot be told from the picture, so it must not claim it can.
        val still = frames(1, Mark(30, 20, 90, 44))
        val result = GlyphMask.of(List(6) { still.first() }, width, height)
        assertFalse("a still shot was called confident", result.confident)
        assertTrue("the note did not say why: ${result.note}", result.note.contains("does not move"))
    }

    @Test
    fun aBoxWithNoMarkInItIsNotConfident() {
        val result = GlyphMask.of(frames(6, null), width, height)
        assertFalse("an empty box was called confident: ${result.note}", result.confident)
    }
}
