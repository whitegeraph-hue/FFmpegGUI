package com.cuscus.ffmpeggui.speech

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.cuscus.ffmpeggui.core.archive.DownloadedName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * A model ([model]) on this phone: imported from the files the user
 * downloaded, checked, kept in the app's private files, removed on request.
 *
 * An import reads each file once, as a stream, hashing it as it is written,
 * and the whole lands in a temporary folder that only takes the model's place
 * once every file matches its pinned SHA-256. A failed or stopped import
 * leaves what was there before untouched.
 */
class SpeechModelStore(context: Context, val model: SpeechModel) {

    /** Where an import is. */
    enum class Phase { READING, DOWNLOADING, CHECKING }

    /** One file of the model and whether it matched. */
    data class FileCheck(val name: String, val expected: String, val actual: String?) {
        /** As pinned; a file published without a hash ([expected] empty) only has to be there. */
        val matches: Boolean get() = if (expected.isEmpty()) actual != null else actual == expected
    }

    sealed interface State {
        data object Missing : State

        /** [fraction] of the file read (null while its size is unknown); [file] is the one being written. */
        data class Importing(val phase: Phase, val fraction: Float?, val file: String?) : State

        /**
         * Installed and checked; [checks] are the files with their hashes,
         * [archiveMatches] when the model came as an archive (the dub's does).
         */
        data class Ready(val bytes: Long, val checks: List<FileCheck>, val archiveMatches: Boolean?, val verifiedAt: Long) : State

        /** The last import or check failed for [problem]; [checks] tells which files, when known. */
        data class Failed(val problem: Problem, val checks: List<FileCheck> = emptyList(), val installed: Boolean) : State
    }

    enum class Problem {
        /** The files chosen are not the model's. */
        NOT_THE_MODEL,

        /** Some file is missing from what was chosen. */
        INCOMPLETE,

        /** A file does not hash to what it should: damaged or another model. */
        HASH_MISMATCH,

        /** It could not be read (a broken download, a provider that failed). */
        UNREADABLE,

        /** The download did not finish, or the server would not give the file. */
        DOWNLOAD_FAILED,

        /** There is no room for it. */
        NO_SPACE,
    }

    private val appContext = context.applicationContext
    val folder: File = File(appContext.filesDir, model.folder)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<State> = _state.asStateFlow()

    /** True when every file of the model is in place (checked when it was imported). */
    val isInstalled: Boolean get() = _state.value is State.Ready || ((_state.value as? State.Failed)?.installed == true && filesPresent())

    /** The file of the model with [role], or null when it is not installed. */
    fun file(role: SpeechModel.Role): File? =
        model.files.firstOrNull { it.role == role }?.let { File(folder, it.name) }?.takeIf { it.isFile }

    /** Imports what the user picked: the model's files. */
    @Synchronized
    fun import(uris: List<Uri>) {
        if (job?.isActive == true || uris.isEmpty()) return
        // A model that changes pictures (the eraser's) comes after the AI marks (MarkingGate);
        // the others (speech, cut-out corrections, stems, the marks themselves) need none.
        if (model.generative && !com.cuscus.ffmpeggui.marking.MarkingGate.allowsImport()) return
        job = scope.launch {
            val wasInstalled = filesPresent()
            _state.value = State.Importing(Phase.READING, 0f, null)
            val result = try {
                importNow(uris)
            } catch (e: CancellationException) {
                _state.value = initialState()
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Import failed", e)
                State.Failed(if (isNoSpace(e)) Problem.NO_SPACE else Problem.UNREADABLE, installed = wasInstalled)
            }
            _state.value = if (result is State.Failed) result.copy(installed = wasInstalled && filesPresent()) else result
        }
    }

