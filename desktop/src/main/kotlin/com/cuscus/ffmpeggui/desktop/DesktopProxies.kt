package com.cuscus.ffmpeggui.desktop

import com.cuscus.ffmpeggui.core.model.MediaInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** What the editor decodes while you edit. Export always reads the original files. */
enum class PreviewQuality(val title: String, val detail: String) {
    AUTOMATIC("Automatic", "Make a preview copy only for footage too heavy to scrub smoothly. Recommended on a laptop."),
    FULL("Full quality", "Always decode the originals. Sharpest picture, slowest scrubbing."),
    PREVIEW("Preview copy", "Always use a half-size copy when one can be made. Fastest on weak hardware.");

    companion object {
        fun of(name: String?): PreviewQuality = entries.firstOrNull { it.name == name } ?: AUTOMATIC
    }
}

/** The low-spec rule for preview copies: which files get one, and how small it is. */
internal object PreviewPolicy {

    /** A preview copy is at most this tall. Half of a 1080-line source, a quarter of its pixels. */
    const val MAX_HEIGHT = 540
    const val MIN_HEIGHT = 360

    /** Above this many pixels a source is heavy enough that scrubbing it is worth a copy. */
    private const val AUTO_PIXELS = 1280L * 720L

    /** True when [info] should be previewed through a copy under [quality]. */
    fun wantsCopy(quality: PreviewQuality, info: MediaInfo): Boolean = when {
        !info.isVideo || info.isStill -> false
        quality == PreviewQuality.FULL -> false
        quality == PreviewQuality.PREVIEW -> info.width > 0 && info.height > 0
        else -> info.width.toLong() * info.height > AUTO_PIXELS
    }

    /** The height of the preview copy of [info]: half of it, within range, always even. */
    fun heightFor(info: MediaInfo): Int {
        val half = info.height / 2
        val clamped = half.coerceIn(MIN_HEIGHT, MAX_HEIGHT)
        return if (clamped % 2 == 0) clamped else clamped + 1
    }
}

/** Free space a preview copy needs before it is made: three times the source, plus headroom. */
internal object ProxySpace {
    const val HEADROOM_BYTES = 200L * 1024 * 1024

    fun enough(freeBytes: Long, sourceBytes: Long): Boolean = freeBytes > sourceBytes * 3 + HEADROOM_BYTES
}

/** Runs one preview-copy encode and reports how far it got. Injected so the policy can be tested without ffmpeg. */
fun interface ProxyRunner {
    suspend fun run(arguments: List<String>, progressFile: File, durationMs: Long, onProgress: (Float) -> Unit): Pair<Int, String>
}

/** The real encoder: an ffmpeg process whose progress file is read while it runs. */
internal class ProcessProxyRunner : ProxyRunner {
    override suspend fun run(arguments: List<String>, progressFile: File, durationMs: Long, onProgress: (Float) -> Unit): Pair<Int, String> = withContext(Dispatchers.IO) {
        val log = File.createTempFile("ffmpeggui-proxy-", ".log")
        var process: Process? = null
        try {
            process = ProcessBuilder(arguments).redirectErrorStream(true).redirectOutput(log).start()
            process.outputStream.close()
            while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
                currentCoroutineContext().ensureActive()
                onProgress(progressOf(progressFile, durationMs))
            }
            currentCoroutineContext().ensureActive()
            onProgress(progressOf(progressFile, durationMs))
            process.exitValue() to log.readText().takeLast(4000)
        } finally {
            process?.let { if (it.isAlive) { it.destroy(); if (!it.waitFor(2, TimeUnit.SECONDS)) it.destroyForcibly() } }
            log.delete()
        }
    }

    /** ffmpeg writes key=value lines to the progress file; out_time_us is microseconds encoded. */
    private fun progressOf(file: File, durationMs: Long): Float {
        if (durationMs <= 0) return 0f
        return runCatching {
            val line = file.takeIf { it.isFile }?.useLines { lines -> lines.lastOrNull { it.startsWith("out_time_us=") } } ?: return 0f
            val micros = line.substringAfter('=').trim().toLongOrNull() ?: return 0f
            (micros / 1000.0 / durationMs).toFloat().coerceIn(0f, 1f)
        }.getOrDefault(0f)
    }
}

