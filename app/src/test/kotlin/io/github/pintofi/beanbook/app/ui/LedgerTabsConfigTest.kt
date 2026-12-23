package io.github.pintofi.beanbook.app.ui

import io.github.pintofi.beanbook.app.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerTabsConfigTest {
    @Test fun parsesBuiltinsCustomReportAndPathTargets() {
        val parsed = LedgerTabsConfig.parse(
            """
            {
              "version": 1,
              "tabs": [
                { "page": "home" },
                { "page": "report", "report": "income_statement", "label": "收益", "icon": "pie_chart" },
                { "page": "dashboard", "id": "_investments-", "label": "投资", "icon": "trending_up" },
                { "page": "path", "path": "extension/Custom/", "label": "自定义" },
                { "page": "more" }
              ]
            }
            """.trimIndent(),
        ).getOrThrow()

        val tabs = parsed.tabs
        assertEquals(Surface.HOME, tabs[0].builtin)
        assertEquals(DefaultReport.INCOME_STATEMENT.path, tabs[1].reportPath)
        assertEquals("收益", tabs[1].label)
        assertEquals(BottomTabs.dashboardPath("_investments-"), tabs[2].reportPath)
        assertEquals("extension/Custom/", tabs[3].reportPath)
        assertEquals(Surface.MORE, tabs[4].builtin)
    }

    @Test fun reportsEntryCanSetDefaultPageAndMoreIsAlwaysAppended() {
        val parsed = LedgerTabsConfig.parse(
            """
            {
              "tabs": [
                { "page": "reports", "report": "balance_sheet" },
                { "page": "home" }
              ]
            }
            """.trimIndent(),
        ).getOrThrow()
        assertEquals(DefaultReport.BALANCE_SHEET.name, parsed.defaultReport)
        assertEquals(
            listOf(Surface.REPORTS, Surface.HOME, Surface.MORE),
            parsed.tabs.map { it.builtin },
        )
    }

    @Test fun rejectsUnknownPagesAndMissingCustomLabels() {
        assertTrue(
            LedgerTabsConfig.parse("""{"tabs":[{"page":"nowhere"}]}""").isFailure,
        )
        assertTrue(
            LedgerTabsConfig.parse("""{"tabs":[{"page":"dashboard","id":"x"}]}""").isFailure,
        )
        assertTrue(
            LedgerTabsConfig.parse("""{"tabs":[{"page":"reports","report":"NOPE"}]}""").isFailure,
        )
        assertTrue(LedgerTabsConfig.parse("not json").isFailure)
    }

    @Test fun parsesBottomTabsInsideSyncConfigAndReturnsNullWhenAbsent() {
        val parsed = LedgerTabsConfig.parseSyncConfig(
            """
            {
              "rootFile": "index.bean",
              "requiredPlugins": ["fava-dashboards"],
              "bottomTabs": {
                "version": 1,
                "tabs": [
                  { "page": "home" },
                  { "page": "reports", "report": "income_statement" },
                  { "page": "more" }
                ]
              }
            }
            """.trimIndent(),
        ).getOrThrow()

        assertEquals(
            listOf(Surface.HOME, Surface.REPORTS, Surface.MORE),
            parsed!!.tabs.map { it.builtin },
        )
        assertEquals(DefaultReport.INCOME_STATEMENT.name, parsed.defaultReport)
        assertEquals(null, LedgerTabsConfig.parseSyncConfig("""{"rootFile":"index.bean"}""").getOrThrow())
        assertTrue(
            LedgerTabsConfig.parseSyncConfig("""{"bottomTabs":[]}""").isFailure,
        )
    }
}