    /** Stops an import; the model as it was stays. */
    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
    }

    /** Hashes the installed files again (they are large: it takes a little while). */
    @Synchronized
    fun verify() {
        if (job?.isActive == true || !filesPresent()) return
        job = scope.launch {
            _state.value = State.Importing(Phase.CHECKING, 0f, null)
            val total = model.files.sumOf { File(folder, it.name).length() }.coerceAtLeast(1L)
            var done = 0L
            val checks = model.files.map { expected ->
                val file = File(folder, expected.name)
                if (!file.isFile) return@map FileCheck(expected.name, expected.sha256, null)
                val hash = try {
                    sha256(FileInputStream(file)) { read ->
                        done += read
                        _state.value = State.Importing(Phase.CHECKING, done.toFloat() / total, expected.name)
                    }
                } catch (e: IOException) {
                    null
                }
                FileCheck(expected.name, expected.sha256, hash)
            }
            _state.value = if (checks.all { it.matches }) {
                State.Ready(installedBytes(), checks, archiveMatches = null, verifiedAt = System.currentTimeMillis())
            } else {
                State.Failed(Problem.HASH_MISMATCH, checks, installed = true)
            }
        }
    }

    /** Removes the model from the phone. */
    @Synchronized
    fun delete() {
        stop()
        folder.deleteRecursively()
        File(folder.parentFile, model.tempFolder).deleteRecursively()
        appContext.getSharedPreferences(model.prefs, Context.MODE_PRIVATE).edit().clear().apply()
        _state.value = State.Missing
    }

    // ---------------------------------------------------------------------

    private fun initialState(): State {
        if (!filesPresent()) return State.Missing
        val prefs = appContext.getSharedPreferences(model.prefs, Context.MODE_PRIVATE)
        val checks = model.files.mapNotNull { expected ->
            val file = File(folder, expected.name)
            if (!file.isFile) null else FileCheck(expected.name, expected.sha256, prefs.getString(expected.name, null))
        }
        // The hashes found at import time, as long as the files have not changed size since.
        val sizesHold = model.files.all { expected ->
            val file = File(folder, expected.name)
            !file.isFile || expected.bytes == null || file.length() == expected.bytes
        }
        return if (sizesHold && checks.all { it.matches }) {
            State.Ready(installedBytes(), checks, archiveMatches = null, verifiedAt = prefs.getLong(KEY_VERIFIED, 0L))
        } else {
            State.Failed(Problem.HASH_MISMATCH, checks, installed = true)
        }
    }

    private fun filesPresent(): Boolean = model.files.all { File(folder, it.name).isFile }

    private fun installedBytes(): Long = model.files.sumOf { File(folder, it.name).takeIf { f -> f.isFile }?.length() ?: 0L }

    private suspend fun importNow(uris: List<Uri>): State {
        val temp = File(folder.parentFile, model.tempFolder).apply { deleteRecursively(); mkdirs() }
        try {
            val found = linkedMapOf<String, String>()
            for ((index, uri) in uris.withIndex()) {
                currentCoroutineContext().ensureActive()
                val shown = displayName(uri) ?: "#${index + 1}"
                // Browsers number a file downloaded twice ("tokens (1).txt"): the name is
                // only a guess, the content says which file it is.
                val guess = model.fileNamed(DownloadedName.of(shown))
                if (guess == null && DownloadedName.of(shown).substringAfterLast('.') !in modelExtensions) continue
                val part = File(temp, "picked-$index.part")
                val size = uriSize(uri)
                val hash = copyHashing(open(uri), part, size, shown) { done ->
                    if (size != null && size > 0) {
                        _state.value = State.Importing(Phase.READING, (done.toFloat() / size).coerceIn(0f, 1f), shown)
                    }
                }
                val expected = model.files.firstOrNull { it.sha256 == hash } ?: guess
                // Not the model's, or a damaged copy of a file already found whole.
                if (expected == null || (found[expected.name] == expected.sha256 && hash != expected.sha256)) {
                    part.delete()
                    continue
                }
                val target = File(temp, expected.name)
                target.delete()
                if (!part.renameTo(target)) throw IOException("Could not name ${expected.name}")
                found[expected.name] = hash
            }
            // What the app carries itself, when it was not picked (or when nothing was).
            for (expected in model.files) {
                val asset = expected.asset ?: continue
                if (found.containsKey(expected.name)) continue
                found[expected.name] = copyHashing(appContext.assets.open(asset), File(temp, expected.name), expected.bytes, expected.name)
            }
            if (found.isEmpty()) return State.Failed(Problem.NOT_THE_MODEL, installed = false)
            return install(temp, found)
        } finally {
            temp.deleteRecursively()
        }
    }

    /**
     * [found] (each file's name and the hash of what was written) checked against
     * what the model pins and moved into place, or the state saying what did not
     * match. The old model is left alone unless every file matches.
     */
    private fun install(temp: File, found: Map<String, String>): State {
        val checks = model.files.map { expected -> FileCheck(expected.name, expected.sha256, found[expected.name]) }
        if (checks.any { it.actual == null }) return State.Failed(Problem.INCOMPLETE, checks, installed = false)
        if (checks.any { !it.matches }) return State.Failed(Problem.HASH_MISMATCH, checks, installed = false)
        // Every file matches: the new model takes the place of the old one.
        _state.value = State.Importing(Phase.CHECKING, 1f, null)
        folder.deleteRecursively()
        folder.parentFile?.mkdirs()
        if (!temp.renameTo(folder)) throw IOException("Could not move the model into place")
        val now = System.currentTimeMillis()
        appContext.getSharedPreferences(model.prefs, Context.MODE_PRIVATE).edit().apply {
            clear()
            checks.forEach { putString(it.name, it.actual) }
            putLong(KEY_VERIFIED, now)
        }.apply()
        return State.Ready(installedBytes(), checks, archiveMatches = null, verifiedAt = now)
    }

    /**
     * Fetches the model from where it is published ([SpeechModel.downloads]) and
     * installs it: what arrives is hashed as it is written and only becomes the
     * model if it matches what the app pins, so a cut-off or substituted file
     * leaves the old state exactly as it was.
     */
    fun download() {
        if (job?.isActive == true || model.downloads.isEmpty()) return
        job = scope.launch {
            val wasInstalled = filesPresent()
            _state.value = State.Importing(Phase.DOWNLOADING, 0f, null)
            val result = try {
                downloadNow()
            } catch (e: CancellationException) {
                _state.value = initialState()
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Download failed", e)
                State.Failed(if (isNoSpace(e)) Problem.NO_SPACE else Problem.DOWNLOAD_FAILED, installed = wasInstalled)
            }
            _state.value = if (result is State.Failed) result.copy(installed = wasInstalled && filesPresent()) else result
        }
    }

    private suspend fun downloadNow(): State {
        val temp = File(folder.parentFile, model.tempFolder).apply { deleteRecursively(); mkdirs() }
        try {
            val found = linkedMapOf<String, String>()
            for (download in model.downloads) {
                currentCoroutineContext().ensureActive()
                val expected = model.files.firstOrNull { it.name == download.file } ?: continue
                val part = File(temp, "${expected.name}.part")
                part.delete()
                val total = expected.bytes
                val hash = copyHashing(openStream(download.url), part, total, expected.name) { done ->
                    _state.value = State.Importing(
                        Phase.DOWNLOADING,
                        total?.takeIf { it > 0 }?.let { done.toFloat() / it },
                        expected.name,
                    )
                }
                // A damaged or substituted file never becomes the model.
                if (expected.sha256.isNotEmpty() && hash != expected.sha256) {
                    part.delete()
                    return State.Failed(Problem.HASH_MISMATCH, installed = false)
                }
                part.renameTo(File(temp, expected.name))
                found[expected.name] = hash
            }
            if (found.isEmpty()) return State.Failed(Problem.DOWNLOAD_FAILED, installed = false)
            return install(temp, found)
        } finally {
            temp.deleteRecursively()
        }
    }

    /** The bytes at [url], redirects followed (Hugging Face hands the file over from another host). */
    private fun openStream(url: String): InputStream {
        var current = url
        repeat(MAX_REDIRECTS) {
            val connection = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "FFmpegGUI")
                setRequestProperty("Accept", "*/*")
            }
            when (connection.responseCode) {
                in 200..299 -> return connection.inputStream
                in 300..399 -> {
                    current = connection.getHeaderField("Location") ?: throw IOException("Redirect without a place to go")
                    connection.disconnect()
                }
                else -> {
                    val code = connection.responseCode
                    connection.disconnect()
                    throw IOException("The server answered $code")
                }
            }
        }
        throw IOException("Too many redirects")
    }

    /** Copies [input] to [target], hashing it; returns the SHA-256. */
    private suspend fun copyHashing(
        input: InputStream,
        target: File,
        size: Long?,
        name: String,
        close: Boolean = true,
        onProgress: (Long) -> Unit = {},
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER)
        var done = 0L
        try {
            target.outputStream().use { out ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                    done += n
                    if (done % (BUFFER * 32L) < BUFFER) {
                        currentCoroutineContext().ensureActive()
                        onProgress(done)
                    }
                }
            }
        } finally {
            if (close) input.close()
        }
        return hex(digest.digest())
    }

    private suspend fun sha256(input: InputStream, onRead: (Int) -> Unit): String = input.use { stream ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER)
        var count = 0
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
            onRead(n)
            if (++count % 64 == 0) currentCoroutineContext().ensureActive()
        }
        hex(digest.digest())
    }

    private fun open(uri: Uri): InputStream =
        appContext.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open $uri")

    /** The extensions of the model's files ("onnx", "txt", "wav"). */
    private val modelExtensions: Set<String> by lazy { model.files.map { it.name.substringAfterLast('.') }.toSet() }

    private fun displayName(uri: Uri): String? = try {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/')
    } catch (e: Exception) {
        uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun uriSize(uri: Uri): Long? = try {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0).takeIf { it > 0 } else null
        }
    } catch (e: Exception) {
        null
    }

    private fun isNoSpace(e: Throwable): Boolean =
        generateSequence(e) { it.cause }.any { (it.message ?: "").contains("ENOSPC") || (it.message ?: "").contains("No space left") }

    companion object {
        private const val TAG = "SpeechModelStore"
        private const val KEY_VERIFIED = "verified_at"
        private const val BUFFER = 256 * 1024

        /** A download: how many redirects are followed, and how long it waits on the server. */
        private const val MAX_REDIRECTS = 5
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 30_000

        fun hex(bytes: ByteArray): String = bytes.joinToString("") { String.format(java.util.Locale.ROOT, "%02x", it) }
    }
}
