package com.cuscus.ffmpeggui.desktop

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DesktopRecoveryTest {

    @Test fun nothingToRecoverMeansNoLine() {
        assertNull(DesktopRecovery.launchNotice(emptyList()))
    }

    @Test fun oneSaveIsOfferedWithoutACount() {
        val line = DesktopRecovery.launchNotice(listOf(File("edit-1.ffgui.json")))
        assertNotNull(line)
        assertFalse(line!!.contains("1 automatic saves"))
    }

    @Test fun severalSavesAreCounted() {
        val line = DesktopRecovery.launchNotice((1..3).map {File("edit-$it.ffgui.json")})
        assertTrue(line!!.contains("3 automatic saves"))
    }

    @Test fun theListNeverOpensByItselfOnLaunch() {
        assertFalse(DesktopRecovery.opensOnLaunch())
    }

    /** The launch state the editor starts in: saves exist, and no dialog is up. */
    @Test fun controllerWithSavesOnDiskStartsWithoutADialog() = runBlocking {
        val root = Files.createTempDirectory("recovery-launch").toFile()
        try {
            val store = DesktopAutosave(root)
            store.save(DesktopProject.create(DesktopSource("/tmp/missing-test-source.mp4", com.cuscus.ffmpeggui.core.model.MediaInfo.of(5000, true, 320, 180, 0, false))))
            assertEquals(1, store.entries().size)
            assertNotNull(DesktopRecovery.launchNotice(store.entries()))
            assertFalse(DesktopRecovery.opensOnLaunch())
        } finally { root.deleteRecursively() }
    }
}
