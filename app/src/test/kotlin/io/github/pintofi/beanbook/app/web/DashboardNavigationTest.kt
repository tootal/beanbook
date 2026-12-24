package io.github.pintofi.beanbook.app.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.material3.lightColorScheme
import io.github.pintofi.beanbook.app.ui.theme.LedgerColours

class DashboardNavigationTest {
    private val overview =
        "http://127.0.0.1:5000/%E5%A4%A7%E8%81%AA%E6%98%8E%E5%A4%B4%E5%A4%B4%E7%9A%84%E8%B4%A6%E6%9C%AC/extension/FavaDashboards/?dashboard=_overview-"
    private val investments =
        "http://127.0.0.1:5000/%E5%A4%A7%E8%81%AA%E6%98%8E%E5%A4%B4%E5%A4%B4%E7%9A%84%E8%B4%A6%E6%9C%AC/extension/FavaDashboards/?dashboard=_investments-"

    @Test
    fun `two dashboards of one ledger share a document and switch in page`() {
        assertTrue(DashboardNavigation.canSwitchInPage(overview, investments))
        assertTrue(
            DashboardNavigation.canSwitchInPage(
                "$overview&time=2026-01-01",
                investments.replace("?dashboard", "?time=2026-01-01&dashboard"),
            ),
        )
    }

    @Test
    fun `different ledgers are different documents`() {
        val other =
            "http://127.0.0.1:5000/other/extension/FavaDashboards/?dashboard=_investments-"
        assertFalse(DashboardNavigation.canSwitchInPage(overview, other))
        assertFalse(
            DashboardNavigation.documentKey(overview) == DashboardNavigation.documentKey(other),
        )
    }

    @Test
    fun `standard reports and missing dashboard ids are not in page dashboard switches`() {
        val report = "http://127.0.0.1:5000/%E5%A4%A7%E8%81%AA%E6%98%8E%E5%A4%B4%E5%A4%B4%E7%9A%84%E8%B4%A6%E6%9C%AC/income_statement/"
        val dashboardRoot =
            "http://127.0.0.1:5000/%E5%A4%A7%E8%81%AA%E6%98%8E%E5%A4%B4%E5%A4%B4%E7%9A%84%E8%B4%A6%E6%9C%AC/extension/FavaDashboards/"
        assertFalse(DashboardNavigation.canSwitchInPage(overview, report))
        assertFalse(DashboardNavigation.canSwitchInPage(report, overview))
        assertFalse(DashboardNavigation.canSwitchInPage(dashboardRoot, overview))
        assertFalse(DashboardNavigation.canSwitchInPage(overview, dashboardRoot))
        assertNull(DashboardNavigation.documentKey(report))
        assertTrue(DashboardNavigation.documentKey(dashboardRoot) != null)
    }

    @Test
    fun `encoded and decoded ledger paths are the same document`() {
        val decodedOverview =
            "http://127.0.0.1:5000/大聪明头头的账本/extension/FavaDashboards/?dashboard=_overview-"
        val decodedInvestments =
            "http://127.0.0.1:5000/大聪明头头的账本/extension/FavaDashboards/?dashboard=_investments-"
        assertTrue(DashboardNavigation.canSwitchInPage(overview, decodedInvestments))
        assertTrue(DashboardNavigation.canSwitchInPage(decodedOverview, investments))
        assertTrue(DashboardNavigation.canSwitchInPage(decodedOverview, decodedInvestments))
    }

    @Test
    fun `encoded and decoded urls to the same dashboard are the same destination`() {
        val decodedOverview =
            "http://127.0.0.1:5000/大聪明头头的账本/extension/FavaDashboards/?dashboard=_overview-"
        val encodedChineseDashboard =
            "http://127.0.0.1:5000/ledger/extension/FavaDashboards/?dashboard=%E6%97%85%E6%B8%B8"
        val decodedChineseDashboard =
            "http://127.0.0.1:5000/ledger/extension/FavaDashboards?dashboard=旅游"
        assertTrue(DashboardNavigation.sameDestination(overview, decodedOverview))
        assertTrue(
            DashboardNavigation.sameDestination(encodedChineseDashboard, decodedChineseDashboard),
        )
        assertFalse(DashboardNavigation.sameDestination(overview, investments))
        assertTrue(DashboardNavigation.sameDestination("http://127.0.0.1:5000/a/", "http://127.0.0.1:5000/a"))
    }

    @Test
    fun `trailing slash and query order do not split the document`() {
        val withoutSlash =
            "http://127.0.0.1:5000/ledger/extension/FavaDashboards?time=2026&dashboard=_overview-"
        val withSlash =
            "http://127.0.0.1:5000/ledger/extension/FavaDashboards/?dashboard=_investments-"
        assertTrue(DashboardNavigation.canSwitchInPage(withoutSlash, withSlash))
    }

