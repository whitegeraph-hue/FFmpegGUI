package com.cuscus.ffmpeggui.core.model

/**
 * What a download should do about the bytes it already has on the phone: carry
 * on from them, or start that file again because the server would not continue.
 *
 * A phone in a country where a 350 MB download is a real wait cannot afford to
 * throw away 120 MB because the connection dropped, so a part is kept and asked
 * for again with an HTTP Range. A server that answers with the whole file
 * instead (no Range support), or with a range that does not line up, means the
 * part cannot be trusted: that file starts again, cleanly, rather than being
 * joined to bytes that may not belong with it. Pure, tested.
 */
data class DownloadResume(
    /** The byte to ask from, and where writing carries on. */
    val from: Long,
    /** The size of the whole file, when the server says it. */
    val total: Long?,
    /** True when what was on the phone is being thrown away and the file starts again. */
    val restart: Boolean,
    /** True when the part is already the whole file, so there is nothing to fetch. */
    val complete: Boolean = false,
) {

    companion object {

        /**
         * What to do with [partBytes] already on the phone, given what the server
         * answered: [status] (200, 206 or 416), its `Content-Range` header when it
         * gave one, and the `Content-Length` it promised for what it is sending.
         */
        fun of(partBytes: Long, status: Int, contentRange: String?, contentLength: Long?): DownloadResume {
            val held = partBytes.coerceAtLeast(0L)
            return when {
                // Nothing to continue from: an ordinary download.
                held == 0L -> DownloadResume(from = 0L, total = contentLength?.takeIf { it > 0 }, restart = false)

                // The server continued from where the part ends: write on from there. Only if it
                // really did: a 206 whose range starts anywhere else is not this part continued,
                // and its bytes must never be joined to the ones on the phone.
                status == 206 -> {
                    val whole = wholeOf(contentRange)
                    if (startOf(contentRange) == held) {
                        DownloadResume(from = held, total = whole ?: contentLength?.let { held + it }, restart = false)
                    } else {
                        DownloadResume(from = 0L, total = whole, restart = true)
                    }
                }

                // The part is already the whole file: there is nothing to fetch.
                status == 416 -> {
                    val whole = wholeOf(contentRange)
                    if (whole != null && whole == held) {
                        DownloadResume(from = held, total = whole, restart = false, complete = true)
                    } else {
                        DownloadResume(from = 0L, total = whole, restart = true)
                    }
                }

                // The whole file, from the beginning: the part cannot be joined to it.
                else -> DownloadResume(from = 0L, total = contentLength?.takeIf { it > 0 }, restart = true)
            }
        }

        /** The first byte a `Content-Range` says it is sending, from `bytes 100-999/1000`, or null. */
        fun startOf(contentRange: String?): Long? =
            contentRange?.trim()?.substringAfter("bytes", "")?.trim()?.substringBefore('-')?.trim()?.toLongOrNull()

        /** The size of the whole file from `bytes 100-999/1000`, or null when it does not say. */
        fun wholeOf(contentRange: String?): Long? {
            val afterSlash = contentRange?.substringAfterLast('/', "")?.trim() ?: return null
            if (afterSlash.isEmpty() || afterSlash == "*") return null
            return afterSlash.toLongOrNull()?.takeIf { it > 0 }
        }
    }
}
