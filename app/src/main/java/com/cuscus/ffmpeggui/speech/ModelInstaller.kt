package com.cuscus.ffmpeggui.speech

import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import android.util.Log
import com.cuscus.ffmpeggui.R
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
 * A download is not thrown away when it stops. What has come stays in [temp] -
 * which the caller puts in the app's own files, not the cache the system
 * clears - and the next one carries on from it ([partBytes] says how much is
 * waiting). Only a model that is installed, or his own Delete on the card,
 * clears it. A part that turns out not to match what the app pins is thrown
 * away and that file is fetched again, once, from nothing.
 *
 * Stopping is careful by design: the store may be reading the files it was
 * handed when Stop arrives, so it is told to stop and given a moment to finish
 * before anything is touched. A model is either installed whole or not at all.
 */
class ModelInstaller internal constructor(
    context: Context,
    pendingFolder: File?,
    private val fetch: suspend (String, File, (Long, Boolean) -> Unit, (Long, Long?) -> Unit) -> Unit,
) {
    constructor(context: Context, pendingFolder: File? = null) : this(context, pendingFolder, ModelFetcher::fetch)

    private val appContext = context.applicationContext

    /** What a model arrives as. */
    enum class Shape {
        /** Its own files, one by one, checked as they are taken in. */
        FILES,

        /** One archive, unpacked on the phone and checked as it is read. */
        ARCHIVE,
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    /**
     * True from the moment a job starts until its cleanup has finished. Stop cancels the
     * job at once, so the job itself cannot say this: a second download must not begin on
     * top of a cleanup that is still stopping the store and counting what is left.
     */
    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)

    private val _state = MutableStateFlow<ModelInstall?>(null)

    /** Where it has got, or null when nothing has been started. */
    val state: StateFlow<ModelInstall?> = _state.asStateFlow()

    private val _partBytes = MutableStateFlow(pendingFolder?.let(::bytesIn) ?: 0L)

    private val _note = MutableStateFlow<String?>(null)

    /**
     * What the card says about a download that found bytes already down: that it is carrying
     * on from them, or that the server would not continue and that file starts again. Null
     * when there was nothing to carry on from.
     */
    val note: StateFlow<String?> = _note.asStateFlow()

    /** How many bytes are already down and waiting to be carried on with. */
    val partBytes: StateFlow<Long> = _partBytes.asStateFlow()

    /** Where the last job was downloading, so what it left can be cleared on request. */
    private var lastTemp: File? = pendingFolder

    /** True while a model is coming down, being installed, or being cleaned up after. */
    val running: Boolean get() = busy.get()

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
        if (busy.get() || downloads.isEmpty()) return
        if (!busy.compareAndSet(false, true)) return
        val folderKey = temp.absoluteFile.normalize().path
        if (!partsInUse.add(folderKey)) {
            busy.set(false)
            return
        }
        lastTemp = temp
        job = scope.launch {
            // Only an import that was really handed the files may be stopped: stopping a store
            // that never took them could cancel work that is not ours.
            var handedToStore = false
            _state.value = ModelInstall.Downloading(
                doneBytes = 0L,
                totalBytes = expectedBytes,
                file = downloads.first().first,
                fileIndex = 1,
                fileCount = downloads.size,
            )
            try {
                temp.mkdirs()
                var attempt = 0
                while (true) {
                    // What was already on the phone when this run began: if the store then says a
                    // file is wrong, that file may be a bad part, and it is worth one clean fetch.
                    val hadPart = bytesIn(temp) > 0
                    val files = ArrayList<Uri>(downloads.size)
                    var finished = 0L
                    downloads.forEachIndexed { index, (name, url) ->
                        currentCoroutineContext().ensureActive()
                        val target = File(temp, name)
                        fetch(url, target, { from, restarted ->
                            _note.value = when {
                                from <= 0L -> null
                                restarted -> appContext.getString(R.string.model_install_restarting)
                                else -> appContext.getString(R.string.model_install_resuming, Formatter.formatShortFileSize(appContext, from))
                            }
                        }) { done, total ->
                            // Counted across the whole job: the second file does not start again at nothing.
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
                        _partBytes.value = bytesIn(temp)
                    }
                    // The store takes it from here: it unpacks, copies and checks, the way it always has.
                    handedToStore = true
                    install(files)
                    val ended = follow(store, shape, expectedBytes)
                    _state.value = ended
                    if (ended is ModelInstall.Failed && ended.reason == ModelInstall.Reason.WRONG_FILE && hadPart && attempt == 0) {
                        // Carried on from a part that did not match: that file is fetched again, from nothing.
                        attempt++
                        temp.deleteRecursively()
                        _partBytes.value = 0L
                        continue
                    }
                    if (ended is ModelInstall.Ready) {
                        temp.deleteRecursively()
                        _partBytes.value = 0L
                        _note.value = null
                    }
                    break
                }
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
                // store is told to stop, and given a moment to finish, before anything is
                // touched; this runs even when the job is cancelled. What came down stays.
                withContext(NonCancellable) {
                    if (handedToStore) {
                        stopStore()
                        withTimeoutOrNull(STOP_MS) {
                            store.first { it !is SpeechModelStore.State.Importing }
                        }
                    }
                    _partBytes.value = bytesIn(temp)
                }
            }
        }.also { runningJob ->
            // Also releases the gate if Stop cancels before the coroutine starts.
            runningJob.invokeOnCompletion {
                partsInUse.remove(folderKey)
                busy.set(false)
            }
        }
    }

    /**
     * Deletes what was downloaded and not installed, for this model. His choice,
     * from the card: nothing else clears a part, so a download survives a lost
     * connection, a restart and a month of not being finished.
     */
    fun discardParts() {
        if (busy.get()) return
        val temp = lastTemp ?: return
        val folderKey = temp.absoluteFile.normalize().path
        if (!partsInUse.add(folderKey)) return
        try {
            temp.deleteRecursively()
            _partBytes.value = bytesIn(temp)
            _note.value = null
            _state.value = null
        } finally {
            partsInUse.remove(folderKey)
        }
    }

    /**
     * Says it will not start, with [reason]: the card shows it rather than a bar
     * that never moves.
     */
    fun refuse(reason: ModelInstall.Reason, detail: String? = null) {
        _state.value = ModelInstall.Failed(reason, detail)
    }

    /**
     * Stops it, downloading and installing alike; the phone keeps the model it had, and the
     * part it already has. The job is not let go of here: it stays until its cleanup has
     * finished (see [busy]), so nothing starts on top of it.
     */
    fun stop() {
        job?.cancel()
    }

    /** Follows the store's own import from the files arriving to the model being ready. */
    private suspend fun follow(
        store: StateFlow<SpeechModelStore.State>,
        shape: Shape,
        expectedBytes: Long?,
    ): ModelInstall = coroutineScope {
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
            return@coroutineScope ModelInstall.Failed(ModelInstall.Reason.UNKNOWN, "the model was not taken")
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
        when (ended) {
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

    /** The bytes of everything in [folder]: what a later run can carry on from. */
    private fun bytesIn(folder: File): Long =
        folder.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    companion object {
        private const val TAG = "ModelInstaller"
        private val partsInUse = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

        /** How long a store is given to start before the card says it did not. */
        private const val START_MS = 4_000L

        /** How long a store is given to stop before anything else is done. */
        private const val STOP_MS = 5_000L
    }
}
