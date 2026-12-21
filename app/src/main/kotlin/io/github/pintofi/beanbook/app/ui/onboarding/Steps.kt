package io.github.pintofi.beanbook.app.ui.onboarding

import io.github.pintofi.beanbook.app.R

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.pintofi.beanbook.app.onboarding.AccountChoice
import io.github.pintofi.beanbook.app.onboarding.Creation
import io.github.pintofi.beanbook.app.onboarding.LedgerFacts
import io.github.pintofi.beanbook.app.onboarding.SetupDraft
import io.github.pintofi.beanbook.app.ui.AmountField
import io.github.pintofi.beanbook.app.ui.DateField
import io.github.pintofi.beanbook.app.ui.FolioBody
import io.github.pintofi.beanbook.app.ui.FolioCheckRow
import io.github.pintofi.beanbook.app.ui.FolioGroup
import io.github.pintofi.beanbook.app.ui.FolioHeading
import io.github.pintofi.beanbook.app.ui.FolioNote
import io.github.pintofi.beanbook.app.ui.FolioRow
import io.github.pintofi.beanbook.app.ui.FolioSwitchRow
import io.github.pintofi.beanbook.app.ui.Highlight
import io.github.pintofi.beanbook.app.ui.LedgerHairline
import io.github.pintofi.beanbook.app.ui.RuledColumn
import io.github.pintofi.beanbook.app.ui.WorkingBanner
import io.github.pintofi.beanbook.app.ui.NumberField
import io.github.pintofi.beanbook.app.ui.StatusLine
import io.github.pintofi.beanbook.app.ui.SquircleCheckbox
import io.github.pintofi.beanbook.app.ui.SuggestingField
import io.github.pintofi.beanbook.app.ui.parseTypedAmount
import io.github.pintofi.beanbook.app.ui.describeHere
import io.github.pintofi.beanbook.app.ui.unreadableAmountMessage
import io.github.pintofi.beanbook.app.ui.theme.Measure
import io.github.pintofi.beanbook.app.ui.theme.ThemeChoice
import io.github.pintofi.beanbook.core.domain.AccountName
import io.github.pintofi.beanbook.core.domain.CommodityName
import io.github.pintofi.beanbook.core.domain.LedgerBlueprint
import java.util.Currency
import java.util.Locale

private typealias Update = ((SetupDraft) -> SetupDraft) -> Unit

/** Currencies some country uses today; the full list also holds ADP, AFA and other retired codes. */
private val currencyCodes: List<String> by lazy {
    Locale.getAvailableLocales()
        .mapNotNull { runCatching { Currency.getInstance(it)?.currencyCode }.getOrNull() }
        .distinct().sorted()
}

/** The pages a report can open on; the words are looked up when they are shown. */
private val PAGES = listOf(null, "balance_sheet/", "income_statement/", "journal/")

@Composable
private fun pageLabel(path: String?): String = when (path) {
    null -> stringResource(R.string.setup_page_fava_default)
    "balance_sheet/" -> stringResource(R.string.report_balance_sheet)
    "income_statement/" -> stringResource(R.string.report_income_statement)
    else -> stringResource(R.string.report_journal)
}

/** What a check is called on the Basics step; the rules themselves live in core-domain. */
@Composable
private fun checkLabel(check: LedgerBlueprint.Check): String = when (check) {
    LedgerBlueprint.Check.CHECK_COMMODITY -> stringResource(R.string.setup_check_check_commodity)
    LedgerBlueprint.Check.LEAFONLY -> stringResource(R.string.setup_check_leafonly)
    LedgerBlueprint.Check.UNIQUE_PRICES -> stringResource(R.string.setup_check_unique_prices)
    LedgerBlueprint.Check.SELLGAINS -> stringResource(R.string.setup_check_sellgains)
    LedgerBlueprint.Check.NOUNUSED -> stringResource(R.string.setup_check_nounused)
}

/** What a theme choice is called on the Get set step. */
@Composable
private fun themeLabel(choice: ThemeChoice): String = when (choice) {
    ThemeChoice.SYSTEM -> stringResource(R.string.theme_system)
    ThemeChoice.LIGHT -> stringResource(R.string.theme_light)
    ThemeChoice.DARK -> stringResource(R.string.theme_dark)
    ThemeChoice.BLACK -> stringResource(R.string.theme_black)
}

