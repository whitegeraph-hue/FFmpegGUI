package com.cuscus.ffmpeggui.core.erase

import com.cuscus.ffmpeggui.core.model.WatermarkMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The locked-off test: what a still shot looks like in its band, and what a
 * shot that moves looks like, so that one fill is only ever reused on frames
 * that really are the same.
 */
class StillShotTest {

    private val width = 64
    private val height = 64

    /** A box well inside the picture, so the band around it is whole. */
    private val box = InpaintArea.Box(20, 20, 44, 32)

    private fun frame(grey: Int) = IntArray(width * height) { grey shl 16 or (grey shl 8) or grey }

    @Test
    fun `frames that do not change are a still shot`() {
        val frames = List(StillShot.SAMPLES) { frame(90) }
        assertTrue(StillShot.still(frames, width, height, box))
    }

    @Test
    fun `a band that changes is not`() {
        val frames = listOf(frame(90), frame(90), frame(96), frame(90))
        assertFalse(StillShot.still(frames, width, height, box))
    }

    @Test
    fun `the box itself is not looked at`() {
        // Only the box changes: the mark is not what tells a still shot from a moving one.
        val first = frame(90)
        val second = frame(90)
        for (y in box.top until box.bottom) for (x in box.left until box.right) second[y * width + x] = 0
        assertTrue(StillShot.still(listOf(first, second), width, height, box))
    }

    @Test
    fun `a change under the tolerance is still a still shot`() {
        val frames = listOf(frame(90), frame(91))
        assertTrue(StillShot.still(frames, width, height, box))
    }

    @Test
    fun `one frame says nothing against another`() {
        assertTrue(StillShot.still(listOf(frame(10)), width, height, box))
    }

    @Test
    fun `the band is the box grown, kept inside the picture`() {
        val band = StillShot.band(box, width, height, 12)!!
        assertEquals(InpaintArea.Box(8, 8, 56, 44), band)
        val atEdge = StillShot.band(InpaintArea.Box(0, 0, 20, 20), width, height, 12)!!
        assertEquals(0, atEdge.left)
        assertEquals(0, atEdge.top)
    }

    @Test
    fun `the difference is the mean over the band only`() {
        val a = frame(100)
        val b = frame(100)
        // One pixel in the band, 10 levels apart, of the band's own pixels.
        b[10 * width + 10] = 110 shl 16 or (110 shl 8) or 110
        val band = StillShot.band(box, width, height, 8)!!
        val d = StillShot.difference(a, b, width, band, box)
        assertTrue(d > 0f)
        assertTrue(d < 1f)
    }
}

/** The estimate said in plain words, before anything starts. */
class InpaintTimeTest {

    @Test
    fun `only the frame by frame methods have an estimate`() {
        assertNull(InpaintTime.estimate(WatermarkMethod.FILL, 100))
        assertNull(InpaintTime.estimate(WatermarkMethod.BLUR, 100))
        assertNull(InpaintTime.estimate(WatermarkMethod.AI_STILL, 100))
        assertTrue(InpaintTime.estimate(WatermarkMethod.AI_FAST, 100)!! > 0)
    }

    @Test
    fun `the estimate grows with the clip`() {
        val short = InpaintTime.estimate(WatermarkMethod.AI_FAST, 30)!!
        val long = InpaintTime.estimate(WatermarkMethod.AI_FAST, 300)!!
        assertTrue(long > short * 5)
    }

    @Test
    fun `LaMa is the slower of the two`() {
        assertTrue(
            InpaintTime.estimate(WatermarkMethod.AI_BEST, 100)!! >
                InpaintTime.estimate(WatermarkMethod.AI_FAST, 100)!!,
        )
    }

    @Test
    fun `the words are plain time`() {
        assertEquals("under a minute", InpaintTime.words(1_000))
        assertEquals("under a minute", InpaintTime.words(59_000))
        assertEquals("about 4 minutes", InpaintTime.words(4 * 60_000L))
        assertEquals("about 1 hour", InpaintTime.words(60 * 60_000L))
        assertEquals("about 1 hour 10 minutes", InpaintTime.words(70 * 60_000L))
    }

    @Test
    fun `an estimate is rounded up, never beaten by the work`() {
        assertEquals("about 2 minutes", InpaintTime.words(61_000))
    }
}
