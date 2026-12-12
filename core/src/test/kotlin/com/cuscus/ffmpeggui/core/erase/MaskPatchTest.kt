package com.cuscus.ffmpeggui.core.erase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaskPatchTest {

    private val width = 640
    private val height = 360

    private fun painted(rect: InpaintArea.Box): BooleanArray = BooleanArray(width * height) { i ->
        val x = i % width
        val y = i / width
        x >= rect.left && x < rect.right && y >= rect.top && y < rect.bottom
    }

    @Test
    fun `the box is the paint, and nothing painted makes no patch`() {
        val paint = InpaintArea.Box(100, 50, 140, 70)
        val patch = MaskPatch.of(painted(paint), width, height, growBy = 4)
        assertNotNull(patch)
        assertEquals(paint, patch!!.box)
        assertNull(MaskPatch.of(BooleanArray(width * height), width, height, growBy = 4))
    }

    @Test
    fun `the model sees a square of its own around the paint, inside the frame`() {
        val patch = MaskPatch.of(painted(InpaintArea.Box(100, 50, 140, 70)), width, height, growBy = 4)!!
        // A small region is shown in the model's own square, cut to the frame.
        assertEquals(512, patch.crop.width)
        assertEquals(360, patch.crop.height)
        assertEquals(0, patch.crop.left)
        assertEquals(0, patch.crop.top)
        // A region at the far corner is still entirely inside the frame.
        val corner = MaskPatch.of(painted(InpaintArea.Box(600, 330, 640, 360)), width, height, growBy = 4)!!
        assertTrue(corner.crop.left >= 0 && corner.crop.top >= 0)
        assertTrue(corner.crop.right <= width && corner.crop.bottom <= height)
        assertEquals(width, corner.crop.right)
        assertEquals(height, corner.crop.bottom)
    }

    @Test
    fun `only the painted part of the square is marked, in the same proportion`() {
        val paint = InpaintArea.Box(100, 50, 140, 70)
        val patch = MaskPatch.of(painted(paint), width, height, growBy = 4)!!
        val n = InpaintArea.SIDE
        assertEquals(n * n, patch.letters.size)
        val marked = patch.letters.count { it }
        val expected = paint.width.toDouble() * paint.height * n * n / (patch.crop.width.toDouble() * patch.crop.height)
        // The square covers a block of the frame, so the count is the paint's own share
        // of it, to within a block or two at the edges.
        assertTrue("marked $marked against an expected $expected", marked > expected * 0.8 && marked < expected * 1.2)
        // The marked pixels sit where the paint is: the top left of the square is not marked.
        assertTrue(!patch.letters[0])
    }

    @Test
    fun `a painted frame with no room around it still gets a crop inside the frame`() {
        val all = BooleanArray(width * height) { true }
        val patch = MaskPatch.of(all, width, height, growBy = 4)!!
        assertEquals(InpaintArea.Box(0, 0, width, height), patch.box)
        assertEquals(InpaintArea.Box(0, 0, width, height), patch.crop)
        assertTrue(patch.letters.all { it })
    }
}
