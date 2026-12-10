package com.cuscus.ffmpeggui.core.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewCopyTest {

    @Test
    fun `a preview that is keeping time is given no copy`() {
        assertFalse(PreviewCopyPolicy.wantsCopy(keepingTime = true, width = 3840, height = 2160, isVideo = true, isStill = false))
    }

    @Test
    fun `a preview that is not keeping time is given a copy of heavy footage`() {
        assertTrue(PreviewCopyPolicy.wantsCopy(keepingTime = false, width = 3840, height = 2160, isVideo = true, isStill = false))
        assertTrue(PreviewCopyPolicy.wantsCopy(keepingTime = false, width = 1920, height = 1080, isVideo = true, isStill = false))
    }

    @Test
    fun `footage that is already small is never copied`() {
        assertFalse(PreviewCopyPolicy.wantsCopy(keepingTime = false, width = 1280, height = 720, isVideo = true, isStill = false))
        assertFalse(PreviewCopyPolicy.wantsCopy(keepingTime = false, width = 854, height = 480, isVideo = true, isStill = false))
    }

    @Test
    fun `a still picture is never copied`() {
        assertFalse(PreviewCopyPolicy.wantsCopy(keepingTime = false, width = 4000, height = 3000, isVideo = true, isStill = true))
        assertFalse(PreviewCopyPolicy.wantsCopy(keepingTime = false, width = 4000, height = 3000, isVideo = false, isStill = false))
    }

    @Test
    fun `a machine that cannot keep time is given the smallest copy it can play`() {
        // Nothing known about the rate: the smallest copy, since the picture is already failing.
        assertEquals(360, PreviewCopyPolicy.heightFor(rung = 0f, sourceHeight = 2160))
        // The source is smaller than the floor: the copy is the source's own height.
        assertEquals(300, PreviewCopyPolicy.heightFor(rung = 0f, sourceHeight = 300))
    }

    @Test
    fun `the lower the preview has gone the smaller the copy`() {
        assertEquals(720, PreviewCopyPolicy.heightFor(rung = 30f, sourceHeight = 2160))
        assertEquals(540, PreviewCopyPolicy.heightFor(rung = 24f, sourceHeight = 2160))
        assertEquals(360, PreviewCopyPolicy.heightFor(rung = 15f, sourceHeight = 2160))
    }

    @Test
    fun `a copy is never an enlargement and is always even`() {
        assertEquals(720, PreviewCopyPolicy.heightFor(rung = 30f, sourceHeight = 1080))
        assertEquals(300, PreviewCopyPolicy.heightFor(rung = 15f, sourceHeight = 300))
        assertEquals(0, PreviewCopyPolicy.heightFor(rung = 15f, sourceHeight = 721) % 2)
    }

    @Test
    fun `the sound is copied, not re-encoded`() {
        val command = PreviewCopyPolicy.command("in.mp4", "out.mp4", 540, "progress.txt")
        val audio = command.indexOf("-c:a")
        assertEquals("copy", command[audio + 1])
        assertTrue(command.contains("scale=-2:540:flags=fast_bilinear"))
        assertEquals("out.mp4", command.last())
    }

    @Test
    fun `a copy is kept under a name that changes with the file`() {
        val before = PreviewCopyPolicy.key("/film/a.mp4|100|1", 540)
        val after = PreviewCopyPolicy.key("/film/a.mp4|100|2", 540)
        assertTrue(before != after)
        assertTrue(before.endsWith("-p540"))
        assertEquals(before, PreviewCopyPolicy.key("/film/a.mp4|100|1", 540))
    }
}
