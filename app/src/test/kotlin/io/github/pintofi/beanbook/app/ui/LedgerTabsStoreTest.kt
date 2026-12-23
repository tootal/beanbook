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

    private fun workspaceWith(id: String): Pair<ProjectWorkspace, File> {
        val root = Files.createTempDirectory("beanbook-tabs-test").toFile()
        val workspace = ProjectWorkspace(root)
        val ledger = workspace.projectDir(id)
        ledger.mkdirs()
        File(ledger, "main.beancount").writeText("2000-01-01 open Assets:Cash\n")
        return workspace to root
    }

    private fun layoutWithInvestment(): List<BottomTab> {
        val withoutBalances = BottomTabs.remove(BottomTabs.DEFAULT, BottomTabs.builtin(Surface.BALANCES).id)
        return BottomTabs.add(withoutBalances, investment)!!
    }

    @Test fun tabsAreSavedInsideTheLedgerFolderAndReadBack() {
        val (workspace, _) = workspaceWith("personal")
        val tabs = layoutWithInvestment()
        val store = LedgerTabsStore(workspace)
        assertEquals(BottomTabs.DEFAULT, store.tabsOf("personal"))

        store.setTabs("personal", tabs)

        val file = store.fileFor("personal")
        assertTrue(file.isFile)
        assertEquals(".beanbook-tabs", file.name)
        assertEquals(tabs, store.tabsOf("personal"))
        // A fresh store, as after switching devices or restarting the app, reads the same layout.
        assertEquals(tabs, LedgerTabsStore(workspace).tabsOf("personal"))
    }

    @Test fun defaultLayoutAndEmptyReportLeaveNoFile() {
        val (workspace, _) = workspaceWith("personal")
        val store = LedgerTabsStore(workspace)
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
        val (workspace, _) = workspaceWith("personal")
        val other = workspace.projectDir("family")
        other.mkdirs()
        File(other, "main.beancount").writeText("2000-01-01 open Assets:Cash\n")
        val store = LedgerTabsStore(workspace)
        val tabs = layoutWithInvestment()

        store.setTabs("personal", tabs)

        assertTrue(store.fileFor("personal").isFile)
        assertFalse(store.fileFor("family").exists())
        assertEquals(tabs, store.tabsOf("personal"))
        assertEquals(BottomTabs.DEFAULT, store.tabsOf("family"))
    }

    @Test fun legacyAppSettingIsAdoptedOnceAndNeverOverwritesLedgerFile() {
        val (workspace, _) = workspaceWith("personal")
        val store = LedgerTabsStore(workspace)
        val old = layoutWithInvestment()

        store.adoptLegacy("personal", old, DefaultReport.DASHBOARDS.name)
        assertEquals(old, store.tabsOf("personal"))
        assertEquals(DefaultReport.DASHBOARDS.name, store.defaultReportOf("personal"))

        store.setTabs("personal", BottomTabs.DEFAULT)
        store.adoptLegacy("personal", old, DefaultReport.DASHBOARDS.name)
        assertEquals(BottomTabs.DEFAULT, store.tabsOf("personal"))
    }
}