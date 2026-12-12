package com.cuscus.ffmpeggui.translate

import android.content.Context
import com.cuscus.ffmpeggui.core.model.ModelInstall
import com.cuscus.ffmpeggui.speech.ModelInstalls
import com.cuscus.ffmpeggui.speech.SpeechModelStore
import com.cuscus.ffmpeggui.ui.expressive.ModelInstallUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Keeps one translation import in flight and preserves the card if its row scrolls away. */
class TranslationInstallCards(context: Context, private val store: TranslationModelStore, private val scope: CoroutineScope) {
    private val app = context.applicationContext
    private val cards = mutableMapOf<String, ModelInstallUi>()
    private val active = MutableStateFlow<String?>(null)
    val activeRepo = active.asStateFlow()

    private val state = store.importing.map { stage ->
        when (stage) {
            TranslationModelStore.Importing.Idle -> SpeechModelStore.State.Missing
            is TranslationModelStore.Importing.Working -> SpeechModelStore.State.Importing(
                if (stage.checking) SpeechModelStore.Phase.CHECKING else SpeechModelStore.Phase.READING,
                stage.fraction, stage.file,
            )
            is TranslationModelStore.Importing.Failed -> SpeechModelStore.State.Failed(
                if (stage.problem == TranslationModelStore.Problem.NO_SPACE) SpeechModelStore.Problem.NO_SPACE
                else SpeechModelStore.Problem.UNREADABLE, installed = false,
            )
            is TranslationModelStore.Importing.Done -> SpeechModelStore.State.Ready(
                stage.model.bytes, emptyList(), null, stage.model.importedAt,
            )
        }
    }.stateIn(scope, SharingStarted.Eagerly, SpeechModelStore.State.Missing)

    fun forRepo(repo: String): ModelInstallUi = cards.getOrPut(repo) {
        val card = ModelInstalls.translation(app, repo, store, state)
        scope.launch {
            card.state.collect { install ->
                if (active.value == repo && (install is ModelInstall.Ready || install is ModelInstall.Failed)) active.value = null
            }
        }
        ModelInstallUi(
            title = card.title, sizeText = card.sizeText, state = card.state, weights = card.weights,
            onStart = {
                if (active.value == null && store.importing.value !is TranslationModelStore.Importing.Working) {
                    store.dismiss()
                    active.value = repo
                    card.onStart()
                }
            },
            onCancel = card.onCancel,
            partBytes = card.partBytes,
            note = card.note,
            onDeletePart = card.onDeletePart,
        )
    }
}
