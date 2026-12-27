package io.github.pintofi.beanbook.app.web

import androidx.compose.material3.lightColorScheme
import io.github.pintofi.beanbook.app.ui.theme.LedgerColours
import org.junit.Assert.assertTrue
import org.junit.Test

class FavaFilterSheetTest {
    private val script = FavaTheme.script(
        lightColorScheme(),
        dark = false,
        ledger = LedgerColours.Light,
    )

    @Test
    fun `trades time-range pill is hidden in the app chrome`() {
        assertTrue(
            script.contains(
                "html.bca-reports-chrome [data-trades-time-range]{display:none!important;}",
            ),
        )
    }

    @Test
    fun `filter sheet shows the trades time range as the time field hint`() {
        assertTrue(script.contains("function timeField(form)"))
        assertTrue(script.contains("function tradesTimeRange()"))
        assertTrue(script.contains("function applyTimeHint(host)"))
        assertTrue(script.contains("function watchTimeHint()"))
        assertTrue(script.contains("document.querySelector('[data-trades-time-range]')"))
        assertTrue(script.contains("input.setAttribute('data-bca-placeholder'"))
        assertTrue(script.contains("input.setAttribute('placeholder', next)"))
        assertTrue(script.contains("MutationObserver"))
        assertTrue(script.contains("stopTimeHintWatch();"))
        assertTrue(script.contains("restoreTimeHint(form);"))
    }

    @Test
    fun `field label keeps its original placeholder after the hint replaces it`() {
        assertTrue(script.contains("input.getAttribute('data-bca-placeholder') ||"))
        assertTrue(script.contains("input.getAttribute('placeholder') || '';"))
        assertTrue(script.contains("placeholder.split(/[（(]/)"))
    }
}