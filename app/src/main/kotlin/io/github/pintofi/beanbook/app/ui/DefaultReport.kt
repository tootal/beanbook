package io.github.pintofi.beanbook.app.ui

import androidx.annotation.StringRes
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.core.engine.ReportPath

/**
 * What the Reports tab opens on.
 *
 * The ledger can name its own default page through `custom "fava-option" "default-page"`; that
 * stays the first choice because it is the file's own instruction and travels with the ledger.
 * The entries after it also let a person pin a report or the fava-dashboards extension from this
 * device, without editing the ledger. The stored value is the [name], so a path can change
 * without breaking a setting.
 */
enum class DefaultReport(
    val path: String,
    @StringRes val labelRes: Int,
    @StringRes val detailRes: Int? = null,
) {
    LEDGER_DEFAULT("", R.string.report_default_ledger, R.string.report_default_ledger_detail),
    INCOME_STATEMENT(ReportPath.INCOME_STATEMENT.path, R.string.report_income_statement),
    BALANCE_SHEET(ReportPath.BALANCE_SHEET.path, R.string.report_balance_sheet),
    TRIAL_BALANCE(ReportPath.TRIAL_BALANCE.path, R.string.report_trial_balance),
    JOURNAL(ReportPath.JOURNAL.path, R.string.report_journal),
    HOLDINGS(ReportPath.HOLDINGS.path, R.string.report_holdings),
    COMMODITIES(ReportPath.COMMODITIES.path, R.string.report_commodities),
    QUERY(ReportPath.QUERY.path, R.string.report_query),
    ERRORS(ReportPath.ERRORS.path, R.string.report_errors),
    DASHBOARDS("extension/FavaDashboards", R.string.report_dashboards, R.string.report_dashboards_detail),
    ;

    /** The fava-dashboards extension class name Fava puts in its `/extension/<name>/` route. */
    companion object {
        const val DASHBOARDS_PATH = "extension/FavaDashboards"
        const val DASHBOARDS_EXTENSION = "fava_dashboards"

        /** The saved [key], falling back to the ledger's own default when it is unknown. */
        fun fromKey(key: String?): DefaultReport =
            entries.firstOrNull { it.name == key } ?: LEDGER_DEFAULT

        /**
         * [key] when it can be used for a ledger with [hasDashboards]; otherwise the ledger default.
         * A dashboard pinned on another ledger must not leave this one on a missing page.
         */
        fun available(key: String?, hasDashboards: Boolean): DefaultReport {
            val report = fromKey(key)
            return if (report == DASHBOARDS && !hasDashboards) LEDGER_DEFAULT else report
        }
    }
}