package com.cuscus.ffmpeggui.preview

import android.content.Context
import com.cuscus.ffmpeggui.core.command.FfmpegCommand
import com.cuscus.ffmpeggui.core.engine.ExecutionResult
import com.cuscus.ffmpeggui.core.engine.FfmpegExecutor
import com.cuscus.ffmpeggui.core.engine.SourceStager
import com.cuscus.ffmpeggui.core.preview.PreviewCopyPolicy
import com.cuscus.ffmpeggui.media.CacheSourceStager
import com.cuscus.ffmpeggui.media.FfmpegKitExecutor
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The smaller copies the preview plays when this phone cannot keep time with the
 * original (see [PreviewCopyPolicy]): made by the FFmpeg already inside the app, out
 * of the source he picked, and kept in the app's own cache.
 *
 * Nothing here is ever seen: a copy is not in the gallery, not in a project, not in
 * an export, and it is deleted when the app starts, so it can never outlive the file
 * it was made from. The sound of a copy is the original's, copied rather than
 * re-encoded, so a copy can never make the preview sound different from the export.
 */
class PreviewCopies(
    context: Context,
    private val stager: SourceStager = CacheSourceStager(context.applicationContext),
    private val executor: FfmpegExecutor = FfmpegKitExecutor(),
) {

    private val root = File(context.applicationContext.cacheDir, "preview-copies")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val finished = ConcurrentHashMap<String, File>()
    private val building = ConcurrentHashMap.newKeySet<String>()

    init {
        // A copy is a shortcut for this session only: nothing from a previous run can be stale.
        root.deleteRecursively()
    }

    /** The copy of [sourceUri] at [height] that can be played now, or null. */
    fun ready(sourceUri: String, height: Int): File? = finished[keyOf(sourceUri, height)]?.takeIf { it.isFile && it.length() > 0L }

    /**
     * Starts making the copy of [sourceUri] at [height], once. A copy that cannot be
     * made costs nothing at all: the preview keeps playing the original.
     */
    fun request(sourceUri: String, height: Int) {
        val key = keyOf(sourceUri, height)
        if (finished.containsKey(key) || !building.add(key)) return
        scope.launch {
            try {
                make(sourceUri, height, key)?.let { finished[key] = it }
            } catch (failure: Throwable) {
                // The original keeps playing; nothing is said, because nothing is wrong.
            } finally {
                building.remove(key)
            }
        }
    }

    /** Stops making copies and forgets the ones made: the preview is closing. */
    fun release() {
        scope.cancel()
        finished.values.forEach { it.delete() }
        finished.clear()
        root.deleteRecursively()
    }

    /** Throws away the copy of [sourceUri] at [height], when the preview is done with it. */
    fun forget(sourceUri: String, height: Int) {
        finished.remove(keyOf(sourceUri, height))?.delete()
    }

    private suspend fun make(sourceUri: String, height: Int, key: String): File? {
        root.mkdirs()
        // FFmpeg reads plain files: the source is staged the same way the export stages it.
        stager.open().use { session ->
            val input = session.stage(sourceUri, "preview-source") ?: return null
            val target = File(root, "$key.mp4")
            val temporary = File(root, "$key.part.mp4")
            val progress = File(root, "$key.progress.txt")
            try {
                val command = PreviewCopyPolicy.command(input, temporary.path, height, progress.path)
                val result = executor.execute(FfmpegCommand(command)) { }
                if (result != ExecutionResult.Success) return null
                if (!temporary.isFile || temporary.length() <= 0L) return null
                if (target.exists()) target.delete()
                return if (temporary.renameTo(target)) target else null
            } finally {
                progress.delete()
                if (temporary.exists()) temporary.delete()
            }
        }
    }

    private fun keyOf(sourceUri: String, height: Int): String = PreviewCopyPolicy.key(sourceUri, height)
}
