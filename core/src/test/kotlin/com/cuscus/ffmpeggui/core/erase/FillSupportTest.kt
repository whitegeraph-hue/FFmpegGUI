package com.cuscus.ffmpeggui.core.erase

import com.cuscus.ffmpeggui.core.model.Effects
import com.cuscus.ffmpeggui.core.timeline.Clip
import com.cuscus.ffmpeggui.core.timeline.Timeline
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the AI fills keep, and when they stop relying on where a clip sits. */
class FillSupportTest {

    @Test
    fun `the app's own H 264 formats are kept`() {
        assertTrue(FillSupport.keepsFormat("mp4"))
        assertTrue(FillSupport.keepsFormat("MKV"))
        assertFalse(FillSupport.keepsFormat("webm"))
        assertFalse(FillSupport.keepsFormat("gif"))
    }

    @Test
    fun `a project at normal speed has no speed change`() {
        val timeline = Timeline(listOf(Clip(id = "a", sourceId = "s", startMs = 0, endMs = 2000)))
        assertFalse(FillSupport.speedChanges(timeline, Effects()))
    }

    @Test
    fun `a clip played at twice the speed is a speed change`() {
        val timeline = Timeline(
            listOf(Clip(id = "a", sourceId = "s", startMs = 0, endMs = 2000, effects = Effects(speed = 2f))),
        )
        assertTrue(FillSupport.speedChanges(timeline, Effects()))
    }

    @Test
    fun `the whole video slowed down is a speed change`() {
        val timeline = Timeline(listOf(Clip(id = "a", sourceId = "s", startMs = 0, endMs = 2000)))
        assertTrue(FillSupport.speedChanges(timeline, Effects(speed = 0.5f)))
    }
}
