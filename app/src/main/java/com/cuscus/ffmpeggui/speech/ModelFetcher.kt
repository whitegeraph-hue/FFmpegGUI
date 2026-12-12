package com.cuscus.ffmpeggui.speech

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * One file of a model coming down from [url] into [target], the bytes counted
 * as they land, so a bar can be drawn from real numbers rather than a spinner.
 *
 * The rules are the ones the store's own download already follows (redirects
 * followed, this app's user agent, timeouts that do not hang), and the file is
 * only ever written as `<name>.part` until it is whole: a download that stops,
 * or fails, leaves nothing that could be taken for the model.
 */
object ModelFetcher {

    /** The phone has no room for it. */
    class OutOfSpace : IOException("No room on the phone for the download")

    /** Nothing answered, or the connection dropped part way. */
    class Network(why: String) : IOException(why)

    /** The server answered, but not with the file. */
    class Server(val code: Int) : IOException("The server answered $code")

    /**
     * Fetches [url] into [target], telling [onProgress] how many bytes have come
     * and how many are expected (null when the server does not say, as some do
     * not). Cancelling the calling coroutine stops it and leaves no file behind.
     */
    suspend fun fetch(
        url: String,
        target: File,
        onProgress: (done: Long, total: Long?) -> Unit,
    ): Unit = withContext(Dispatchers.IO) {
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, target.name + ".part")
        part.delete()
        try {
            val opened = open(url)
            try {
                val total = opened.total?.takeIf { it > 0 }
                var done = 0L
                onProgress(0, total)
                part.outputStream().use { out ->
                    val buffer = ByteArray(BUFFER)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = try {
                            opened.stream.read(buffer)
                        } catch (e: IOException) {
                            throw Network(e.message ?: "the connection dropped")
                        }
                        if (read < 0) break
                        try {
                            out.write(buffer, 0, read)
                        } catch (e: IOException) {
                            throw if (isNoSpace(e)) OutOfSpace() else e
                        }
                        done += read
                        onProgress(done, total)
                    }
                }
            } finally {
                opened.stream.close()
            }
            if (!part.renameTo(target)) throw IOException("The download could not be kept")
        } finally {
            if (part.exists()) part.delete()
        }
    }

    /** A connection that answered, with the length it promised when it said. */
    private class Opened(val stream: InputStream, val total: Long?)

    /** The bytes at [url], redirects followed (a release hands the file over from another host). */
    private fun open(url: String): Opened {
        var current = url
        repeat(MAX_REDIRECTS) {
            val connection = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "FFmpegGUI")
                setRequestProperty("Accept", "*/*")
            }
            val code = try {
                connection.responseCode
            } catch (e: IOException) {
                connection.disconnect()
                throw Network(e.message ?: "the server could not be reached")
            }
            when (code) {
                in 200..299 -> return Opened(connection.inputStream, connection.contentLengthLong)
                in 300..399 -> {
                    current = connection.getHeaderField("Location")
                        ?: throw Network("a redirect with nowhere to go")
                    connection.disconnect()
                }
                else -> {
                    connection.disconnect()
                    throw Server(code)
                }
            }
        }
        throw Network("too many redirects")
    }

    private fun isNoSpace(e: IOException): Boolean {
        val text = e.message ?: ""
        return text.contains("ENOSPC") || text.contains("No space left")
    }

    private const val BUFFER = 256 * 1024
    private const val MAX_REDIRECTS = 5
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 30_000
}
