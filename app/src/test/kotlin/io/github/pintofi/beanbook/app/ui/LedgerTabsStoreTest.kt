package io.github.pintofi.beanbook.app.ui

import io.github.pintofi.beanbook.app.Surface
import io.github.pintofi.beanbook.core.data.ProjectWorkspace
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerTabsStoreTest {
    private val investment = BottomTab(
        id = "custom.investment",
        label = "投资",
        iconKey = TabIcon.TRENDING_UP.key,
        reportPath = BottomTabs.dashboardPath("_investments-"),
    )

    private fun tempRoot(): File = Files.createTempDirectory("beanbook-tabs-test").toFile()

    private fun ledgerDir(root: File, id: String): File {
        val ledger = ProjectWorkspace(root).projectDir(id)
        ledger.mkdirs()
        File(ledger, "main.beancount").writeText("2000-01-01 open Assets:Cash\n")
        return ledger
    }

    private fun layoutWithInvestment(): List<BottomTab> {
        val withoutBalances = BottomTabs.remove(BottomTabs.DEFAULT, BottomTabs.builtin(Surface.BALANCES).id)
        return BottomTabs.add(withoutBalances, investment)!!
    }

    @Test fun tabsAreSavedInAppStateNotInsideTheLedgerFolderAndReadBack() {
        val root = tempRoot()
        val ledger = ledgerDir(root, "personal")
        val state = File(root, "state")
        val tabs = layoutWithInvestment()
        val store = LedgerTabsStore(state)
        assertEquals(BottomTabs.DEFAULT, store.tabsOf("personal"))

        store.setTabs("personal", tabs)

        val file = store.fileFor("personal")
        assertTrue(file.isFile)
        assertEquals("personal", file.name)
        assertFalse(File(ledger, LedgerTabsStore.LEGACY_FILE_NAME).exists())
        assertEquals(tabs, store.tabsOf("personal"))
        // A fresh store, as after restarting the app, reads the same layout.
        assertEquals(tabs, LedgerTabsStore(state).tabsOf("personal"))
    }

    @Test fun defaultLayoutAndEmptyReportLeaveNoFile() {
        val root = tempRoot()
        val state = File(root, "state")
        val store = LedgerTabsStore(state)
        store.setTabs("personal", layoutWithInvestment())
        store.setDefaultReport("personal", DefaultReport.BALANCE_SHEET.name)
        assertTrue(store.fileFor("personal").isFile)
        assertEquals(DefaultReport.BALANCE_SHEET.name, store.defaultReportOf("personal"))

        store.setTabs("personal", BottomTabs.DEFAULT)
        assertTrue(store.fileFor("personal").isFile)
        store.setDefaultReport("personal", "")
        assertFalse(store.fileFor("personal").exists())
        assertNull(store.configOf("personal"))
    }

    @Test fun eachLedgerKeepsItsOwnTabs() {
        val root = tempRoot()
        val state = File(root, "state")
        val store = LedgerTabsStore(state)
        val tabs = layoutWithInvestment()

        store.setTabs("personal", tabs)

        assertTrue(store.fileFor("personal").isFile)
        assertFalse(store.fileFor("family").exists())
        assertEquals(tabs, store.tabsOf("personal"))
        assertEquals(BottomTabs.DEFAULT, store.tabsOf("family"))
    }

    @Test fun legacyLedgerFileIsAdoptedOnceAndNeverOverwritesLocalState() {
        val root = tempRoot()
        val ledger = ledgerDir(root, "personal")
        val state = File(root, "state")
        val store = LedgerTabsStore(state)
        val old = layoutWithInvestment()
        val legacyFile = File(ledger, LedgerTabsStore.LEGACY_FILE_NAME)
        legacyFile.writeText(
            "version=1\ntabs=${BottomTabs.encode(old)}\nreport=${DefaultReport.DASHBOARDS.name}\n",
        )

        store.adoptLegacy("personal", legacyFile, null, "")
        assertEquals(old, store.tabsOf("personal"))
        assertEquals(DefaultReport.DASHBOARDS.name, store.defaultReportOf("personal"))

        store.setTabs("personal", BottomTabs.DEFAULT)
        store.adoptLegacy("personal", legacyFile, null, "")
        assertEquals(BottomTabs.DEFAULT, store.tabsOf("personal"))
    }

    @Test fun legacyAppearanceSettingIsAdoptedWhenNoLedgerFileExists() {
        val root = tempRoot()
        val state = File(root, "state")
        val store = LedgerTabsStore(state)
        val old = layoutWithInvestment()

        store.adoptLegacy("personal", null, old, DefaultReport.DASHBOARDS.name)

        assertEquals(old, store.tabsOf("personal"))
        assertEquals(DefaultReport.DASHBOARDS.name, store.defaultReportOf("personal"))
    }
}