@Composable
internal fun BasicsStep(draft: SetupDraft, update: Update) {
    var extra by rememberSaveable { mutableStateOf("") }
    var fine by rememberSaveable { mutableStateOf(false) }
    val locale = androidx.compose.ui.platform.LocalLocale.current.platformLocale
    val named = Currency.getAvailableCurrencies().firstOrNull { it.currencyCode == draft.mainCurrency }

    FolioHeading(stringResource(R.string.setup_your_ledger))
    FolioGroup {
        item {
            FolioBody {
                OutlinedTextField(
                    value = draft.name,
                    onValueChange = { v -> update { it.copy(name = v) } },
                    label = { Text(stringResource(R.string.ledger_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                SuggestingField(
                    value = draft.mainCurrency,
                    onValueChange = { v -> update { it.copy(mainCurrency = v.uppercase(Locale.ROOT)) } },
                    label = stringResource(R.string.main_currency),
                    suggestions = currencyCodes,
                )
                val mainBad = draft.mainCurrency.isNotBlank() && !CommodityName.isValid(draft.mainCurrency.trim())
                Hint(
                    if (mainBad) {
                        stringResource(R.string.setup_currency_rule, draft.mainCurrency.trim())
                    } else if (named != null) {
                        stringResource(R.string.setup_main_currency_named, named.getDisplayName(locale))
                    } else {
                        stringResource(R.string.setup_main_currency_hint)
                    },
                    isError = mainBad,
                )
            }
        }
        item {
            FolioBody {
                SuggestingField(
                    value = extra,
                    onValueChange = { extra = it.uppercase(Locale.ROOT) },
                    label = stringResource(R.string.other_currencies),
                    suggestions = currencyCodes - draft.currencies.toSet(),
                )
                val extraBad = extra.isNotBlank() && !CommodityName.isValid(extra.trim())
                Hint(
                    if (extraBad) {
                        stringResource(R.string.setup_currency_rule, extra.trim())
                    } else {
                        stringResource(R.string.setup_other_currencies_hint)
                    },
                    isError = extraBad,
                )
                OutlinedButton(
                    onClick = {
                        val code = extra.trim()
                        if (CommodityName.isValid(code) && code !in draft.currencies) {
                            update { it.copy(otherCurrencies = it.otherCurrencies + code) }
                        }
                        extra = ""
                    },
                    enabled = CommodityName.isValid(extra.trim()),
                ) { Text(stringResource(R.string.add_currency)) }
                if (draft.otherCurrencies.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        draft.otherCurrencies.forEach { code ->
                            InputChip(
                                selected = true,
                                onClick = {
                                    update {
                                        it.copy(
                                            otherCurrencies = it.otherCurrencies - code,
                                            reportIn = it.reportIn - code,
                                        )
                                    }
                                },
                                label = { Text("$code  ✕") },
                            )
                        }
                    }
                }
            }
        }
    }

    FolioHeading(stringResource(R.string.setup_dates))
    FolioGroup {
        item {
            FolioBody {
                DateField(
                    value = draft.start,
                    onValueChange = { v -> update { it.copy(start = v) } },
                    label = stringResource(R.string.books_begin_on),
                    modifier = Modifier.fillMaxWidth(),
                )
                Hint(stringResource(R.string.setup_dates_hint))
            }
        }
    }

    FolioGroup {
        item {
            FolioRow(
                title = if (fine) {
                    stringResource(R.string.setup_hide_fine_tuning)
                } else {
                    stringResource(R.string.setup_fine_tune)
                },
                detail = stringResource(R.string.setup_fine_tune_detail),
                icon = androidx.compose.material.icons.Icons.Outlined.Tune,
                onClick = { fine = !fine },
            )
        }
    }
    if (!fine) return

    FolioHeading(stringResource(R.string.setup_decimal_places))
    FolioGroup {
        item {
            FolioBody {
                draft.currencies.forEach { code ->
                    NumberField(
                        value = draft.places[code] ?: SetupDraft.usualPlaces(code),
                        onValueChange = { n -> update { it.copy(places = it.places + (code to n)) } },
                        range = 0..8,
                        label = stringResource(R.string.setup_decimal_places_for, code),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Hint(stringResource(R.string.setup_decimal_places_hint))
            }
        }
    }

    FolioHeading(stringResource(R.string.setup_booking_method))
    FolioGroup {
        item {
            FolioBody {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("STRICT", "FIFO", "LIFO", "HIFO", "STRICT_WITH_SIZE").forEach { method ->
                        FilterChip(
                            selected = draft.booking == method,
                            onClick = { update { it.copy(booking = method) } },
                            label = { Text(method) },
                        )
                    }
                }
                Hint(stringResource(R.string.setup_booking_hint))
            }
        }
    }

    FolioHeading(stringResource(R.string.setup_financial_year))
    FolioGroup {
        item {
            FolioBody {
                OutlinedTextField(
                    value = draft.fiscalYearEnd.orEmpty(),
                    onValueChange = { v -> update { it.copy(fiscalYearEnd = v.trim().ifEmpty { null }) } },
                    label = { Text(stringResource(R.string.financial_year_ends_mm_dd)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Hint(
                    if (draft.fiscalYearEndReadable) {
                        stringResource(R.string.setup_fiscal_year_empty_hint)
                    } else {
                        stringResource(R.string.setup_fiscal_year_bad, draft.fiscalYearEnd.orEmpty())
                    },
                    isError = !draft.fiscalYearEndReadable,
                )
            }
        }
    }

    FolioHeading(stringResource(R.string.setup_reports_open_on))
    FolioGroup {
        item {
            FolioBody {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PAGES.forEach { path ->
                        FilterChip(
                            selected = draft.reportsOpenOn == path,
                            onClick = { update { it.copy(reportsOpenOn = path) } },
                            label = { Text(pageLabel(path)) },
                        )
                    }
                }
            }
        }
    }

    if (draft.otherCurrencies.isNotEmpty()) {
        FolioHeading(stringResource(R.string.setup_also_total_reports_in))
        FolioGroup {
            draft.otherCurrencies.forEach { code ->
                item {
                    FolioSwitchRow(
                        title = code,
                        checked = draft.reportIn.contains(code),
                        onCheckedChange = { on ->
                            update { it.copy(reportIn = if (on) it.reportIn + code else it.reportIn - code) }
                        },
                    )
                }
            }
        }
    }

    FolioHeading(stringResource(R.string.setup_checks))
    FolioGroup {
        LedgerBlueprint.Check.entries.forEach { check ->
            item {
                FolioSwitchRow(
                    title = checkLabel(check),
                    checked = check in draft.checks,
                    onCheckedChange = { on ->
                        update { it.copy(checks = if (on) it.checks + check else it.checks - check) }
                    },
                )
            }
        }
    }
    FolioNote(stringResource(R.string.setup_checks_note))
}

@Composable
internal fun AccountsStep(draft: SetupDraft, update: Update) {
    FolioNote(stringResource(R.string.setup_pick_accounts_note))
    FolioGroup {
        item {
            FolioSwitchRow(
                title = stringResource(R.string.setup_every_account_uses, draft.mainCurrency),
                checked = draft.everyAccountUsesMain,
                onCheckedChange = { on -> update { it.copy(everyAccountUsesMain = on) } },
                detail = if (draft.everyAccountUsesMain) {
                    stringResource(R.string.setup_every_account_uses_on)
                } else {
                    stringResource(R.string.setup_every_account_uses_off)
                },
            )
        }
    }
    listOf("Assets", "Liabilities", "Income", "Expenses", "Equity").forEach { root ->
        val rows = draft.accounts.filter { it.name.substringBefore(':') == root }
        if (rows.isEmpty()) return@forEach
        FolioHeading(root)
        FolioGroup {
            rows.forEach { choice ->
                item { AccountChoiceRow(choice, draft.everyAccountUsesMain, update) }
            }
        }
    }
    FolioHeading(stringResource(R.string.add_account))
    FolioGroup { item { FolioBody { AddAccount(draft, update) } } }
    FolioNote(
        stringResource(R.string.custom_account_note),
    )
    if (!draft.accounts.any { it.on && it.name.startsWith("Assets:") }) {
        FolioNote(stringResource(R.string.setup_need_assets_note))
    }
}

/** One account of the setup as a row of a folio: a checkbox and its name, and its currencies when asked for. */
@Composable
private fun AccountChoiceRow(choice: AccountChoice, everyAccountUsesMain: Boolean, update: Update) {
    val removeCd = stringResource(R.string.setup_remove_account_cd, choice.name)
    FolioCheckRow(
        title = choice.name,
        checked = choice.on || choice.locked,
        onCheckedChange = { on ->
            update { d ->
                val flipped = d.accounts.map { if (it.name == choice.name) it.copy(on = on) else it }
                d.copy(accounts = flipped)
            }
        },
        enabled = !choice.locked,
        detail = if (choice.locked) stringResource(R.string.setup_account_locked_detail) else null,
        // Only an account the person added can be taken out again; the starter list is switched off instead.
        trailing = if (choice.user) {
            {
                androidx.compose.material3.IconButton(
                    onClick = {
                        update { d ->
                            d.copy(
                                accounts = d.accounts.filter { it.name != choice.name },
                                opening = d.opening - choice.name,
                            )
                        }
                    },
                    modifier = Modifier.semantics { contentDescription = removeCd },
                ) {
                    androidx.compose.material3.Icon(
                        androidx.compose.material.icons.Icons.Outlined.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            null
        },
        below = {
            if (!everyAccountUsesMain && !choice.locked && choice.on) {
                OutlinedTextField(
                    value = choice.currencies,
                    onValueChange = { v ->
                        update { d ->
                            d.copy(
                                accounts = d.accounts.map {
                                    if (it.name == choice.name) it.copy(currencies = v) else it
                                },
                            )
                        }
                    },
                    label = { Text(stringResource(R.string.setup_currencies_for, choice.name.substringAfterLast(':'))) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Measure.indent)
                        .padding(bottom = Measure.gap),
                )
            }
        },
    )
}

@Composable
private fun AddAccount(draft: SetupDraft, update: Update) {
    var root by rememberSaveable { mutableStateOf("Assets") }
    var typed by rememberSaveable { mutableStateOf("") }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Assets", "Liabilities", "Income", "Expenses", "Equity").forEach {
            FilterChip(selected = root == it, onClick = { root = it }, label = { Text(it) })
        }
    }
    OutlinedTextField(
        value = typed,
        onValueChange = { typed = it },
        label = { Text(stringResource(R.string.setup_name_under, root)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    val tidy = AccountName.normalise(typed)
    val full = "$root:$tidy"
    val problems = if (typed.isBlank()) emptyList()
    else AccountName.problems(full, existing = draft.accounts.map { it.name }).map { it.describeHere() }
    if (typed.isNotBlank()) {
        Hint(problems.firstOrNull() ?: stringResource(R.string.setup_will_be_added_as, full), isError = problems.isNotEmpty())
    }
    OutlinedButton(
        onClick = {
            update { it.copy(accounts = it.accounts + AccountChoice(full, on = true, user = true)) }
            typed = ""
        },
        enabled = typed.isNotBlank() && problems.isEmpty(),
    ) { Text(stringResource(R.string.add_account)) }
}

@Composable
internal fun GetSetStep(
    draft: SetupDraft,
    update: Update,
    themeChoice: ThemeChoice,
    actions: SetupActions,
    notificationsGranted: Boolean,
) {
    val balanceable = draft.accounts.filter {
        it.on && (it.name.startsWith("Assets:") || it.name.startsWith("Liabilities:"))
    }
    FolioHeading(stringResource(R.string.setup_first_day_heading))
    FolioGroup {
        item {
            FolioBody {
                balanceable.forEach { choice ->
                    val typed = draft.opening[choice.name].orEmpty()
                    AmountField(
                        value = typed,
                        onValueChange = { v -> update { it.copy(opening = it.opening + (choice.name to v)) } },
                        label = choice.name,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (typed.isNotBlank() && parseTypedAmount(typed) == null) {
                        Hint(unreadableAmountMessage(typed), isError = true)
                    }
                }
            }
        }
    }
    FolioNote(stringResource(R.string.setup_opening_note))

    FolioHeading(stringResource(R.string.setup_appearance))
    FolioGroup {
        item {
            FolioBody {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeChoice.entries.forEach {
                        FilterChip(
                            selected = themeChoice == it,
                            onClick = { actions.onThemeChoice(it) },
                            label = { Text(themeLabel(it)) },
                        )
                    }
                }
            }
        }
    }

    FolioHeading(stringResource(R.string.setup_notifications))
    FolioGroup {
        item {
            // Greyed and saying so once the permission is given, so there is nothing left to press.
            FolioRow(
                title = if (notificationsGranted) {
                    stringResource(R.string.setup_notifications_granted)
                } else {
                    stringResource(R.string.setup_allow_notifications)
                },
                detail = stringResource(R.string.setup_notifications_detail),
                icon = androidx.compose.material.icons.Icons.Outlined.Notifications,
                onClick = actions.onAskNotifications,
                enabled = !notificationsGranted,
            )
        }
    }

    FolioHeading(stringResource(R.string.setup_copy_in_folder))
    FolioGroup {
        item {
            FolioRow(
                title = if (draft.mirrorFolder == null) {
                    stringResource(R.string.setup_choose_folder)
                } else {
                    stringResource(R.string.setup_change_folder)
                },
                detail = if (draft.mirrorFolder == null) {
                    stringResource(R.string.setup_mirror_detail_none)
                } else {
                    stringResource(R.string.setup_mirror_detail_chosen)
                },
                icon = androidx.compose.material.icons.Icons.Outlined.Folder,
                onClick = actions.onPickMirrorFolder,
                opens = true,
            )
        }
    }
}

@Composable
internal fun FinishPage(
    creation: Creation,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onDefaults: () -> Unit,
    onFinish: (String, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        when (creation) {
            is Creation.Idle, is Creation.Working -> {
                Text(stringResource(R.string.making_your_ledger), style = MaterialTheme.typography.headlineSmall)
                StatusLine((creation as? Creation.Working)?.what ?: stringResource(R.string.setup_starting))
            }
            is Creation.Done -> {
                Text(stringResource(R.string.your_ledger_is_ready), style = MaterialTheme.typography.headlineSmall)
                RuledColumn {
                    Highlight(
                        if (creation.imported) {
                            stringResource(R.string.setup_copied_as_they_are)
                        } else {
                            stringResource(R.string.setup_your_new_ledger)
                        },
                        creation.summary,
                    )
                    if (creation.facts != null || creation.factsPending) LedgerHairline()
                    when {
                        creation.facts != null ->
                            Highlight(
                                stringResource(R.string.setup_what_beancount_found),
                                factsLine(creation.facts, creation.imported),
                            )
                        creation.factsPending -> WorkingBanner(stringResource(R.string.setup_having_beancount_read))
                    }
                }
                Button(onClick = { onFinish(creation.projectId, true) }, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        if (creation.imported) {
                            stringResource(R.string.setup_add_an_entry)
                        } else {
                            stringResource(R.string.setup_add_your_first_entry)
                        },
                    )
                }
                OutlinedButton(onClick = { onFinish(creation.projectId, false) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.go_to_home))
                }
            }
            is Creation.Failed -> {
                Text(stringResource(R.string.that_did_not_work), style = MaterialTheme.typography.headlineSmall)
                Text(creation.message, style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.nothing_was_kept_your_answers_are_still),
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text(
                    stringResource(R.string.try_again),
                ) }
                OutlinedButton(onClick = onDefaults, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.create_with_defaults_instead))
                }
                OutlinedButton(onClick = onBack) { Text(stringResource(R.string.back_to_my_answers)) }
            }
        }
    }
}

private fun count(n: Int) = "%,d".format(n)

/** What Beancount found in the new ledger, in one line. */
@Composable
private fun factsLine(f: LedgerFacts, imported: Boolean): String {
    val errors = if (f.errors == 0) {
        stringResource(R.string.setup_facts_no_errors)
    } else {
        pluralStringResource(R.plurals.setup_facts_errors, f.errors, count(f.errors))
    }
    val entries = pluralStringResource(R.plurals.setup_facts_entries, f.entries, count(f.entries))
    // A new ledger's first row already counts its files and accounts.
    if (!imported) return stringResource(R.string.setup_facts_with, entries, errors)
    return stringResource(
        R.string.setup_facts_imported,
        pluralStringResource(R.plurals.setup_facts_files, f.files, count(f.files)),
        entries,
        pluralStringResource(R.plurals.setup_facts_accounts, f.accounts, count(f.accounts)),
        errors,
    )
}

private fun Modifier.fillMaxSize(): Modifier = this.then(Modifier.fillMaxWidth())
