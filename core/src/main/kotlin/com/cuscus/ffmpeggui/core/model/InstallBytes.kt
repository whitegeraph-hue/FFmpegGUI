package com.cuscus.ffmpeggui.core.model

/**
 * Where a download of several files has got, counted across the whole job
 * rather than one file at a time: a model of three files does not start again
 * at nothing when the second one begins.
 *
 * Pure, tested.
 */
data class InstallBytes(val done: Long, val total: Long?) {

    /** What is still to come, when the whole job's size is known. */
    val left: Long? get() = total?.let { (it - done).coerceAtLeast(0L) }

    companion object {

        /**
         * [done] bytes of the file arriving now, [finished] the bytes of the files
         * already down. The job's total is [expectedTotal] when the app knows it (it
         * pins the model's sizes), and otherwise what has come so far plus this
         * file's own total, when the server says it.
         *
         * A server that under-reports never leaves the bar past its end: the total
         * is never less than what has already come.
         */
        fun of(finished: Long, done: Long, thisFileTotal: Long?, expectedTotal: Long?): InstallBytes {
            val at = (finished + done).coerceAtLeast(0L)
            val whole = expectedTotal?.takeIf { it > 0 }
                ?: thisFileTotal?.takeIf { it > 0 }?.let { finished + it }
            return InstallBytes(at, whole?.let { maxOf(it, at) })
        }
    }
}
