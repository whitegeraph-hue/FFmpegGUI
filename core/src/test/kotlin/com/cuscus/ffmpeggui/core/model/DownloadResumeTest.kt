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
        // A server that gives no length for a 206 is counted from the part: what has come plus what is coming.
        assertEquals(120L + 30L, DownloadResume.of(120, 206, null, 30).total)
    }
}
