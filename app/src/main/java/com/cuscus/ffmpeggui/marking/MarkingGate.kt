package com.cuscus.ffmpeggui.marking

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The rule that the AI marks come before the models that make voices and
 * pictures: none of the dub's models (Kokoro, the Piper voices) nor the magic
 * eraser's (MI-GAN, LaMa) is imported before the marks are installed and
 * checked (EU AI Act, Article 50(2): what those models make must carry a
 * mark, so without the marks there is nothing to put it in with). Their
 * stores ask [allowsImport] before they read anything (SpeechModel.generative,
 * DubModelStore, PiperVoiceStore); when the answer is no, [refusals] counts
 * up and the app explains why (MarkersFirstDialog).
 *
 * The other models (speech, translation, cut-out and its corrections, stems)
 * make nothing that passes for real and is marked: they do not ask, and are
 * imported with or without the marks.
 */
object MarkingGate {

    /**
     * Whether the app writes the invisible AI marks at all. It does not: he asked for them
     * cancelled across the app (Dec 11-12, 2026), and this is the one place that decides.
     * The writing (the eraser's pictures, the dub's voices), the gates that refuse to work
     * without the marking models, the refusals to import a dub or eraser model, and the
     * sweep that deletes such a model when the marks are missing, all read this. Nothing
     * below is reachable while it is false, and nothing was deleted: the marks can be
     * turned back on in one place if that is ever wanted.
     */
    const val WRITES = false

    /** Whether the marks are installed and checked; set by SmartFeatures. */
    @Volatile
    var ready: () -> Boolean = { false }

    private val _refusals = MutableStateFlow(0)

    /** How many imports were refused so far: each one shows why. */
    val refusals: StateFlow<Int> = _refusals.asStateFlow()

    /** True when a dub or eraser model may be imported now; otherwise the refusal is told. */
    fun allowsImport(): Boolean {
        if (!WRITES || ready()) return true
        _refusals.update { it + 1 }
        return false
    }
}
