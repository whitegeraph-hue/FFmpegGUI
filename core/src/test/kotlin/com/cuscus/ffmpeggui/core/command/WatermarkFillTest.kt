package com.cuscus.ffmpeggui.core.command

import com.cuscus.ffmpeggui.core.erase.ClipFill
import com.cuscus.ffmpeggui.core.erase.ClipFillSlot
import com.cuscus.ffmpeggui.core.erase.FillPath
import com.cuscus.ffmpeggui.core.erase.FillPlan
import com.cuscus.ffmpeggui.core.erase.InpaintArea
import com.cuscus.ffmpeggui.core.model.WatermarkMethod
import com.cuscus.ffmpeggui.core.timeline.Clip
import com.cuscus.ffmpeggui.core.timeline.Timeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The commands the AI fills run, and which frames belong to which clip. */
class WatermarkFillTest {

    private val timeline = Timeline(
        listOf(
            Clip(id = "a", sourceId = "s", startMs = 0, endMs = 2000),
            Clip(id = "b", sourceId = "s", startMs = 2000, endMs = 4000),
        ),
    )

    @Test
    fun `a locked-off clip and a moving one are filled differently in the same plan`() {
        val plan = FillPlan.of(
            timeline = timeline,
            method = WatermarkMethod.AI_STILL,
            frames = mapOf("a" to 60, "b" to 60),
            still = mapOf("a" to true, "b" to false),
        )
        assertEquals(FillPath.STILL, plan.slots[0].fill.path)
        assertEquals(FillPath.EVERY_FRAME, plan.slots[1].fill.path)
        assertTrue(plan.slots[1].fill.fellBack)
        assertEquals(1, plan.stillCount)
        assertEquals(1, plan.fellBackCount)
    }

    @Test
    fun `each clip starts where the one before it ended`() {
        val plan = FillPlan.of(timeline, WatermarkMethod.AI_FAST, emptyMap(), emptyMap())
        assertEquals(0L, plan.slots[0].startMs)
        assertEquals(2000L, plan.slots[0].endMs)
        assertEquals(2000L, plan.slots[1].startMs)
        assertEquals(4000L, plan.slots[1].endMs)
    }

    @Test
    fun `frames land in their own clip`() {
        val plan = FillPlan.of(timeline, WatermarkMethod.AI_STILL, emptyMap(), mapOf("a" to true))
        assertEquals("a", WatermarkFill.slotAt(0, 30.0, plan.slots)?.clipId)
        assertEquals("a", WatermarkFill.slotAt(59, 30.0, plan.slots)?.clipId)
        assertEquals("b", WatermarkFill.slotAt(60, 30.0, plan.slots)?.clipId)
        assertEquals("b", WatermarkFill.slotAt(119, 30.0, plan.slots)?.clipId)
    }

    @Test
    fun `only the first frame of a still clip is filled`() {
        val plan = FillPlan.of(timeline, WatermarkMethod.AI_STILL, emptyMap(), mapOf("a" to true, "b" to true))
        assertTrue(WatermarkFill.isFirstOfClip(0, 30.0, plan.slots))
        assertFalse(WatermarkFill.isFirstOfClip(1, 30.0, plan.slots))
        assertTrue(WatermarkFill.isFirstOfClip(60, 30.0, plan.slots))
    }

    @Test
    fun `a clip filled frame by frame has no first frame to keep`() {
        val slot = ClipFillSlot("a", 0, 2000, ClipFill(FillPath.EVERY_FRAME, WatermarkMethod.AI_FAST, 60))
        assertFalse(WatermarkFill.isFirstOfClip(0, 30.0, listOf(slot)))
    }

    @Test
    fun `the still path is laid over its own clip only`() {
        val command = WatermarkFill.still("/in.mp4", "/patch.png", 541, 0, 2000, 4000, "/out.mp4")
        val graph = command.arguments[command.arguments.indexOf("-filter_complex") + 1]
        assertTrue(graph.contains("enable='between(t,2.000,4.000)'"))
        assertTrue(graph.contains("overlay=x=541:y=0"))
    }

    @Test
    fun `the frames are taken out and put back at the same rate`() {
        val extract = WatermarkFill.extract("/in.mp4", "/work/frames")
        assertEquals("/work/frames/%06d.png", extract.arguments.last())
        val encode = WatermarkFill.encode("/in.mp4", "/work/frames", 30.0, "/out.mp4")
        assertTrue(encode.arguments.contains("30.000000"))
        assertEquals("/out.mp4", encode.arguments.last())
        // The sound is taken from the original, never from the pictures.
        assertNotEquals(encode.arguments.indexOf("-i"), encode.arguments.lastIndexOf("-i"))
    }

    @Test
    fun `the crop the model sees holds the box`() {
        val crop = WatermarkFill.crop(InpaintArea.Box(880, 590, 1200, 654), 1280, 720)
        assertTrue(crop.left <= 880 && crop.top <= 590)
        assertTrue(crop.right >= 1200 || crop.right == 1280)
        assertTrue(maxOf(crop.width, crop.height) >= InpaintArea.SIDE)
    }

    @Test
    fun `the patch is the model's square around the box, not the whole frame`() {
        val command = WatermarkFill.extractPatch("/in.mp4", "/work/frames", InpaintArea.Box(500, 40, 900, 120))
        val filter = command.arguments[command.arguments.indexOf("-vf") + 1]
        assertTrue(filter.startsWith("crop=400:80:500:40,"))
        assertTrue(filter.contains("scale=512:512"))
        assertTrue(command.arguments.contains("/work/frames/%06d.png"))
    }

    @Test
    fun `the patches go back over the frame at the box, and the sound is kept`() {
        val command = WatermarkFill.encodePatches(
            "/in.mp4", "/work/frames", 30.0, InpaintArea.Box(500, 40, 900, 120), "/out.mp4",
        )
        val graph = command.arguments[command.arguments.indexOf("-filter_complex") + 1]
        assertTrue(graph.contains("scale=400:80"))
        assertTrue(graph.contains("overlay=x=500:y=40"))
        assertTrue(command.arguments.contains("1:a?"))
    }
}
