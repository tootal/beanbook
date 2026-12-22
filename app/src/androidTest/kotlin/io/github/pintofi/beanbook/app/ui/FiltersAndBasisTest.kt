package io.github.pintofi.beanbook.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import io.github.pintofi.beanbook.core.domain.ViewRequest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.pintofi.beanbook.core.domain.AccountBalance
import io.github.pintofi.beanbook.core.domain.Amount
import io.github.pintofi.beanbook.core.domain.Cost
import io.github.pintofi.beanbook.core.domain.JournalEntry
import io.github.pintofi.beanbook.core.domain.JournalPosting
import io.github.pintofi.beanbook.core.domain.LedgerSnapshot
import io.github.pintofi.beanbook.core.domain.PriceRate
import io.github.pintofi.beanbook.core.domain.Valuation
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Home, Journal and Balances share the same filters and the same choice of basis. */
@RunWith(AndroidJUnit4::class)
class FiltersAndBasisTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun usd(n: String) = Amount(BigDecimal(n), "USD")

    private val ledger = LedgerSnapshot(
        title = "Brokerage",
        operatingCurrencies = listOf("USD"),
        entryCount = 1,
        entryCounts = mapOf("Transaction" to 1),
        accounts = listOf(AccountBalance("Assets:Broker", listOf(Amount(BigDecimal("10"), "AAPL")))),
        journal = listOf(
            JournalEntry(
                date = "2026-03-01", flag = "*", payee = "Broker", narration = "Buy shares",
                tags = emptyList(), links = emptyList(),
                postings = listOf(
                    JournalPosting(
                        "Assets:Broker", Amount(BigDecimal("10"), "AAPL"),
                        cost = Cost(usd("100"), null, null),
                    ),
                    JournalPosting("Assets:Cash", usd("-1000")),
                ),
                file = "main.beancount", line = 3,
            ),
        ),
        errors = emptyList(), includedFiles = emptyList(), loadMillis = 0,
        rates = listOf(PriceRate("AAPL", "USD", BigDecimal("150"))),
    )

    private fun chooseBasis(basis: Valuation) {
        ValuationPreference(InstrumentationRegistry.getInstrumentation().targetContext).write(basis)
    }

    @Test fun theJournalShowsItsAmountsOnTheChosenBasis() {
        renderWithTopBar(LedgerFilterState()) { modifier -> JournalScreen(ledger, modifier) }

        openFilters()
        compose.onNodeWithContentDescription("Show figures Units").performScrollTo().performClick()
        done()
        compose.onNodeWithText("10 AAPL", substring = true).assertIsDisplayed()

        openFilters()
        compose.onNodeWithContentDescription("Show figures At cost").performScrollTo().performClick()
        done()
        compose.onNodeWithText("1000", substring = true).assertIsDisplayed()

        openFilters()
        compose.onNodeWithContentDescription("Show figures Market value").performScrollTo().performClick()
        done()
        // 10 AAPL at 150 USD; the units stay beneath it.
        compose.onNodeWithText("1500", substring = true).assertIsDisplayed()
        compose.onNodeWithText("10 AAPL", substring = true).assertIsDisplayed()
    }

    @Test fun theChoiceIsTheSameOneHomeAndBalancesUse() {
        chooseBasis(Valuation.COST)
        renderWithTopBar(LedgerFilterState()) { modifier -> JournalScreen(ledger, modifier) }
        compose.onNodeWithText("1000", substring = true).assertIsDisplayed()
        // Changing it here is changing it for the app.
        openFilters()
        compose.onNodeWithContentDescription("Show figures Units").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(
            Valuation.UNITS,
            ValuationPreference(InstrumentationRegistry.getInstrumentation().targetContext).read(),
        )
        done()
        chooseBasis(Valuation.VALUE)
    }

    private val filtersButton = "Filters: period, text, tags, amount and account"

    private fun openFilters() {
        compose.onNodeWithContentDescription(filtersButton).performClick()
        compose.waitForIdle()
    }

    private fun done() {
        compose.onNodeWithText("Done").performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun renderWithTopBar(
        shared: LedgerFilterState,
        screen: @Composable (Modifier) -> Unit,
    ) {
        compose.setContent {
            CompositionLocalProvider(LocalLedgerFilter provides shared) {
                MaterialTheme {
                    Column {
                        io.github.pintofi.beanbook.app.LedgerTopBar(
                            projectName = "Brokerage",
                            health = null,
                            sectionTitle = null,
                            onBack = {},
                            onSwitchProject = {},
                            onOpenFilters = { shared.sheetOpen = true },
                        )
                        screen(Modifier.weight(1f))
                    }
                }
            }
        }
    }

    @Test fun theJournalOpensTheFiltersSheetFromTheTopBar() {
        renderWithTopBar(LedgerFilterState()) { modifier -> JournalScreen(ledger, modifier) }
        compose.onAllNodesWithContentDescription(filtersButton).assertCountEquals(1)
        compose.onAllNodesWithContentDescription("Show figures Units").assertCountEquals(0)
        openFilters()
        compose.onNodeWithText("Period").assertIsDisplayed()
        compose.onNodeWithContentDescription("Show figures Units").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Filter by period").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Filter by text").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Filter by tags or links").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Filter by amount").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Filter by account").performScrollTo().assertIsDisplayed()
    }

    @Test fun balancesOpensTheFiltersSheetFromTheTopBar() {
        renderWithTopBar(LedgerFilterState()) { modifier -> BalancesScreen(ledger, modifier) }
        compose.onAllNodesWithContentDescription(filtersButton).assertCountEquals(1)
        compose.onAllNodesWithContentDescription("Show figures Units").assertCountEquals(0)
        openFilters()
        compose.onNodeWithText("Period").assertIsDisplayed()
        compose.onNodeWithContentDescription("Show figures Units").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Filter by account").performScrollTo().assertIsDisplayed()
    }

    @Test fun homeOpensTheFiltersSheetFromTheTopBar() {
        renderWithTopBar(LedgerFilterState()) { modifier ->
            HomeScreen(
                ledger = ledger,
                hideAmounts = false,
                modifier = modifier,
            )
        }
        compose.onAllNodesWithContentDescription("Show figures Units").assertCountEquals(0)
        openFilters()
        compose.onNodeWithText("Period").assertIsDisplayed()
        compose.onNodeWithContentDescription("Show figures Units").performScrollTo().assertIsDisplayed()
    }

    @Test fun aPeriodIsSaidAndCanBeCleared() {
        val shared = LedgerFilterState().apply { setView(ViewRequest(time = "2026-03")) }
        compose.setContent {
            CompositionLocalProvider(LocalLedgerFilter provides shared) { MaterialTheme { JournalScreen(ledger) } }
        }
        compose.onNodeWithText("Time: 2026-03").assertIsDisplayed()
        compose.onNodeWithContentDescription("Remove the period 2026-03").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Time: 2026-03").assertDoesNotExist()
    }
}
