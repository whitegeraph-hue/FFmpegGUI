package com.cuscus.ffmpeggui.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadResumeTest {

    @Test
    fun `a part is carried on from where it stopped`() {
        // 120 MB of a 350 MB file, and the server agrees to continue.
        val plan = DownloadResume.of(
            partBytes = 120_000_000,
            status = 206,
            contentRange = "bytes 120000000-349906909/349906910",
            contentLength = 229_906_910,
        )
        assertEquals(120_000_000L, plan.from)
        assertEquals(349_906_910L, plan.total)
        assertFalse(plan.restart)
        assertFalse(plan.complete)
    }

    @Test
    fun `a server that sends the whole file starts that file again, cleanly`() {
        // 200 to a Range request: the part cannot be joined to the whole file.
        val plan = DownloadResume.of(partBytes = 120_000_000, status = 200, contentRange = null, contentLength = 349_906_910)
        assertEquals(0L, plan.from)
        assertEquals(349_906_910L, plan.total)
        assertTrue(plan.restart)
    }

    @Test
    fun `a part that is already the whole file is done, and one that is longer starts again`() {
        val done = DownloadResume.of(partBytes = 349_906_910, status = 416, contentRange = "bytes */349906910", contentLength = null)
        assertTrue(done.complete)
        assertEquals(349_906_910L, done.total)
        assertEquals(349_906_910L, done.from)
        // Longer than the file, or a range that does not line up: no guessing.
        val wrong = DownloadResume.of(partBytes = 400_000_000, status = 416, contentRange = "bytes */349906910", contentLength = null)
        assertTrue(wrong.restart)
        assertEquals(0L, wrong.from)
    }

    @Test
    fun `nothing on the phone is an ordinary download`() {
        val plan = DownloadResume.of(partBytes = 0, status = 200, contentRange = null, contentLength = 28_079_181)
        assertEquals(0L, plan.from)
        assertEquals(28_079_181L, plan.total)
        assertFalse(plan.restart)
        // A server that will not say how big it is leaves the total unknown, as before.
        assertNull(DownloadResume.of(partBytes = 0, status = 200, contentRange = null, contentLength = -1).total)
    }

    @Test
    fun `the whole size is read from the header, and its absence is not a guess`() {
        assertEquals(1_000L, DownloadResume.wholeOf("bytes 100-999/1000"))
        assertNull(DownloadResume.wholeOf("bytes 100-999/*"))
        assertNull(DownloadResume.wholeOf(null))
        assertNull(DownloadResume.wholeOf("nonsense"))
        // A 206 with a range that says where it starts is counted from the part when the whole size is not given.
        assertEquals(150L, DownloadResume.of(120, 206, "bytes 120-149/150", 30).total)
    }

    @Test
    fun `a range that does not start where the part ends starts that file again`() {
        // A 206 from the beginning, while 120 bytes are on the phone: joining them would put the
        // wrong bytes at the wrong place, so the part goes and the file is fetched from zero.
        val fromZero = DownloadResume.of(120, 206, "bytes 0-999/1000", 1000)
        assertEquals(0L, fromZero.from)
        assertTrue(fromZero.restart)
        assertFalse(fromZero.complete)
        assertEquals(1000L, fromZero.total)
        // A range that starts past the part, one that starts short of it, and one that says nothing.
        assertTrue(DownloadResume.of(120, 206, "bytes 200-999/1000", 800).restart)
        assertTrue(DownloadResume.of(120, 206, "bytes 100-999/1000", 900).restart)
        assertTrue(DownloadResume.of(120, 206, null, 900).restart)
        // And the offset that does line up is still a continue.
        assertFalse(DownloadResume.of(120, 206, "bytes 120-999/1000", 880).restart)
    }

    @Test
    fun `a 416 whose total is not what the part holds starts that file again`() {
        // The part is shorter than the file the server describes: the file is not complete, and the
        // part cannot be kept, so a plain request from zero is what happens next.
        val plan = DownloadResume.of(partBytes = 120, status = 416, contentRange = "bytes */1000", contentLength = null)
        assertTrue(plan.restart)
        assertEquals(0L, plan.from)
        assertFalse(plan.complete)
        // No total at all is the same: nothing to trust, start again.
        assertTrue(DownloadResume.of(120, 416, null, null).restart)
    }
}
