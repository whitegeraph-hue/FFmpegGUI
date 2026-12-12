package com.cuscus.ffmpeggui.speech

import android.content.Context
import android.text.format.Formatter
import com.cuscus.ffmpeggui.R
import com.cuscus.ffmpeggui.core.model.InstallWeights
import com.cuscus.ffmpeggui.core.model.ModelInstall
import com.cuscus.ffmpeggui.dub.DubModel
import com.cuscus.ffmpeggui.dub.DubModelStore
import com.cuscus.ffmpeggui.erase.EraseModel
import com.cuscus.ffmpeggui.erase.EraseVariant
import com.cuscus.ffmpeggui.marking.MarkingGate
import com.cuscus.ffmpeggui.ui.expressive.ModelInstallUi
import java.io.File

/**
 * The models the editor's tools can get for themselves: from where they are
 * published, with the bytes counted, into the store that already knows how to
 * unpack and check them.
 *
 * One place, so a tool's panel is given a [ModelInstallUi] and nothing else: the
 * sizes, the shapes and the temporary folders are all here, next to the model
 * catalogues they come from.
 */
object ModelInstalls {

    /**
     * The magic eraser's model for [variant], into [store] (the one the editor
     * already keeps for that variant).
     */
    fun eraser(context: Context, variant: EraseVariant, store: SpeechModelStore): ModelInstallUi {
        val model = EraseModel.of(variant)
        val appContext = context.applicationContext
        val installer = ModelInstaller(appContext)
        return ModelInstallUi(
            title = appContext.getString(R.string.work_model_erase_title, model.name),
            sizeText = Formatter.formatShortFileSize(appContext, model.installedBytes),
            state = installer.state,
            onStart = {
                installer.start(
                    downloads = model.downloads.map { it.file to it.url },
                    shape = ModelInstaller.Shape.FILES,
                    temp = File(appContext.cacheDir, "model-download/" + model.folder.replace('/', '-')),
                    expectedBytes = model.installedBytes,
                    store = store.state,
                    install = { uris -> store.import(uris) },
                )
            },
            onCancel = { installer.stop() },
            weights = InstallWeights.FILES,
        )
    }

    /** The dubbing voice, one archive, into [store] (the editor's own). */
    fun dub(context: Context, store: DubModelStore): ModelInstallUi {
        val appContext = context.applicationContext
        val installer = ModelInstaller(appContext)
        return ModelInstallUi(
            title = appContext.getString(R.string.work_model_dub_title, DubModel.NAME),
            sizeText = Formatter.formatShortFileSize(appContext, DubModel.ARCHIVE_BYTES),
            state = installer.state,
            onStart = {
                // A voice comes after the AI marks (see MarkingGate): the store would refuse it
                // after the download, so it is asked before one starts.
                if (!MarkingGate.allowsImport()) {
                    installer.refuse(ModelInstall.Reason.UNKNOWN, "the AI marks are not installed")
                } else {
                    installer.start(
                        downloads = listOf(DubModel.ARCHIVE_NAME to DubModel.ARCHIVE_URL),
                        shape = ModelInstaller.Shape.ARCHIVE,
                        temp = File(appContext.cacheDir, "model-download/kokoro"),
                        expectedBytes = DubModel.ARCHIVE_BYTES,
                        store = store.state,
                        install = { uris -> uris.firstOrNull()?.let(store::import) },
                    )
                }
            },
            onCancel = { installer.stop() },
            weights = InstallWeights.ARCHIVE,
        )
    }
}
