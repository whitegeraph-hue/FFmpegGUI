package com.cuscus.ffmpeggui.speech

import com.cuscus.ffmpeggui.core.model.DownloadResume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * One file of a model coming down from [url] into [target], the bytes counted
 * as they land, and carried on from what is already there when there is
 * something: a phone that loses the connection 120 MB into a 350 MB file
 * asks for the rest, not for all of it again.
 *
 * [target] is the file itself, kept where the caller put it (the app's own
 * files, not the cache, which the system may clear). A download that stops
 * leaves it in place, whole as far as it got; the next one asks the server to
 * continue. A server that will not (it answers with the whole file) has that
 * file start again from nothing, and says so, rather than joining bytes that
 * may not belong together.
 *
 * The rules are the ones the store's own download follows (redirects followed,
 * this app's user agent, timeouts that do not hang), plus the Range request.
 */
object ModelFetcher {

    /** The phone has no room for it. */
    class OutOfSpace : IOException("No room on the phone for the download")

    /** Nothing answered, or the connection dropped part way. */
    class Network(why: String) : IOException(why)

    /** The server answered, but not with the file. */
    class Server(val code: Int) : IOException("The server answered $code")

    /**
     * Fetches [url] into [target], telling [onProgress] how many bytes of the
     * whole file have come and how many are expected (null when the server does
     * not say), and [onResume] what was already there and whether it could carry
     * on from it.
     * Cancelling the calling coroutine stops it and leaves the part in place.
     */
    suspend fun fetch(
        url: String,
        target: File,
        onResume: (held: Long, restarted: Boolean) -> Unit = { _, _ -> },
        onProgress: (done: Long, total: Long?) -> Unit,
    ): Unit = withContext(Dispatchers.IO) {
        target.parentFile?.mkdirs()
        val held = target.takeIf { it.isFile }?.length() ?: 0L
        var opened = open(url, from = held)
        var plan = DownloadResume.of(held, opened.code, opened.contentRange, opened.length)
        // Kept before a fresh request replaces the plan: the card has to be told that this file
        // started again, not that it carried on.
        val restarted = plan.restart
        if (plan.restart) {
            // The server would not continue from what is here (the whole file, a range that starts
            // somewhere else, a 416 that does not add up). That file starts again with a plain
            // request from zero, and not one byte of the answer just received is written anywhere:
            // an error body is not the file.
            opened.stream.close()
            opened = open(url, from = 0L)
            plan = DownloadResume.of(0L, opened.code, opened.contentRange, opened.length)
            if (plan.restart) {
                opened.stream.close()
                throw Server(opened.code)
            }
        }
        try {
            onResume(held, restarted)
            if (plan.complete) {
                onProgress(held, plan.total)
                return@withContext
            }
            // A server that would not continue, or a part that does not line up: that file starts again.
            if (plan.restart || plan.from == 0L) target.delete()
            var done = plan.from
            onProgress(done, plan.total)
            FileOutputStream(target, plan.from > 0).use { out ->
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
                    onProgress(done, plan.total)
                }
            }
            // A file that came up short is kept as a part to carry on from, not taken for the model.
            val expected = plan.total
            if (expected != null && target.length() < expected) {
                throw Network("the download stopped at ${target.length()} of $expected bytes")
            }
        } finally {
            opened.stream.close()
        }
    }

    /** A connection that answered, and what it said about the bytes it is sending. */
    private class Opened(
        val stream: InputStream,
        val code: Int,
        val length: Long?,
        val contentRange: String?,
    )

    /**
     * The bytes at [url] from [from], redirects followed (a release hands the
     * file over from another host). The Range header is only sent when there is
     * something to continue from, so an ordinary download stays ordinary.
     */
    private fun open(url: String, from: Long): Opened {
        var current = url
        var asked = from
        repeat(MAX_REDIRECTS) {
            val connection = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "FFmpegGUI")
                setRequestProperty("Accept", "*/*")
                if (asked > 0) setRequestProperty("Range", "bytes=$asked-")
            }
            val code = try {
                connection.responseCode
            } catch (e: IOException) {
                connection.disconnect()
                throw Network(e.message ?: "the server could not be reached")
            }
            when (code) {
                in 200..299, HTTP_RANGE_NOT_SATISFIABLE -> {
                    val length = connection.contentLengthLong.takeIf { it >= 0 }
                    val range = connection.getHeaderField("Content-Range")
                    val stream = if (code == HTTP_RANGE_NOT_SATISFIABLE) {
                        // Nothing to read: the part is already as long as the file (or longer).
                        connection.errorStream ?: ByteArray(0).inputStream()
                    } else {
                        connection.inputStream
                    }
                    return Opened(stream, code, length, range)
                }
                in 300..399 -> {
                    current = connection.getHeaderField("Location")
                        ?: throw Network("a redirect with nowhere to go")
                    // The new host is asked for the same range.
                    asked = from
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

    /** 416: what a server answers when the part is already as long as the file. */
    private const val HTTP_RANGE_NOT_SATISFIABLE = 416

    private const val BUFFER = 256 * 1024
    private const val MAX_REDIRECTS = 5
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 30_000
}
