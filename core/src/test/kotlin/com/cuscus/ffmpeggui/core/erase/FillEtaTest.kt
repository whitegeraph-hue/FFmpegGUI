package com.cuscus.ffmpeggui.core.erase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The time left for a fill, proved on a run whose frames really are uneven: some 0.7 s, some
 * 1.3 s. The figure has to come down and stay down, not jump about with the last frame.
 */
class FillEtaTest {

    @Test
    fun theTimeLeftFallsSteadilyOnUnevenFrames() {
        val eta = FillEta()
        // 24 frames at about a second each, with the unevenness a phone really shows.
        val uneven = listOf(900L, 1100L, 700L, 1300L, 800L, 1200L, 950L, 1050L, 750L, 1250L, 1000L, 1000L)
        var at = 0L
        val steps = mutableListOf<FillEta.Step>()
        for (done in 1..24) {
            at += uneven[(done - 1) % uneven.size]
            steps += eta.frame(done, 24, at)
        }

        // The figure falls, or stays, at every single frame: it never goes back up.
        for (i in 1 until steps.size) {
            assertTrue(
                "time left went up at frame ${i + 1}: ${steps[i - 1].leftMs} then ${steps[i].leftMs}",
                steps[i].leftMs <= steps[i - 1].leftMs,
            )
        }
        // And it really is coming down, not stuck: the last quarter of the run says well under
        // the first quarter, and the finish says nothing left.
        assertTrue("no descent at all", steps.last().leftMs < steps[5].leftMs)
        assertEquals("the last frame has nothing left to fill", 0L, steps.last().leftMs)

        // The bar is the frames done, so it only moves forward.
        assertEquals(1f, steps.last().fraction, 0.0001f)
        for (i in 1 until steps.size) {
            assertTrue("bar went backwards at frame ${i + 1}", steps[i].fraction >= steps[i - 1].fraction)
        }
        println("FillEta: " + steps.joinToString { "${it.done}/24 ${it.leftMs}ms" })
    }
}
