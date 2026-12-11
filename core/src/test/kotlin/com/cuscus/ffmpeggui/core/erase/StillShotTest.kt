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
        // One pixel in the band (14, 14 is outside the box at 20..44 by 20..32), 10 levels apart.
        b[14 * width + 14] = 110 shl 16 or (110 shl 8) or 110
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

/** The path each clip takes, decided on that clip alone. */
class ClipFillTest {

    @Test
    fun `a locked-off shot takes the still path`() {
        val fill = ClipFill.decide(WatermarkMethod.AI_STILL, still = true, frames = 240)
        assertEquals(FillPath.STILL, fill.path)
        assertEquals(WatermarkMethod.AI_FAST, fill.method)
        assertFalse(fill.fellBack)
    }

    @Test
    fun `a shot that moves falls back, and says to what`() {
        val fill = ClipFill.decide(WatermarkMethod.AI_STILL, still = false, frames = 240)
        assertEquals(FillPath.EVERY_FRAME, fill.path)
        assertEquals(ClipFill.FALLBACK, fill.method)
        assertTrue(fill.fellBack)
    }

    @Test
    fun `LaMa keeps the still path when the shot qualifies`() {
        val fill = ClipFill.decide(WatermarkMethod.AI_BEST, still = true, frames = 90)
        assertEquals(FillPath.STILL, fill.path)
        assertEquals(WatermarkMethod.AI_BEST, fill.method)
    }

    @Test
    fun `each clip decides for itself`() {
        val still = ClipFill.decide(WatermarkMethod.AI_STILL, still = true, frames = 120)
        val moving = ClipFill.decide(WatermarkMethod.AI_STILL, still = false, frames = 120)
        assertEquals(FillPath.STILL, still.path)
        assertEquals(FillPath.EVERY_FRAME, moving.path)
        // The still path still pays to take the frames out and put them back, so it
        // grows with the clip; it is many times cheaper, not free.
        assertTrue(moving.estimateMillis > still.estimateMillis * 6)
    }

    @Test
    fun `the still path is one fill, and only the writing of the clip grows`() {
        val short = ClipFill.decide(WatermarkMethod.AI_STILL, still = true, frames = 30)
        val long = ClipFill.decide(WatermarkMethod.AI_STILL, still = true, frames = 3_000)
        // One model run either way; the difference is the clip being written back once.
        assertEquals(
            InpaintTime.ENCODE_MS_PER_FRAME * (3_000 - 30),
            long.estimateMillis - short.estimateMillis,
        )
        assertTrue(long.estimateMillis < long.frames * InpaintTime.FAST_MS_PER_FRAME)
    }

    @Test
    fun `a method he chose himself never counts as a fallback`() {
        val fast = ClipFill.decide(WatermarkMethod.AI_FAST, still = false, frames = 120)
        assertFalse(fast.fellBack)
        assertTrue(ClipFill.decide(WatermarkMethod.AI_STILL, still = false, frames = 120).fellBack)
    }

    @Test
    fun `fill and blur are never the still path`() {
        assertFalse(ClipFill.decide(WatermarkMethod.FILL, still = true, frames = 60).fellBack)
        assertEquals(FillPath.EVERY_FRAME, ClipFill.decide(WatermarkMethod.BLUR, still = true, frames = 60).path)
    }
}
