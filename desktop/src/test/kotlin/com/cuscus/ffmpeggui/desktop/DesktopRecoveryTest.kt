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

    @Test fun oneSaveReadsLikeAPersonWroteIt() {
        val line = DesktopRecovery.launchNotice(listOf(File("edit-1.ffgui.json")))
        assertEquals("1 automatic save from an earlier session.", line)
    }

    @Test fun severalSavesAreCountedAndPlural() {
        val line = DesktopRecovery.launchNotice((1..3).map {File("edit-$it.ffgui.json")})
        assertEquals("3 automatic saves from earlier sessions.", line)
        assertFalse(DesktopRecovery.launchNotice((1..2).map {File("edit-$it.ffgui.json")})!!.contains("sessions are"))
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
