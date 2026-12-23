package io.github.pintofi.beanbook.app.ui.theme

import io.github.pintofi.beanbook.app.Surface
import io.github.pintofi.beanbook.app.ui.BottomTab
import io.github.pintofi.beanbook.app.ui.BottomTabs
import io.github.pintofi.beanbook.app.ui.TabIcon
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A restored backup replaces the appearance file; the running app must take it up and not write the old one back. */
class ThemeReloadTest {

    @Test fun reloadTakesUpAReplacedFileAndLaterChangesKeepIt() {
        val dir = Files.createTempDirectory("theme").toFile()
        try {
            File(dir, "appearance").writeText("theme=LIGHT\n")
            val settings = ThemeSettings(dir)
            assertEquals(ThemeChoice.LIGHT, settings.choice.value)

            File(dir, "appearance").writeText("theme=DARK\nmotion=reduced\n")
            settings.reload()
            assertEquals(ThemeChoice.DARK, settings.choice.value)
            assertEquals(true, settings.comfort.value.reduceMotion)

            settings.setChoice(ThemeChoice.DARK)
            assertEquals(true, File(dir, "appearance").readText().contains("motion=reduced"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun bottomTabsPersistPerProjectAndDefaultIsStoredAsAbsence() {
        val dir = Files.createTempDirectory("theme-tabs").toFile()
        try {
            val settings = ThemeSettings(dir)
            val custom = BottomTab(
                id = "custom.investment",
                label = "投资",
                iconKey = TabIcon.TRENDING_UP.key,
                reportPath = BottomTabs.dashboardPath("_investments-"),
            )
            val oneLedger = BottomTabs.add(
                BottomTabs.remove(BottomTabs.DEFAULT, BottomTabs.builtin(Surface.BALANCES).id),
                custom,
            )!!
            settings.setBottomTabs("personal", oneLedger)

            assertEquals(oneLedger, settings.bottomTabsOf("personal"))
            assertEquals(BottomTabs.DEFAULT, settings.bottomTabsOf("other"))
            val saved = File(dir, "appearance").readText()
            assertTrue(saved.contains("tabs.personal="))

            val reloaded = ThemeSettings(dir)
            assertEquals(oneLedger, reloaded.bottomTabsOf("personal"))
            assertEquals(BottomTabs.DEFAULT, reloaded.bottomTabsOf("other"))

            reloaded.setBottomTabs("personal", BottomTabs.DEFAULT)
            assertEquals(BottomTabs.DEFAULT, reloaded.bottomTabsOf("personal"))
            assertFalse(File(dir, "appearance").readText().contains("tabs.personal="))
        } finally {
            dir.deleteRecursively()
        }
    }
}
