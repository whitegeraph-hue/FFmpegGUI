package com.cuscus.ffmpeggui.desktop

import java.io.File

/**
 * What the editor says about automatic saves when it starts.
 *
 * A recovery list is a dialog only when the user asks for it (Recover, or the
 * review button in the notice). On launch the editor shows one quiet line, so
 * opening the app never begins with a modal over an empty editor. That modal
 * was the first thing the user saw on every start, because a normal session
 * leaves its automatic save behind on purpose: after a close without a manual
 * project it is the only copy of the work.
 */
internal object DesktopRecovery {

    /** The launch line for [entries], or null when there is nothing to recover. */
    fun launchNotice(entries: List<File>, names: List<String> = entries.map { it.name }): String? = when {
        entries.isEmpty() -> null
        entries.size == 1 -> "Unsaved work from an earlier session is saved on this machine."
        else -> "${entries.size} automatic saves are saved on this machine."
    }

    /** True when the editor should open the recovery list by itself. Never: the user opens it. */
    fun opensOnLaunch(): Boolean = false
}
