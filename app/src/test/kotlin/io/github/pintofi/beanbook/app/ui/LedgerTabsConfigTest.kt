package io.github.pintofi.beanbook.app.ui

import io.github.pintofi.beanbook.app.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerTabsConfigTest {
    @Test fun parsesBuiltinsCustomReportDashboardAndPathTargets() {
        val parsed = LedgerTabsConfig.parseSyncConfig(
            """
            {
              "rootFile": "index.bean",
              "bottomTabs": {
                "version": 2,
                "tabs": [
                  { "page": "home" },
                  { "page": "report", "report": "income_statement", "label": "收益", "icon": "pie_chart" },
                  { "page": "dashboard", "dashboardId": "_investments-", "label": "投资", "icon": "trending_up" },
                  { "page": "path", "path": "extension/Custom/", "label": "自定义" },
                  { "page": "more" }
                ]
              }
            }
            """.trimIndent(),
        ).getOrThrow()!!

        val tabs = parsed.tabs
        assertEquals(Surface.HOME, tabs[0].builtin)
        assertEquals(DefaultReport.INCOME_STATEMENT.path, tabs[1].reportPath)
        assertEquals("收益", tabs[1].label)
        assertEquals(BottomTabs.dashboardPath("_investments-"), tabs[2].reportPath)
        assertEquals("extension/Custom/", tabs[3].reportPath)
        assertEquals(Surface.MORE, tabs[4].builtin)
    }

    @Test fun allDashboardTabsAndMoreAreParsedInOrder() {
        val parsed = LedgerTabsConfig.parseSyncConfig(
            """
            {
              "bottomTabs": {
                "version": 2,
                "tabs": [
                  { "page": "dashboard", "dashboardId": "_overview-", "label": "总览", "icon": "bar_chart" },
                  { "page": "dashboard", "dashboardId": "_investments-", "label": "投资", "icon": "trending_up" },
                  { "page": "dashboard", "dashboardId": "_income-", "label": "收入", "icon": "savings" },
                  { "page": "dashboard", "dashboardId": "_expenses-", "label": "支出", "icon": "wallet" },
                  { "page": "more" }
                ]
              }
            }
            """.trimIndent(),
        ).getOrThrow()!!

        assertEquals(
            listOf("总览", "投资", "收入", "支出"),
            parsed.tabs.dropLast(1).map { it.label },
        )
        assertEquals(
            listOf("_overview-", "_investments-", "_income-", "_expenses-").map(BottomTabs::dashboardPath),
            parsed.tabs.dropLast(1).map { it.reportPath },
        )
        assertEquals(Surface.MORE, parsed.tabs.last().builtin)
    }

    @Test fun moreIsAppendedAndSyncFileWithoutBottomTabsReturnsNull() {
        val parsed = LedgerTabsConfig.parseSyncConfig(
            """
            {
              "bottomTabs": {
                "version": 2,
                "tabs": [
                  { "page": "reports" },
                  { "page": "home" }
                ]
              }
            }
            """.trimIndent(),
        ).getOrThrow()!!
        assertEquals(
            listOf(Surface.REPORTS, Surface.HOME, Surface.MORE),
            parsed.tabs.map { it.builtin },
        )
        assertNull(LedgerTabsConfig.parseSyncConfig("""{"rootFile":"index.bean"}""").getOrThrow())
    }

    @Test fun rejectsUnknownPagesMissingTargetsAndOldVersion() {
        assertTrue(
            LedgerTabsConfig.parseSyncConfig("""{"bottomTabs":{"version":2,"tabs":[{"page":"nowhere"}]}}""").isFailure,
        )
        assertTrue(
            LedgerTabsConfig.parseSyncConfig("""{"bottomTabs":{"version":2,"tabs":[{"page":"dashboard","label":"X"}]}}""").isFailure,
        )
        assertTrue(
            LedgerTabsConfig.parseSyncConfig("""{"bottomTabs":{"version":2,"tabs":[{"page":"dashboard","dashboardId":"x"}]}}""").isFailure,
        )
        assertTrue(
            LedgerTabsConfig.parseSyncConfig("""{"bottomTabs":{"version":2,"tabs":[{"page":"report","report":"NOPE","label":"X"}]}}""").isFailure,
        )
        assertTrue(
            LedgerTabsConfig.parseSyncConfig("""{"bottomTabs":{"version":1,"tabs":[{"page":"home"}]}}""").isFailure,
        )
        assertTrue(LedgerTabsConfig.parseSyncConfig("not json").isFailure)
        assertTrue(LedgerTabsConfig.parseSyncConfig("""{"bottomTabs":[]}""").isFailure)
        assertTrue(LedgerTabsConfig.parseSyncConfig("""{"navigation":{"version":1,"items":[{"page":"home"}]}}""").isFailure)
        assertTrue(LedgerTabsConfig.parseSyncConfig("""{"navigation":[]}""").isFailure)
    }

    @Test fun parsesUniversalNavigationSharedItemsAndMobileOverride() {
        val shared = LedgerTabsConfig.parseSyncConfig(
            """
            {
              "navigation": {
                "version": 2,
                "items": [
                  { "page": "dashboard", "dashboardId": "_overview-", "label": "总览", "icon": "bar_chart" },
                  { "page": "dashboards", "label": "看板" }
                ],
                "desktop": {
                  "items": [
                    { "page": "home" },
                    { "page": "dashboard", "dashboardId": "_strc_investment-strc-", "label": "STRC" }
                  ]
                }
              }
            }
            """.trimIndent(),
        ).getOrThrow()!!
        assertEquals(listOf("总览", "看板"), shared.tabs.dropLast(1).map { it.label })
        assertEquals("extension/FavaDashboards/", shared.tabs[1].reportPath)
        assertEquals(Surface.MORE, shared.tabs.last().builtin)

        val mobileOverride = LedgerTabsConfig.parseSyncConfig(
            """
            {
              "navigation": {
                "version": 2,
                "items": [{ "page": "home" }],
                "mobile": {
                  "tabs": [
                    { "page": "dashboard", "dashboardId": "_investments-", "label": "投资" },
                    { "page": "more" }
                  ]
                }
              },
              "bottomTabs": {
                "version": 2,
                "tabs": [{ "page": "journal" }, { "page": "more" }]
              }
            }
            """.trimIndent(),
        ).getOrThrow()!!
        assertEquals(listOf("投资"), mobileOverride.tabs.dropLast(1).map { it.label })
        assertEquals(Surface.MORE, mobileOverride.tabs.last().builtin)
    }
}