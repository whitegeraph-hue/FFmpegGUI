package com.cuscus.ffmpeggui.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelInstallTest {

    private val archive = InstallWeights.ARCHIVE
    private val files = InstallWeights.FILES

    @Test
    fun `each stage takes its share of the whole bar, not the whole bar`() {
        // 100 MB of a 400 MB archive: a quarter of the download, which is 62% of the job.
        val downloading = ModelInstall.Downloading(100_000_000, 400_000_000, "kokoro.tar.bz2")
        assertEquals(0.25f, downloading.stageFraction!!, 1e-4f)
        assertEquals(0.62f * 0.25f, downloading.fraction(archive)!!, 1e-4f)
        // Half unpacked: the download is behind us at full weight.
        assertEquals(0.62f + 0.30f * 0.5f, ModelInstall.Unpacking(200_000_000, 400_000_000).fraction(archive), 1e-4f)
        // Half checked: everything else is behind us.
        assertEquals(0.62f + 0.30f + 0.08f * 0.5f, ModelInstall.Verifying(50, 100).fraction(archive), 1e-4f)
        assertEquals(1f, ModelInstall.Ready.fraction(archive), 0f)
    }

    @Test
    fun `a model of its own files is all download and check, with nothing to unpack`() {
        val half = ModelInstall.Downloading(300, 600)
        assertEquals(0.85f * 0.5f, half.fraction(files)!!, 1e-4f)
        // Half checked is halfway through the last 15%.
        assertEquals(0.85f + 0.15f * 0.5f, ModelInstall.Verifying(300, 600).fraction(files), 1e-4f)
    }

    @Test
    fun `the bar never goes backwards as the job goes on`() {
        val steps = listOf(
            ModelInstall.Downloading(0, 400),
            ModelInstall.Downloading(200, 400),
            ModelInstall.Downloading(400, 400),
            ModelInstall.Unpacking(0, 400),
            ModelInstall.Unpacking(400, 400),
            ModelInstall.Verifying(0, 400),
            ModelInstall.Verifying(400, 400),
            ModelInstall.Ready,
        )
        val bars = steps.map { it.fraction(archive)!! }
        bars.zipWithNext().forEach { (before, after) ->
            assertTrue("$before then $after", after >= before - 1e-5f)
        }
        assertEquals(0f, bars.first(), 1e-6f)
        assertEquals(1f, bars.last(), 1e-6f)
    }

    @Test
    fun `a size the server did not give leaves the bar unknown rather than at nothing`() {
        val unknown = ModelInstall.Downloading(12_000_000, null, "lama_fp32.onnx")
        assertNull(unknown.stageFraction)
        assertNull(unknown.fraction(files))
        // It is still a download, and it still says how much has come down.
        assertTrue(unknown.running)
        assertEquals(12_000_000L, unknown.doneBytes)
        // The moment a stage with a known size starts, the bar is back.
        assertEquals(0.85f, ModelInstall.Verifying(0, 100).fraction(files), 1e-6f)
    }

    @Test
    fun `a failure is not a position on the bar`() {
        val failed = ModelInstall.Failed(ModelInstall.Reason.NO_SPACE, "ENOSPC")
        assertNull(failed.fraction(files))
        assertTrue(!failed.running)
        assertEquals(0f, ModelInstall.Downloading(0, 0).stageFraction ?: 0f, 0f)
    }
}
