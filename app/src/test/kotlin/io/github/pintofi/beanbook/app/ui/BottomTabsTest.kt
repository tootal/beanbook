package io.github.pintofi.beanbook.app.ui

import io.github.pintofi.beanbook.app.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BottomTabsTest {

    private val investment = BottomTab(
        id = "custom.investment",
        label = "投资",
        iconKey = TabIcon.TRENDING_UP.key,
        reportPath = BottomTabs.dashboardPath("_investments-"),
    )

    @Test fun defaultLayoutIsTheFiveBuiltInsEndingInMore() {
        assertEquals(
            listOf(Surface.HOME, Surface.JOURNAL, Surface.BALANCES, Surface.REPORTS, Surface.MORE),
            BottomTabs.DEFAULT.map { it.builtin },
        )
    }

    @Test fun addingNeedsRoomAndPlacesTheTabBeforeMore() {
        assertNull(BottomTabs.add(BottomTabs.DEFAULT, investment))

        val withoutBalances = BottomTabs.remove(BottomTabs.DEFAULT, BottomTabs.builtin(Surface.BALANCES).id)
        val added = BottomTabs.add(withoutBalances, investment)
        assertNotNull(added)
        assertEquals(
            listOf(Surface.HOME, Surface.JOURNAL, Surface.REPORTS, investment, Surface.MORE),
            added!!.map { it.builtin ?: it },
        )
    }

    @Test fun moreCannotBeRemovedOrMovedAndRemovingReturnsDefaultWhenAllBuiltInsRestored() {
        val more = BottomTabs.builtin(Surface.MORE)
        assertEquals(BottomTabs.DEFAULT, BottomTabs.remove(BottomTabs.DEFAULT, more.id))
        assertEquals(BottomTabs.DEFAULT, BottomTabs.move(BottomTabs.DEFAULT, more.id, -1))

        val hiddenBalances = BottomTabs.remove(BottomTabs.DEFAULT, BottomTabs.builtin(Surface.BALANCES).id)
        val restored = BottomTabs.add(hiddenBalances, BottomTabs.builtin(Surface.BALANCES))
        assertEquals(BottomTabs.DEFAULT, restored)
    }

    @Test fun sanitizeKeepsMoreLastCapsAtFiveAndDropsInvalidOrDuplicateCustomTabs() {
        val duplicate = investment.copy(label = "重复")
        val blank = BottomTab(id = "custom.blank", label = "", reportPath = "x")
        val cleaned = BottomTabs.sanitize(
            listOf(
                investment,
                duplicate,
                blank,
                BottomTabs.builtin(Surface.HOME),
                BottomTabs.builtin(Surface.HOME),
                BottomTabs.builtin(Surface.JOURNAL),
                BottomTabs.builtin(Surface.BALANCES),
                BottomTabs.builtin(Surface.REPORTS),
                BottomTabs.builtin(Surface.MORE),
            ),
        )
        assertEquals(5, cleaned.size)
        assertEquals(Surface.MORE, cleaned.last().builtin)
        assertEquals(listOf("投资"), cleaned.filter { it.isCustom }.map { it.label })
        assertTrue(cleaned.any { it.builtin == Surface.HOME })
    }

    @Test fun emptyInputStillKeepsMoreAsTheWayBack() {
        assertEquals(listOf(Surface.MORE), BottomTabs.sanitize(emptyList()).map { it.builtin })
    }

    @Test fun dashboardPathAndIdRoundTripIncludingSpacesAndPastedLinks() {
        val path = BottomTabs.dashboardPath("投资 看板")
        assertEquals("extension/FavaDashboards/?dashboard=%E6%8A%95%E8%B5%84%20%E7%9C%8B%E6%9D%BF", path)
        assertEquals("投资 看板", BottomTabs.dashboardId(path))
        assertEquals(
            "_investments-",
            BottomTabs.normalizeDashboardId(
                "https://example.test/ledger/extension/FavaDashboards/?dashboard=_investments-",
            ),
        )
        assertEquals("_investments-", BottomTabs.normalizeDashboardId("_investments-"))
        assertNull(BottomTabs.dashboardId(DefaultReport.INCOME_STATEMENT.path))
    }

    @Test fun encodeDecodePreservesBuiltInsAndCustomTabsWithQueryStrings() {
        val tabs = listOf(
            BottomTabs.builtin(Surface.HOME),
            investment.copy(reportPath = "extension/FavaDashboards/?dashboard=_investments-&period=all"),
            BottomTabs.builtin(Surface.MORE),
        )
        val decoded = BottomTabs.decode(BottomTabs.encode(tabs))
        assertEquals(tabs, decoded)
        assertNull(BottomTabs.decode(""))
    }

    @Test fun moveToCanDragATabAcrossTheBarButNeverPastMore() {
        val moved = BottomTabs.moveTo(BottomTabs.DEFAULT, BottomTabs.builtin(Surface.HOME).id, 3)
        assertEquals(
            listOf(Surface.JOURNAL, Surface.BALANCES, Surface.REPORTS, Surface.HOME, Surface.MORE),
            moved.map { it.builtin },
        )
        val clamped = BottomTabs.moveTo(BottomTabs.DEFAULT, BottomTabs.builtin(Surface.HOME).id, 99)
        assertEquals(moved, clamped)
        val more = BottomTabs.builtin(Surface.MORE).id
        assertEquals(BottomTabs.DEFAULT, BottomTabs.moveTo(BottomTabs.DEFAULT, more, 0))
    }

    @Test fun commonIconsKeepTheirKeysAndUnknownKeysFallBack() {
        val commonKeys = listOf(
            "home", "favorite", "calendar_month", "account_balance", "credit_card",
            "receipt_long", "category", "shopping_cart", "restaurant", "directions_car",
            "flight", "medical_services", "fitness_center", "notifications",
        )
        for (key in commonKeys) assertEquals(key, TabIcon.fromKey(key).key)
        assertEquals(TabIcon.BAR_CHART, TabIcon.fromKey("not_a_real_icon"))
        val health = investment.copy(iconKey = TabIcon.FAVORITE.key, label = "健康")
        val decoded = BottomTabs.decode(BottomTabs.encode(listOf(health, BottomTabs.builtin(Surface.MORE))))
        assertEquals("favorite", decoded!!.first().iconKey)
        assertEquals("健康", decoded.first().label)
    }

    @Test fun replaceUpdatesCustomLabelAndPathButKeepsItsId() {
        val tabs = BottomTabs.add(
            BottomTabs.remove(BottomTabs.DEFAULT, BottomTabs.builtin(Surface.BALANCES).id),
            investment,
        )!!
        val renamed = investment.copy(label = "资产配置", iconKey = TabIcon.PIE_CHART.key)
        val updated = BottomTabs.replace(tabs, renamed)
        assertEquals(renamed, updated.first { it.id == investment.id })
        assertEquals(5, updated.size)
    }
}