package com.cuscus.ffmpeggui.desktop

import com.cuscus.ffmpeggui.core.model.MediaInfo
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DesktopProxiesTest {

    private fun info(width: Int, height: Int, still: Boolean = false) =
        MediaInfo.of(4000, true, width, height, 1024, true, still)

    /** A runner that writes the output the real encoder would, without running ffmpeg. */
    private class FakeRunner(private val bytes: Int = 2048) : ProxyRunner {
        var calls = 0
        override suspend fun run(arguments: List<String>, progressFile: File, durationMs: Long, onProgress: (Float) -> Unit): Pair<Int, String> {
            calls++
            onProgress(.5f)
            File(arguments.last()).writeBytes(ByteArray(bytes))
            onProgress(1f)
            return 0 to ""
        }
    }

    @Test fun automaticOnlyCopiesHeavyFootage() {
        assertFalse(PreviewPolicy.wantsCopy(PreviewQuality.AUTOMATIC, info(1280, 720)))
        assertTrue(PreviewPolicy.wantsCopy(PreviewQuality.AUTOMATIC, info(1920, 1080)))
        assertTrue(PreviewPolicy.wantsCopy(PreviewQuality.AUTOMATIC, info(3840, 2160)))
    }

    @Test fun fullQualityNeverCopiesAndPreviewCopyAlwaysDoes() {
        assertFalse(PreviewPolicy.wantsCopy(PreviewQuality.FULL, info(3840, 2160)))
        assertTrue(PreviewPolicy.wantsCopy(PreviewQuality.PREVIEW, info(854, 480)))
    }

    @Test fun stillPicturesAndSoundAreNeverCopied() {
        assertFalse(PreviewPolicy.wantsCopy(PreviewQuality.PREVIEW, info(4000, 3000, still = true)))
        assertFalse(PreviewPolicy.wantsCopy(PreviewQuality.PREVIEW, MediaInfo.of(4000, false, 0, 0, 1024, true)))
    }

    @Test fun copyIsHalfSizeAndNeverTallerThanTheCap() {
        assertEquals(540, PreviewPolicy.heightFor(info(3840, 2160)))
        assertEquals(540, PreviewPolicy.heightFor(info(1920, 1080)))
        assertEquals(360, PreviewPolicy.heightFor(info(1280, 720)))
        assertEquals(360, PreviewPolicy.heightFor(info(640, 360)))
        PreviewPolicy.heightFor(info(1920, 1079)).let {assertEquals(0, it % 2)}
    }

    @Test fun copyNeedsRoomForThreeTimesTheSource() {
        val source = 100L * 1024 * 1024
        assertTrue(ProxySpace.enough(source * 3 + ProxySpace.HEADROOM_BYTES + 1, source))
        assertFalse(ProxySpace.enough(source * 3 + ProxySpace.HEADROOM_BYTES - 1, source))
    }

    @Test fun commandScalesToTheCopyHeightWithShortKeyframes() {
        val root = Files.createTempDirectory("proxies-test").toFile()
        try {
            val command = DesktopProxies(root).command(File("/tmp/a.mp4"), 540, File("/tmp/out.mp4"), File("/tmp/progress.txt"))
            assertTrue(command.joinToString(" ").contains("scale=-2:540"))
            val group = command.indexOf("-g")
            assertEquals("25", command[group + 1])
            assertEquals("/tmp/out.mp4", command.last())
        } finally { root.deleteRecursively() }
    }

    @Test fun keyFollowsTheFileAndTheHeight() {
        val root = Files.createTempDirectory("proxies-test").toFile()
        val source = File(root, "clip.mp4").apply { writeBytes(ByteArray(1000)) }
        try {
            val proxies = DesktopProxies(root)
            assertEquals(proxies.key(source, 540), proxies.key(source, 540))
            assertNotEquals(proxies.key(source, 540), proxies.key(source, 360))
            val before = proxies.key(source, 540)
            source.writeBytes(ByteArray(2000))
            source.setLastModified(source.lastModified() + 5000)
            assertNotEquals(before, proxies.key(source, 540))
        } finally { root.deleteRecursively() }
    }

    @Test fun buildMakesAReusableCopyAndReadyFindsIt() = runBlocking {
        val root = Files.createTempDirectory("proxies-test").toFile()
        val source = File(root, "clip.mp4").apply { writeBytes(ByteArray(1000)) }
        try {
            val runner = FakeRunner()
            val proxies = DesktopProxies(File(root, "cache").apply { mkdirs() }, runner)
            assertNull(proxies.ready(source, 540))
            val progress = mutableListOf<Float>()
            val copy = proxies.build(source, info(1920, 1080), 540) { progress += it }
            assertTrue(copy.isFile)
            assertEquals(1, runner.calls)
            assertTrue(progress.isNotEmpty() && progress.last() == 1f)
            assertEquals(copy.absolutePath, proxies.ready(source, 540)?.absolutePath)
            assertEquals(0, proxies.root.listFiles()!!.count { it.name.startsWith("proxy-") && it.name.endsWith(".tmp") })
        } finally { root.deleteRecursively() }
    }

    @Test fun failedEncodeLeavesNoCopy() = runBlocking {
        val root = Files.createTempDirectory("proxies-test").toFile()
        val source = File(root, "clip.mp4").apply { writeBytes(ByteArray(1000)) }
        try {
            val failing = ProxyRunner { _, _, _, _ -> 1 to "Unknown encoder" }
            val proxies = DesktopProxies(File(root, "cache").apply { mkdirs() }, failing)
            val error = runCatching { proxies.build(source, info(1920, 1080), 540) }.exceptionOrNull()
            assertNotNull(error)
            assertTrue(error!!.message!!.contains("Preview copy failed"))
            assertNull(proxies.ready(source, 540))
            assertEquals(0, proxies.root.listFiles()!!.size)
        } finally { root.deleteRecursively() }
    }

    @Test fun unreadableSourceIsRefusedBeforeAnyEncode() = runBlocking {
        val root = Files.createTempDirectory("proxies-test").toFile()
        try {
            val runner = FakeRunner()
            val proxies = DesktopProxies(File(root, "cache").apply { mkdirs() }, runner)
            assertNotNull(runCatching { proxies.build(File(root, "missing.mp4"), info(1920, 1080), 540) }.exceptionOrNull())
            assertEquals(0, runner.calls)
        } finally { root.deleteRecursively() }
    }

    @Test fun pruneKeepsFreshAndNamedCopies() {
        val root = Files.createTempDirectory("proxies-test").toFile()
        try {
            val proxies = DesktopProxies(root)
            val fresh = File(root, "fresh.mp4").apply { writeBytes(ByteArray(10)) }
            val stale = File(root, "stale.mp4").apply { writeBytes(ByteArray(10)); setLastModified(System.currentTimeMillis() - 30L * 24 * 3600 * 1000) }
            val keptStale = File(root, "kept.mp4").apply { writeBytes(ByteArray(10)); setLastModified(System.currentTimeMillis() - 30L * 24 * 3600 * 1000) }
            assertEquals(1, proxies.prune(setOf("kept.mp4")))
            assertTrue(fresh.isFile)
            assertTrue(keptStale.isFile)
            assertFalse(stale.exists())
            assertEquals(2, proxies.clear())
            assertEquals(0L, proxies.totalBytes())
        } finally { root.deleteRecursively() }
    }

    @Test fun heavyFootageGetsACopyAndTheEditorDecodesIt() = runBlocking {
        val root = Files.createTempDirectory("proxies-controller").toFile()
        val media = File(root, "heavy.mp4").apply { writeBytes(ByteArray(4096)) }
        val cache = File(root, "cache").apply { mkdirs() }
        val runner = FakeRunner()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = EditorController(scope, DesktopAutosave(File(root, "recovery")), DesktopProxies(cache, runner))
        try {
            controller.project = DesktopProject.create(DesktopSource(media.path, info(3840, 2160)))
            controller.refreshPreviewCopies()
            assertEquals(1, runner.calls)
            assertTrue(controller.previewCopyStatus.startsWith("Preview copies ready"))
            val used = controller.media.previewPath(media.path)
            assertNotEquals(media.path, used)
            assertTrue(File(used).isFile)
            assertEquals(used, controller.media.previewPath(media.path))
        } finally { controller.close(); scope.cancel(); root.deleteRecursively() }
    }

    @Test fun fullQualityMakesNoCopyAndSaysSo() = runBlocking {
        val root = Files.createTempDirectory("proxies-controller").toFile()
        val media = File(root, "heavy.mp4").apply { writeBytes(ByteArray(4096)) }
        val cache = File(root, "cache").apply { mkdirs() }
        val runner = FakeRunner()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = EditorController(scope, DesktopAutosave(File(root, "recovery")), DesktopProxies(cache, runner))
        try {
            controller.project = DesktopProject.create(DesktopSource(media.path, info(3840, 2160)))
            controller.usePreviewQuality(PreviewQuality.FULL)
            assertEquals(0, runner.calls)
            assertEquals(media.path, controller.media.previewPath(media.path))
            assertTrue(controller.previewCopyStatus.startsWith("Full quality"))
        } finally { controller.close(); scope.cancel(); root.deleteRecursively() }
    }

    @Test fun buildCreatesTheCacheFolderItNeeds() = runBlocking {
        val root = Files.createTempDirectory("proxies-test").toFile()
        val source = File(root, "clip.mp4").apply { writeBytes(ByteArray(1000)) }
        try {
            // The cache folder does not exist yet: its free space must not read as zero.
            val proxies = DesktopProxies(File(root, "cache/not/yet/there"), FakeRunner())
            val copy = proxies.build(source, info(3840, 2160), 540)
            assertTrue(copy.isFile)
        } finally { root.deleteRecursively() }
    }
}
