package com.cuscus.ffmpeggui.speech

import android.content.Context
import android.net.Uri
import android.util.Log
import com.cuscus.ffmpeggui.core.model.InstallBytes
import com.cuscus.ffmpeggui.core.model.ModelInstall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Getting a model onto the phone from inside the app: its files are fetched
 * with their bytes counted ([ModelFetcher]), and then handed to the store's own
 * import, which unpacks and checks them exactly as an import from the browser's
 * files does. Nothing about installing changes; only where the bytes come from.
 *
 * Where it has got is published as a [ModelInstall], stage by stage, so every
 * feature's panel draws the same bar from the same numbers.
 *
 * Stopping is careful by design: the store may be reading the files it was
 * handed when Stop arrives, so it is told to stop and given a moment to finish
 * before the temporary files are taken away. A model is either installed whole
 * or not at all, and the phone is left as it was.
 */
class ModelInstaller(context: Context) {

    /** What a model arrives as. */
    enum class Shape {
        /** Its own files, one by one, checked as they are taken in. */
        FILES,

        /** One archive, unpacked on the phone and checked as it is read. */
        ARCHIVE,
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    private val _state = MutableStateFlow<ModelInstall?>(null)

    /** Where it has got, or null when nothing has been started. */
    val state: StateFlow<ModelInstall?> = _state.asStateFlow()

    /** True while a model is coming down or being installed. */
    val running: Boolean get() = job?.isActive == true

    /**
     * Downloads [downloads] (a name and a URL each, in order) into [temp], then
     * gives the files to [install] - the store's own import - and follows [store]
     * until the model is ready or has failed. [expectedBytes] is what the whole
     * download should come to, for the bar's words when a server will not say.
     *
     * [stopStore] is the store's own stop: the panel's Stop must reach the import
     * that is reading the files, not only this watcher.
     */
    fun start(
        downloads: List<Pair<String, String>>,
        shape: Shape,
        temp: File,
        expectedBytes: Long?,
        store: StateFlow<SpeechModelStore.State>,
        stopStore: () -> Unit = {},
        install: (List<Uri>) -> Unit,
    ) {
        if (job?.isActive == true || downloads.isEmpty()) return
        job = scope.launch {
            _state.value = ModelInstall.Downloading(
                doneBytes = 0L,
                totalBytes = expectedBytes,
                file = downloads.first().first,
                fileIndex = 1,
                fileCount = downloads.size,
            )
            try {
                temp.deleteRecursively()
                temp.mkdirs()
                val files = ArrayList<Uri>(downloads.size)
                // The bytes of the files already down, so the bar counts the job and not the file.
                var finished = 0L
                downloads.forEachIndexed { index, (name, url) ->
                    currentCoroutineContext().ensureActive()
                    val target = File(temp, name)
                    ModelFetcher.fetch(url, target) { done, total ->
                        val at = InstallBytes.of(finished, done, total, expectedBytes)
                        _state.value = ModelInstall.Downloading(
                            doneBytes = at.done,
                            totalBytes = at.total,
                            file = name,
                            fileIndex = index + 1,
                            fileCount = downloads.size,
                        )
                    }
                    finished += target.length()
                    files += Uri.fromFile(target)
                }
                // The store takes it from here: it unpacks, copies and checks, the way it always has.
                install(files)
                follow(store, shape, expectedBytes)
            } catch (e: CancellationException) {
                _state.value = ModelInstall.Failed(ModelInstall.Reason.CANCELLED)
                throw e
            } catch (e: ModelFetcher.OutOfSpace) {
                _state.value = ModelInstall.Failed(ModelInstall.Reason.NO_SPACE, e.message)
            } catch (e: ModelFetcher.Network) {
                _state.value = ModelInstall.Failed(ModelInstall.Reason.NETWORK, e.message)
            } catch (e: ModelFetcher.Server) {
                _state.value = ModelInstall.Failed(ModelInstall.Reason.SERVER, e.message)
            } catch (e: Exception) {
                Log.w(TAG, "The model could not be downloaded", e)
                _state.value = ModelInstall.Failed(ModelInstall.Reason.UNKNOWN, e.message)
            } finally {
                // Stop may have arrived while the store was reading what it was handed. The
                // store is told to stop, and given a moment to finish, before its files go:
                // this runs even when the job is cancelled, so nothing is pulled from under it.
                withContext(NonCancellable) {
                    stopStore()
                    withTimeoutOrNull(STOP_MS) {
                        store.first { it !is SpeechModelStore.State.Importing }
                    }
                    temp.deleteRecursively()
                }
            }
        }
    }

    /**
     * Says it will not start, with [reason]: the card shows it rather than a bar
     * that never moves.
     */
    fun refuse(reason: ModelInstall.Reason, detail: String? = null) {
        _state.value = ModelInstall.Failed(reason, detail)
    }

    /** Stops it, downloading and installing alike; the phone keeps the model it had. */
    fun stop() {
        job?.cancel()
        job = null
    }

    /** Follows the store's own import from the files arriving to the model being ready. */
    private suspend fun follow(
        store: StateFlow<SpeechModelStore.State>,
        shape: Shape,
        expectedBytes: Long?,
    ) = coroutineScope {
        // A store that will not take the model answers nothing: that is a failure to say,
        // not a bar that never moves.
        val started = withTimeoutOrNull(START_MS) {
            store.first {
                it is SpeechModelStore.State.Importing ||
                    it is SpeechModelStore.State.Ready ||
                    it is SpeechModelStore.State.Failed
            }
        }
        if (started == null) {
            _state.value = ModelInstall.Failed(ModelInstall.Reason.UNKNOWN, "the model was not taken")
            return@coroutineScope
        }
        val watching = launch {
            store.collect { state ->
                val importing = state as? SpeechModelStore.State.Importing ?: return@collect
                val total = expectedBytes ?: 0L
                val done = ((importing.fraction ?: 0f) * total).toLong()
                _state.value = if (shape == Shape.ARCHIVE) {
                    ModelInstall.Unpacking(done, total)
                } else {
                    ModelInstall.Verifying(done, total)
                }
            }
        }
        val ended = store.first { it is SpeechModelStore.State.Ready || it is SpeechModelStore.State.Failed }
        watching.cancel()
        _state.value = when (ended) {
            is SpeechModelStore.State.Ready -> ModelInstall.Ready
            is SpeechModelStore.State.Failed -> ModelInstall.Failed(reasonOf(ended.problem), ended.problem.name)
            else -> ModelInstall.Failed(ModelInstall.Reason.UNKNOWN)
        }
    }

    private fun reasonOf(problem: SpeechModelStore.Problem): ModelInstall.Reason = when (problem) {
        SpeechModelStore.Problem.NOT_THE_MODEL,
        SpeechModelStore.Problem.INCOMPLETE,
        SpeechModelStore.Problem.HASH_MISMATCH,
        -> ModelInstall.Reason.WRONG_FILE

        SpeechModelStore.Problem.NO_SPACE -> ModelInstall.Reason.NO_SPACE
        SpeechModelStore.Problem.DOWNLOAD_FAILED -> ModelInstall.Reason.NETWORK
        SpeechModelStore.Problem.UNREADABLE -> ModelInstall.Reason.UNKNOWN
    }

    companion object {
        private const val TAG = "ModelInstaller"

        /** How long a store is given to start before the card says it did not. */
        private const val START_MS = 4_000L

        /** How long a store is given to stop before its temporary files are taken away. */
        private const val STOP_MS = 5_000L
    }
}