    @Test
    fun `in page script updates history and notifies the router`() {
        val script = FavaTheme.navigateInPage(investments)
        assertTrue(script.contains("history.pushState"))
        assertTrue(script.contains("popstate"))
        assertTrue(script.contains("dashboard=_investments-"))
        assertTrue("in-page switch should use the scroll-aware navigator", script.contains("__bcaNavigateInPage"))
    }

    @Test
    fun `dashboard id is decoded for tab sync`() {
        assertEquals("_overview-", DashboardNavigation.dashboardId(overview))
        assertEquals("旅游", DashboardNavigation.dashboardId(
            "http://127.0.0.1:5000/ledger/extension/FavaDashboards/?dashboard=%E6%97%85%E6%B8%B8",
        ))
        assertNull(DashboardNavigation.dashboardId("http://127.0.0.1:5000/ledger/income_statement/"))
    }

    @Test
    fun `theme script remembers scroll per dashboard and animates tab switches`() {
        val script = FavaTheme.script(
            lightColorScheme(),
            dark = false,
            ledger = LedgerColours.Light,
        )
        assertTrue(script.contains("__bcaDashboardKey"))
        assertTrue(script.contains("__bcaScrollPositions"))
        assertTrue(script.contains("__bcaRestoreScroll"))
        assertTrue(script.contains("__bcaNavigateInPage"))
        assertTrue(script.contains("bcaTabInForward"))
        assertTrue(script.contains("bcaTabInBack"))
        assertTrue(script.contains("prefers-reduced-motion"))
        assertTrue("dashboard viewport must not pan horizontally during a swipe", script.contains("overflow-x:clip"))
        assertFalse("do not use View Transitions: rapid swipes abort it and its snapshot can desync the tab bar from the page", script.contains("startViewTransition"))
        assertFalse(script.contains("::view-transition"))
        assertFalse("tab enter must not fade the whole page into a pale skeleton", script.contains("opacity:.25"))
    }

    @Test
    fun `swipe script follows the finger and ignores vertical drags`() {
        val script = FavaTheme.tabSwipeScript(listOf(overview, investments))
        assertTrue(script.contains("__bcaTabUrls"))
        assertTrue(script.contains("dashboard=_overview-"))
        assertTrue(script.contains("dashboard=_investments-"))
        assertTrue(script.contains("touchstart"))
        assertTrue(script.contains("touchmove"))
        assertTrue(script.contains("passive: false"))
        assertTrue(script.contains("preventDefault"))
        assertTrue(script.contains("Math.abs(rawDy) > Math.abs(rawDx)"))
        assertTrue(script.contains("__bcaNavigateInPage"))
        assertTrue("the dragging dashboard should track the finger", script.contains("translate3d("))
        assertTrue(script.contains("style.transform"))
        assertTrue(script.contains("touchcancel"))
        assertTrue("a quick short swipe should still switch tabs", script.contains("v >= 0.32"))
        assertTrue("swipe navigation should leave a timing/diagnostic marker", script.contains("tab-swipe"))
        assertTrue("dead-zone slop is subtracted without discarding motion", script.contains("dragStartX = startX +"))
        assertTrue("release velocity uses recent samples instead of the whole gesture", script.contains("recentVelocity"))
        assertTrue("navigation is called with the target and direction only", script.contains("__bcaNavigateInPage(target, dir)"))
    }

    @Test
    fun `garbage urls are ignored`() {
        assertNull(DashboardNavigation.documentKey("not a url"))
        assertFalse(DashboardNavigation.canSwitchInPage(null, investments))
        assertFalse(DashboardNavigation.canSwitchInPage(overview, ""))
    }

    @Test
    fun `timing labels keep only the dashboard id or page name`() {
        assertEquals("dashboard=_overview-", timingPageLabel(overview))
        assertEquals(
            "income_statement",
            timingPageLabel("http://127.0.0.1:5000/%E8%B4%A6%E6%9C%AC/income_statement/?time=2026"),
        )
        assertEquals("dashboard", timingPageLabel(overview.substringBefore("?")))
        assertEquals("(none)", timingPageLabel(null))
    }

    @Test
    fun `probe boolean accepts raw and quoted json answers`() {
        assertEquals(true, probeBoolean("true"))
        assertEquals(false, probeBoolean("false"))
        assertEquals(false, probeBoolean("\"false\""))
        assertNull(probeBoolean("null"))
        assertNull(probeBoolean(null))
    }

    @Test
    fun `dashboard page detection includes extension documents only`() {
        assertTrue(isDashboardPage(overview))
        assertTrue(isDashboardPage(overview.substringBefore("?")))
        assertFalse(
            isDashboardPage("http://127.0.0.1:5000/ledger/income_statement/"),
        )
    }

    @Test
    fun `only beanbook timing console lines are relayed`() {
        assertNull(timingConsolePayload("some ordinary console line"))
        assertNull(timingConsolePayload("BeanbookTiming   "))
        assertEquals(
            """{"kind":"dashboard-config","mode":"precompiled"}""",
            timingConsolePayload("""BeanbookTiming {"kind":"dashboard-config","mode":"precompiled"}"""),
        )
    }
}