/**
 * Small preview copies of heavy footage, kept in the user's cache folder.
 *
 * A copy is a plain H.264 file half the width and height of the source (never
 * taller than [PreviewPolicy.MAX_HEIGHT]) with a keyframe every second, so a
 * seek decodes a few frames instead of a 4K group. Nothing here is exported,
 * saved in a project, or uploaded: it is a decoding shortcut on this machine,
 * keyed to the file's path, size and modification time, so a changed source
 * never reuses a stale copy.
 */
class DesktopProxies(
    val root: File = defaultRoot(),
    private val runner: ProxyRunner = ProcessProxyRunner()
) {

    fun key(source: File, height: Int): String {
        val canonical = runCatching { source.canonicalPath }.getOrDefault(source.absolutePath)
        val text = "$canonical|${source.length()}|${source.lastModified()}|$height"
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(24) + "-p$height"
    }

    fun file(source: File, height: Int): File = File(root, "${key(source, height)}.mp4")

    /** The finished copy for [source], or null when there is none yet. */
    fun ready(source: File, height: Int): File? = file(source, height).takeIf { it.isFile && it.length() > 0 }

    /** ffmpeg arguments that make the copy: half size, one keyframe a second, small sound. */
    fun command(source: File, height: Int, output: File, progressFile: File): List<String> = listOf(
        "ffmpeg", "-nostdin", "-v", "error", "-y", "-i", source.path,
        "-vf", "scale=-2:$height:flags=fast_bilinear",
        "-c:v", "libx264", "-preset", "veryfast", "-crf", "25",
        "-g", "25", "-keyint_min", "25", "-sc_threshold", "0", "-pix_fmt", "yuv420p",
        "-c:a", "aac", "-b:a", "96k", "-ac", "2",
        "-movflags", "+faststart", "-progress", progressFile.path, "-nostats", output.path
    )

    /**
     * Makes the copy of [source] and returns it. Refuses, with a plain reason,
     * when the file cannot be read or the disk is too full: the editor keeps
     * working on the original in that case, it never fails the edit.
     */
    suspend fun build(source: File, info: MediaInfo, height: Int, onProgress: (Float) -> Unit = {}): File {
        require(source.isFile && source.canRead()) { "Cannot read this file." }
        Files.createDirectories(root.toPath())
        require(ProxySpace.enough(freeSpace(), source.length())) { "Not enough free disk space for a preview copy. Editing continues on the original file." }
        val target = file(source, height)
        val temporary = File.createTempFile("proxy-", ".mp4", root)
        val progress = File.createTempFile("proxy-progress-", ".txt", root)
        try {
            val (code, log) = runner.run(command(source, height, temporary, progress), progress, info.durationMs, onProgress)
            check(code == 0) { "Preview copy failed: " + log.takeLast(400) }
            check(temporary.length() > 0) { "Preview copy was empty." }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return target
        } finally {
            temporary.delete()
            progress.delete()
        }
    }

    /** Free space where the copies go: the nearest folder that already exists, so a fresh cache folder still counts. */
    private fun freeSpace(): Long {
        var folder: File? = root.absoluteFile
        while (folder != null && !folder.exists()) folder = folder.parentFile
        return folder?.usableSpace ?: 0L
    }

    /** Deletes copies not in [keep] that are older than a week; returns how many went. */
    fun prune(keep: Set<String>, now: Long = System.currentTimeMillis()): Int = root.listFiles()?.count { file ->
        file.isFile && file.name.endsWith(".mp4") && file.name !in keep && now - file.lastModified() > 7L * 24 * 3600 * 1000 && file.delete()
    } ?: 0

    /** Deletes every copy; returns how many went. */
    fun clear(): Int = root.listFiles()?.count { it.isFile && it.delete() } ?: 0

    fun totalBytes(): Long = root.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    companion object {
        fun defaultRoot(): File {
            val base = System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() } ?: File(System.getProperty("user.home"), ".cache").path
            return File(base, "ffmpeggui-linux/preview-copies")
        }
    }
}
