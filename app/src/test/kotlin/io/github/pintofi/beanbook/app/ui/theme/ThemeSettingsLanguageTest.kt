package io.github.pintofi.beanbook.app.ui.theme

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeSettingsLanguageTest {

    @Test fun `defaults to SYSTEM and persists ZH_CN and EN across reloads`() {
        val dir = Files.createTempDirectory("theme-lang-test").toFile()
        try {
            assertEquals(AppLanguage.SYSTEM, ThemeSettings.readLanguage(dir))
            val settings = ThemeSettings(dir)
            assertEquals(AppLanguage.SYSTEM, settings.language.value)

            settings.setLanguage(AppLanguage.ZH_CN)
            assertEquals(AppLanguage.ZH_CN, ThemeSettings.readLanguage(dir))
            assertEquals(AppLanguage.ZH_CN, ThemeSettings(dir).language.value)

            settings.setLanguage(AppLanguage.EN)
            assertEquals(AppLanguage.EN, ThemeSettings.readLanguage(dir))
            assertEquals(AppLanguage.EN, ThemeSettings(dir).language.value)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `falls back to SYSTEM when persisted language value is invalid`() {
        val dir = Files.createTempDirectory("theme-lang-invalid").toFile()
        try {
            dir.resolve("appearance").writeText("theme=DARK\nlanguage=INVALID_VALUE\n")
            assertEquals(AppLanguage.SYSTEM, ThemeSettings.readLanguage(dir))
            val settings = ThemeSettings(dir)
            assertEquals(AppLanguage.SYSTEM, settings.language.value)
            assertEquals(ThemeChoice.DARK, settings.choice.value)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `addEntryInMenu defaults to true and persists across reloads`() {
        val dir = Files.createTempDirectory("theme-add-entry-menu-test").toFile()
        try {
            val settings = ThemeSettings(dir)
            assertTrue(settings.addEntryInMenu.value)

            settings.setAddEntryInMenu(false)
            assertFalse(ThemeSettings(dir).addEntryInMenu.value)

            settings.setAddEntryInMenu(true)
            assertTrue(ThemeSettings(dir).addEntryInMenu.value)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `allowScreenshots defaults to true and persists across reloads`() {
        val dir = Files.createTempDirectory("theme-screenshots-test").toFile()
        try {
            val settings = ThemeSettings(dir)
            assertTrue(settings.allowScreenshots.value)

            settings.setAllowScreenshots(false)
            assertFalse(ThemeSettings(dir).allowScreenshots.value)

            settings.setAllowScreenshots(true)
            assertTrue(ThemeSettings(dir).allowScreenshots.value)
        } finally {
            dir.deleteRecursively()
        }
    }
}
