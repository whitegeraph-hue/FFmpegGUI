package com.cuscus.ffmpeggui

import androidx.test.platform.app.InstrumentationRegistry

/**
 * Screenshots through the shell's screencap into /sdcard/ci-shots. connected
 * tests uninstall the app afterwards (wiping its own files dir), so the
 * evidence must live outside the app's storage for the CI pull to find it.
 */
object ShellShot {
    fun take(name: String) {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        run(ui, "mkdir -p /sdcard/ci-shots")
        run(ui, "screencap -p /sdcard/ci-shots/$name.png")
    }

    private fun run(ui: android.app.UiAutomation, command: String) {
        ui.executeShellCommand(command).use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes() }
        }
    }
}

/**
 * Drives the real app through the accessibility tree, with no Compose idle
 * sync: the editor never reports idle (video surface, animations), so the
 * Compose test rule's waits time out there.
 */
object Ui {
    private val ui get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    private fun flags() {
        ui.serviceInfo = ui.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
    }

    private fun walk(node: android.view.accessibility.AccessibilityNodeInfo?, out: MutableList<android.view.accessibility.AccessibilityNodeInfo>) {
        node ?: return
        out += node
        for (i in 0 until node.childCount) walk(node.getChild(i), out)
    }

    private fun all(): List<android.view.accessibility.AccessibilityNodeInfo> {
        flags()
        val out = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
        // Every window, not only the active one: the app window may not be reported as active.
        ui.windows.forEach { walk(it.root, out) }
        walk(ui.rootInActiveWindow, out)
        return out
    }

    private fun label(n: android.view.accessibility.AccessibilityNodeInfo): String =
        listOfNotNull(n.text?.toString(), n.contentDescription?.toString()).joinToString(" | ")

    /**
     * Every label on screen right now. For the report a test leaves behind, never for a
     * number: the two tests that ask for it read what the picture is carrying, once the
     * clock has stopped.
     */
    fun texts(): List<String> = all().map { label(it) }.filter { it.isNotBlank() }.distinct()

    /** What the accessibility tree holds, for the CI log when a lookup fails. */
    fun dump() {
        val nodes = all()
        android.util.Log.i("CI-A11Y", "nodes=${nodes.size}")
        nodes.forEach { android.util.Log.i("CI-A11Y", "${it.className} click=${it.isClickable} '${label(it)}'") }
    }

    /**
     * The node showing [text]: an exact label wins over one that merely contains it. Without
     * that, "Put a box over the logo" matched the panel's own hint ("Put a box over the logo,
     * then choose how it goes") before the button, and the click went to the card around it.
     */
    private fun find(text: String): android.view.accessibility.AccessibilityNodeInfo? {
        val nodes = all()
        return nodes.firstOrNull { label(it).equals(text, ignoreCase = true) }
            ?: nodes.firstOrNull { label(it).contains(text, ignoreCase = true) }
    }

    /**
     * Whether the node showing [text] says it is selected; null when there is no such node.
     *
     * Any of them saying so counts: the same node is reported from more than one window, and a
     * stale copy can keep its old flag, which reads as "not selected" while the live one is.
     */
    fun selected(text: String): Boolean? {
        val nodes = all().filter { label(it).contains(text, ignoreCase = true) }
        if (nodes.isEmpty()) return null
        return nodes.any { it.isSelected }
    }

    /**
     * A real finger on the node showing [text]: a tap at the middle of its bounds,
     * through the shell. The accessibility action can land on a stale copy of the
     * node (the tree reports the same node from more than one window), and a tap is
     * what a person does anyway.
     */
    fun tap(text: String): Boolean {
        val node = find(text) ?: return false
        val r = android.graphics.Rect().also { node.getBoundsInScreen(it) }
        if (r.isEmpty) return false
        ui.executeShellCommand("input tap ${r.centerX()} ${r.centerY()}").use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes() }
        }
        return true
    }

    /** Every node showing [text], with what it says about itself, for the CI log. */
    fun describe(text: String) {
        all().filter { label(it).contains(text, ignoreCase = true) }.forEach { n ->
            val r = android.graphics.Rect().also { n.getBoundsInScreen(it) }
            android.util.Log.i(
                "CI-A11Y",
                "match '${label(n)}' class=${n.className} clickable=${n.isClickable} enabled=${n.isEnabled} " +
                    "selected=${n.isSelected} focusable=${n.isFocusable} bounds=$r",
            )
        }
    }

    /** Empties the log, so what a step says can be read back without an earlier run in the way. */
    fun clearLog() {
        ui.executeShellCommand("logcat -c").use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes() }
        }
    }

    /** What the app itself has said on the CI-A11Y log since [clearLog]. */
    fun logText(): String {
        var out = ""
        ui.executeShellCommand("logcat -d -s CI-A11Y").use { pfd ->
            out = java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        }
        return out
    }

    fun previewClockMs(): Long? {
        val clock = Regex("(?<![0-9])([0-9]{2}):([0-9]{2})\\.([0-9])(?![0-9])")
        return all().flatMap { node -> clock.findAll(node.text?.toString().orEmpty()).toList() }
            .map { match -> (match.groupValues[1].toLong() * 60L + match.groupValues[2].toLong()) * 1000L + match.groupValues[3].toLong() * 100L }
            .firstOrNull { it < 8000L }
    }

    fun waitFor(text: String, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (find(text) != null) return true
            Thread.sleep(300)
        }
        return false
    }

    /**
     * Clicks the node showing [text]: through its nearest clickable ancestor
     * when it has one, else with a real tap at the middle of its bounds (the
     * CI tree showed Compose cards whose labels have no clickable ancestor in
     * the accessibility tree; the click is merged elsewhere).
     */
    fun click(text: String): Boolean {
        val label = find(text) ?: return false
        var node: android.view.accessibility.AccessibilityNodeInfo? = label
        while (node != null && !node.isClickable) node = node.parent
        if (node != null && node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) return true
        val r = android.graphics.Rect().also { label.getBoundsInScreen(it) }
        if (r.isEmpty) return false
        ui.executeShellCommand("input tap ${r.centerX()} ${r.centerY()}").use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes() }
        }
        return true
    }

    /** One swipe across the tool row, for a test that needs to walk it a known distance. */
    fun swipeRow(from: String, to: String) {
        ui.executeShellCommand("input swipe $from $to 250").use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes() }
        }
        Thread.sleep(450)
    }

    /** The system back gesture, as a person does it: closes a panel. */
    fun back() {
        ui.executeShellCommand("input keyevent 4").use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes() }
        }
        Thread.sleep(600)
    }

    /** Clicks [text], swiping the tool strip left a few times to bring it in view. */
    fun clickScrolling(text: String): Boolean {
        // The tool row scrolls both ways: a swipe one way brings the later tools in, the
        // other brings the earlier ones back. Trying only one way left the row at its start
        // and the tool out of reach, which read as "the panel never opened".
        // Alternating directions, so a row that was scrolled past the tool comes back to it
        // instead of walking away in one direction and giving up.
        repeat(8) { step ->
            if (click(text)) return true
            val swipe = if (step % 2 == 0) "1000 2175 200 2175" else "200 2175 1000 2175"
            ui.executeShellCommand("input swipe $swipe 250").use { it.fileDescriptor }
            Thread.sleep(500)
        }
        android.util.Log.i("CI-A11Y", "clickScrolling: '$text' was never in the tool row")
        return false
    }
}
