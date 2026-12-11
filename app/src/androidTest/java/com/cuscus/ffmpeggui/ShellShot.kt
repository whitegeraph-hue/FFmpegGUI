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

    /** Every label in the tree, for a test that reads a value instead of clicking it. */
    fun texts(): List<String> = all().map { label(it) }.filter { it.isNotBlank() }

    /** What the accessibility tree holds, for the CI log when a lookup fails. */
    fun dump() {
        val nodes = all()
        android.util.Log.i("CI-A11Y", "nodes=${nodes.size}")
        nodes.forEach { android.util.Log.i("CI-A11Y", "${it.className} click=${it.isClickable} '${label(it)}'") }
    }

    /** Every node showing [text]: the exact ones when there are any, else the ones containing it. */
    private fun matches(text: String): List<android.view.accessibility.AccessibilityNodeInfo> {
        val nodes = all()
        val exact = nodes.filter {
            it.text?.toString()?.equals(text, ignoreCase = true) == true ||
                it.contentDescription?.toString()?.equals(text, ignoreCase = true) == true
        }
        return exact.ifEmpty { nodes.filter { label(it).contains(text, ignoreCase = true) } }
    }

    private fun find(text: String): android.view.accessibility.AccessibilityNodeInfo? = matches(text).firstOrNull()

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
    fun click(text: String): Boolean = find(text)?.let { clickNode(it) } ?: false

    private fun clickNode(label: android.view.accessibility.AccessibilityNodeInfo): Boolean {
        var node: android.view.accessibility.AccessibilityNodeInfo? = label
        while (node != null && !node.isClickable) node = node.parent
        if (node != null && node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) return true
        val r = boundsOf(label)
        if (r.isEmpty) return false
        ui.executeShellCommand("input tap ${r.centerX()} ${r.centerY()}").use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes() }
        }
        return true
    }

    private fun screenSize(): android.graphics.Point = displaySize

    /** The height of the display itself, which a tap is measured against. */
    fun realHeight(): Int = displaySize.y

    /**
     * The display, not the app's window: an accessibility bound is measured from the top of
     * the display, while the window's metrics leave the status and navigation bars out, so a
     * row near the bottom of the screen reads as below the window's height and looks off it.
     */
    private val displaySize: android.graphics.Point by lazy {
        val out = StringBuilder()
        ui.executeShellCommand("wm size").use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).use { out.append(String(it.readBytes())) }
        }
        val found = Regex("(\\d+)x(\\d+)").find(out)
        if (found != null) {
            android.graphics.Point(found.groupValues[1].toInt(), found.groupValues[2].toInt())
        } else {
            val dm = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics
            android.graphics.Point(dm.widthPixels, dm.heightPixels)
        }
    }

    private fun tapAt(x: Int, y: Int) {
        ui.executeShellCommand("input tap $x $y").use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes() }
        }
    }

    /** A real tap at a point on the display. */
    fun tap(x: Int, y: Int) {
        ui.executeShellCommand("input tap $x $y").use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes() }
        }
    }

    /** Whether the tree holds [text] at all, on the screen or not. */
    fun inTree(text: String): Boolean = find(text) != null

    /** What the tree says about [text]: where it is, whether it takes a click, and in which window. */
    fun describe(text: String): String {
        val node = find(text) ?: return "not in the tree"
        val r = boundsOf(node)
        return "bounds=$r clickable=${node.isClickable} class=${node.className} window=${node.windowId} " +
            "windows=${ui.windows.joinToString(",") { "${it.id}:${it.type}:${android.graphics.Rect().also { rect -> it.getBoundsInScreen(rect) }}" }}"
    }

    /**
     * Clicks [label] and waits for [expected] to be on the screen: Compose's own click on the
     * node or one of its parents first, then a real tap where the node says it is, and, if
     * that changes nothing, the same tap shifted by the distance between the app window and
     * the display (a bounds inside the window is reported from the window's top, while a tap
     * is on the display). Each attempt is judged by the screen, not by what the call returned.
     */
    fun clickAndWait(label: String, expected: String, timeoutMs: Long = 6_000): Boolean {
        val node = onScreenNode(label) ?: return false
        var ancestor: android.view.accessibility.AccessibilityNodeInfo? = node
        repeat(5) {
            if (ancestor != null && ancestor.isClickable &&
                ancestor.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) &&
                waitFor(expected, timeoutMs)
            ) return true
            ancestor = ancestor?.parent
        }
        val r = boundsOf(node)
        if (r.isEmpty) return false
        val shift = (realScreenSize().y - screenSize().y).coerceAtLeast(0)
        for (offset in listOf(0, shift, -shift)) {
            tapAt(r.centerX(), r.centerY() + offset)
            if (waitFor(expected, 3_000)) return true
        }
        return false
    }

    /**
     * The first node showing [text] whose middle is on the screen now. A label can be in
     * the tree more than once (a row keeps some of its items off the screen, and a window
     * can hold a copy), and a tap at the middle of an off-screen one lands on something
     * else entirely: only an on-screen one is a thing a finger could reach.
     */
    private fun onScreenNode(text: String): android.view.accessibility.AccessibilityNodeInfo? {
        val size = screenSize()
        return matches(text).firstOrNull { node ->
            val r = android.graphics.Rect().also { node.getBoundsInScreen(it) }
            !r.isEmpty && r.centerX() in 0..size.x && r.centerY() in 0..size.y
        }
    }

    private fun boundsOf(node: android.view.accessibility.AccessibilityNodeInfo): android.graphics.Rect =
        android.graphics.Rect().also { node.getBoundsInScreen(it) }

    /** Whether [text] sits on the screen now. */
    fun onScreen(text: String): Boolean = onScreenNode(text) != null

    /** Clicks [text] only when it is on the screen now. */
    fun clickOnScreen(text: String): Boolean {
        val node = onScreenNode(text) ?: return false
        return clickNode(node)
    }

    /** The height of the middle of the on-screen node showing [text], for a swipe along its row. */
    fun centerYOnScreen(text: String): Int? = onScreenNode(text)?.let { boundsOf(it).centerY() }

    /**
     * Scrolls the lowest sideways-scrolling row on the screen — the tool row, under the
     * timeline — one page along through the tree, and waits for it to come to rest, so
     * that the next scroll does not start from a page still moving. [backwards] walks the
     * row the other way. Returns whether the row moved.
     */
    fun scrollToolRow(backwards: Boolean = false): Boolean {
        val size = screenSize()
        val rows = all().filter { node ->
            if (!node.isScrollable) return@filter false
            val r = boundsOf(node)
            r.width() > r.height() * 2 && r.height() in 20..(size.y / 3)
        }
        val row = rows.maxByOrNull { boundsOf(it).bottom } ?: return false
        val action = if (backwards) {
            android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        } else {
            android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        }
        var previous = texts()
        if (!row.performAction(action)) return false
        val end = System.currentTimeMillis() + 4_000
        while (System.currentTimeMillis() < end) {
            Thread.sleep(300)
            val now = texts()
            if (now == previous) break
            previous = now
        }
        return true
    }

    /** The labels of the nodes whose middle sits in the band around [y], for saying what a row shows now. */
    fun labelsAt(y: Int, band: Int = 130): List<String> = all().mapNotNull { node ->
        val r = boundsOf(node)
        if (!r.isEmpty && r.centerY() in (y - band)..(y + band)) label(node) else null
    }.filter { it.isNotBlank() }.distinct()

    /** Swipes left across the row at [y], as a finger would, to bring its later items into view. */
    fun swipeLeftAt(y: Int) {
        val size = screenSize()
        val from = (size.x * 0.88f).toInt()
        val to = (size.x * 0.12f).toInt()
        ui.executeShellCommand("input swipe $from $y $to $y 300").use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes() }
        }
    }

    /** Clicks [text], swiping the tool strip left a few times to bring it in view. */
    fun clickScrolling(text: String): Boolean {
        repeat(15) {
            if (click(text)) return true
            val strip=all().firstOrNull {n->
                val r=android.graphics.Rect().also {n.getBoundsInScreen(it)}
                n.isScrollable && r.width()>r.height()*2 && r.height()>20
            }
            if(strip!=null)strip.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            Thread.sleep(400)
        }
        return false
    }
}
