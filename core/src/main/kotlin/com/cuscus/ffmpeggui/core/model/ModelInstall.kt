package com.cuscus.ffmpeggui.core.model

/**
 * How far getting a model onto the phone has got, in the stages it really
 * goes through: the files coming down, the archive being unpacked, every file
 * being checked, and then ready or failed.
 *
 * A bar is drawn from [fraction], which spreads the stages over the whole job
 * by [InstallWeights] rather than jumping from 0 to 1 at each one, and the
 * words under it are drawn from the stage and its own bytes. Pure, tested.
 */
sealed interface ModelInstall {

    /** This stage's own share done, 0..1; null while its size is not known. */
    val stageFraction: Float?

    /** What has come down or been read, in bytes, when the stage counts them. */
    val doneBytes: Long?

    /** How much this stage is, in bytes, when it is known. */
    val totalBytes: Long?

    /**
     * Where the whole job is, 0..1: the stages before this one at their full
     * weight, this one at its own share. Null when this stage's size is unknown.
     */
    fun fraction(weights: InstallWeights): Float?

    /** True while there is still work to do. */
    val running: Boolean get() = this is Downloading || this is Unpacking || this is Verifying

    /** The files coming down; [file] is the one arriving now. */
    data class Downloading(
        override val doneBytes: Long,
        override val totalBytes: Long?,
        val file: String? = null,
        /** Which download this is, from 1, and how many there are in all. */
        val fileIndex: Int = 1,
        val fileCount: Int = 1,
    ) : ModelInstall {
        override val stageFraction: Float?
            get() = totalBytes?.takeIf { it > 0 }?.let { (doneBytes.toFloat() / it).coerceIn(0f, 1f) }

        override fun fraction(weights: InstallWeights): Float? =
            stageFraction?.let { weights.download * it }
    }

    /** The archive taken apart on the phone; the bytes are the archive's own. */
    data class Unpacking(override val doneBytes: Long, override val totalBytes: Long) : ModelInstall {
        override val stageFraction: Float get() = if (totalBytes > 0) (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f

        override fun fraction(weights: InstallWeights): Float =
            weights.download + weights.unpack * stageFraction
    }

    /** Every file read and hashed against what the app pins. */
    data class Verifying(override val doneBytes: Long, override val totalBytes: Long) : ModelInstall {
        override val stageFraction: Float get() = if (totalBytes > 0) (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f

        override fun fraction(weights: InstallWeights): Float =
            weights.download + weights.unpack + weights.verify * stageFraction
    }

    /** Installed and checked: the feature can run. */
    data object Ready : ModelInstall {
        override val stageFraction: Float get() = 1f
        override val doneBytes: Long? get() = null
        override val totalBytes: Long? get() = null
        override fun fraction(weights: InstallWeights): Float = 1f
    }

    /** Nothing was installed, or what was there before stays as it was. */
    data class Failed(val reason: Reason, val detail: String? = null) : ModelInstall {
        override val stageFraction: Float? get() = null
        override val doneBytes: Long? get() = null
        override val totalBytes: Long? get() = null
        override fun fraction(weights: InstallWeights): Float? = null
    }

    /** Why it stopped. */
    enum class Reason {
        /** The connection dropped, or nothing answered. */
        NETWORK,

        /** The server answered, but not with the file. */
        SERVER,

        /** The phone has no room for it. */
        NO_SPACE,

        /** What arrived is not the file the app pins (damaged, or another model). */
        WRONG_FILE,

        /** He stopped it. */
        CANCELLED,

        UNKNOWN,
    }
}

/**
 * How much of the whole job each stage takes. A model of a few files spends
 * most of its time coming down and the rest being checked; an archive spends
 * more of it being unpacked, which is why the two are not the same shape.
 */
data class InstallWeights(val download: Float, val unpack: Float, val verify: Float) {

    init {
        require(download >= 0f && unpack >= 0f && verify >= 0f) { "A stage cannot take less than nothing" }
    }

    companion object {
        /** A model that arrives as its own files: down, then checked. */
        val FILES = InstallWeights(download = 0.85f, unpack = 0f, verify = 0.15f)

        /** A model that arrives as one archive: down, unpacked, then checked. */
        val ARCHIVE = InstallWeights(download = 0.62f, unpack = 0.30f, verify = 0.08f)
    }
}
