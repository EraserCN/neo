package com.neo.browser.data

import com.google.gson.Gson
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MatrixAccessTest {
    @get:Rule val temp = TemporaryFolder()
    private val marker get() = File(temp.root, "matrix_enabled")
    private val enabled = BrowserSettings(matrixThemeEnabled = true, showHomeRabbit = true)

    @Test fun newInstallationStaysHiddenEvenWhenSettingsComeFromBackup() {
        val access = MatrixAccess(marker)
        assertFalse(access.restore(BrowserSettings()).matrixThemeEnabled)
        val restored = access.restore(Gson().fromJson(Gson().toJson(enabled), BrowserSettings::class.java))
        assertEquals(enabled.copy(matrixThemeEnabled = false), restored)
        assertFalse(access.unlocked)
        assertFalse(access.setEnabled(true))
        assertFalse(marker.exists())
    }

    @Test fun unlockingAloneDoesNotActivateOrPersistAcrossRestarts() {
        val access = MatrixAccess(marker)
        access.unlock()
        assertTrue(access.unlocked)
        assertFalse(access.restore(enabled).matrixThemeEnabled)
        assertFalse(MatrixAccess(marker).unlocked)
        assertFalse(marker.exists())
    }

    @Test fun explicitChoiceSurvivesUpdateButIsNotTransferredToAnotherInstall() {
        val first = MatrixAccess(marker)
        first.unlock()
        assertTrue(first.setEnabled(true))
        val upgraded = MatrixAccess(marker)
        assertEquals(enabled, upgraded.restore(enabled))
        assertTrue(upgraded.unlocked)
        assertFalse(MatrixAccess(File(temp.newFolder(), marker.name)).restore(enabled).matrixThemeEnabled)
        assertTrue(upgraded.setEnabled(false))
        assertFalse(MatrixAccess(marker).restore(enabled).matrixThemeEnabled)
    }

    @Test fun oldUnlockIsMigratedOnlyWhenUpdatingTheExistingInstallation() {
        assertTrue(MatrixAccess.isUpgrade(100L, 200L))
        assertFalse(MatrixAccess.isUpgrade(200L, 200L))
        assertFalse(MatrixAccess.isUpgrade(0L, 200L))
    }
}
