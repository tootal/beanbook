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

    @Test fun freshLedgerFollowsLedgerRepositoryAndUsesDefaultWhenAbsent() {
        val state = File(tempRoot(), "state")
        val store = LedgerTabsStore(state)
        assertEquals(TabsMode.LEDGER, store.stateOf("personal").mode)
        assertEquals(BottomTabs.DEFAULT, store.tabsOf("personal"))
        assertFalse(store.fileFor("personal").exists())
    }

    @Test fun ledgerRepositoryConfigIsReadByFollowLedgerAndNotWrittenIntoTheLedger() {
        val root = tempRoot()
        val ledger = ledgerDir(root, "personal")
        val repo = File(ledger, LedgerTabsConfig.SYNC_FILE_NAME)
        repo.writeText(
            """
            {
              "rootFile": "index.bean",
              "requiredPlugins": ["fava-dashboards"],
              "bottomTabs": {
                "version": 1,
                "defaultReport": "BALANCE_SHEET",
                "tabs": [
                  { "page": "home" },
                  { "page": "reports" },
                  { "page": "dashboard", "id": "_investments-", "label": "投资", "icon": "trending_up" },
                  { "page": "more" }
                ]
              }
            }
            """.trimIndent(),
        )
        val store = LedgerTabsStore(File(root, "state"))
        store.refresh("personal", ledger)
        val expectedTabs = listOf(
            BottomTabs.builtin(Surface.HOME),
            BottomTabs.builtin(Surface.REPORTS),
            BottomTab(
                id = "custom._investments-",
                label = "投资",
                iconKey = TabIcon.TRENDING_UP.key,
                reportPath = BottomTabs.dashboardPath("_investments-"),
            ),
            BottomTabs.builtin(Surface.MORE),
        )
        assertEquals(expectedTabs, store.tabsOf("personal"))
        assertEquals(DefaultReport.BALANCE_SHEET.name, store.defaultReportOf("personal"))
        assertEquals(TabsMode.LEDGER, store.stateOf("personal").mode)
        assertTrue(store.stateOf("personal").ledger != null)
        assertFalse(store.fileFor("personal").exists())
    }

    @Test fun customTabsStayInAppStateAndReadBackAfterRestart() {
        val root = tempRoot()
        val ledger = ledgerDir(root, "personal")
        val state = File(root, "state")
        val tabs = layoutWithInvestment()
        val store = LedgerTabsStore(state)

        store.setTabs("personal", tabs)

        assertEquals(TabsMode.CUSTOM, store.stateOf("personal").mode)
        assertTrue(store.fileFor("personal").isFile)
        assertEquals("personal", store.fileFor("personal").name)
        assertFalse(File(ledger, LedgerTabsConfig.LEGACY_FILE_NAME).exists())
        assertEquals(tabs, store.tabsOf("personal"))
        val reloaded = LedgerTabsStore(state)
        assertEquals(tabs, reloaded.tabsOf("personal"))
        assertEquals(TabsMode.CUSTOM, reloaded.stateOf("personal").mode)
    }

    @Test fun eachLedgerKeepsItsOwnModeAndCustomTabs() {
        val root = tempRoot()
        val state = File(root, "state")
        val store = LedgerTabsStore(state)
        val tabs = layoutWithInvestment()

        store.setTabs("personal", tabs)
        store.setMode("family", TabsMode.DEFAULT)

        assertEquals(tabs, store.tabsOf("personal"))
        assertEquals(BottomTabs.DEFAULT, store.tabsOf("family"))
        assertEquals(TabsMode.DEFAULT, store.stateOf("family").mode)
        assertTrue(store.fileFor("family").isFile)
    }

    @Test fun globalLayoutIsSharedByLedgersThatChooseGlobal() {
        val root = tempRoot()
        val state = File(root, "state")
        val store = LedgerTabsStore(state)
        val tabs = layoutWithInvestment()

        store.switchMode("personal", TabsMode.GLOBAL, LedgerTabsStore.Saved(tabs, DefaultReport.DASHBOARDS.name))
        assertEquals(tabs, store.tabsOf("personal"))
        assertEquals(DefaultReport.DASHBOARDS.name, store.defaultReportOf("personal"))

        store.setMode("family", TabsMode.GLOBAL)
        assertEquals(tabs, store.tabsOf("family"))
        assertEquals(DefaultReport.DASHBOARDS.name, store.defaultReportOf("family"))

        store.setGlobalTabs(BottomTabs.DEFAULT)
        assertEquals(BottomTabs.DEFAULT, store.tabsOf("personal"))
        assertEquals(BottomTabs.DEFAULT, store.tabsOf("family"))

        val reloaded = LedgerTabsStore(state)
        assertEquals(TabsMode.GLOBAL, reloaded.stateOf("personal").mode)
        assertEquals(BottomTabs.DEFAULT, reloaded.tabsOf("personal"))
    }

    @Test fun switchingModesSeedsCustomAndDefaultFromTheVisibleLayout() {
        val root = tempRoot()
        val state = File(root, "state")
        val store = LedgerTabsStore(state)
        val tabs = layoutWithInvestment()

        store.switchMode("personal", TabsMode.CUSTOM, LedgerTabsStore.Saved(tabs, ""))
        assertEquals(tabs, store.tabsOf("personal"))
        assertEquals(TabsMode.CUSTOM, store.stateOf("personal").mode)

        store.switchMode("personal", TabsMode.DEFAULT, store.resolve("personal"))
        assertEquals(BottomTabs.DEFAULT, store.tabsOf("personal"))

        // Switching back keeps the custom layout saved earlier rather than resetting it.
        store.switchMode("personal", TabsMode.CUSTOM, store.resolve("personal"))
        assertEquals(tabs, store.tabsOf("personal"))
    }

    @Test fun legacyLedgerFileIsAdoptedAsCustomOnceAndNeverOverwritesLocalState() {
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
        assertEquals(TabsMode.CUSTOM, store.stateOf("personal").mode)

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
        assertEquals(TabsMode.CUSTOM, store.stateOf("personal").mode)
    }

    @Test fun oldLocalFileWithoutModeIsStillReadAsCustom() {
        val root = tempRoot()
        val state = File(root, "state")
        val tabsDir = File(state, "ledger-tabs").apply { mkdirs() }
        val tabs = layoutWithInvestment()
        File(tabsDir, "personal").writeText(
            "version=1\ntabs=${BottomTabs.encode(tabs)}\nreport=\n",
        )

        val store = LedgerTabsStore(state)
        assertEquals(TabsMode.CUSTOM, store.stateOf("personal").mode)
        assertEquals(tabs, store.tabsOf("personal"))
    }

    @Test fun legacyStandaloneTabsFileIsReadWhenSyncConfigHasNoSection() {
        val root = tempRoot()
        val ledger = ledgerDir(root, "personal")
        File(ledger, LedgerTabsConfig.SYNC_FILE_NAME).writeText("""{"rootFile":"index.bean"}""")
        File(ledger, LedgerTabsConfig.LEGACY_FILE_NAME).writeText(
            """
            {
              "version": 1,
              "tabs": [
                { "page": "home" },
                { "page": "balances" },
                { "page": "more" }
              ]
            }
            """.trimIndent(),
        )
        val store = LedgerTabsStore(File(root, "state"))

        store.refresh("personal", ledger)

        assertEquals(
            listOf(
                BottomTabs.builtin(Surface.HOME),
                BottomTabs.builtin(Surface.BALANCES),
                BottomTabs.builtin(Surface.MORE),
            ),
            store.tabsOf("personal"),
        )
        assertNull(store.stateOf("personal").ledgerError)
    }

    @Test fun invalidRepositoryConfigKeepsFollowingLedgerButReportsTheProblem() {
        val root = tempRoot()
        val ledger = ledgerDir(root, "personal")
        File(ledger, LedgerTabsConfig.SYNC_FILE_NAME).writeText(
            """{"rootFile":"index.bean","bottomTabs":[]}""",
        )
        val store = LedgerTabsStore(File(root, "state"))

        store.refresh("personal", ledger)

        assertEquals(BottomTabs.DEFAULT, store.tabsOf("personal"))
        assertNull(store.stateOf("personal").ledger)
        assertTrue(store.stateOf("personal").ledgerError != null)
    }
}