package io.github.pintofi.beanbook.app.ui

import io.github.pintofi.beanbook.app.Surface
import io.github.pintofi.beanbook.core.data.Json

/**
 * Reads the navigation configuration a ledger repository keeps at its root.
 *
 * The configuration lives in [SYNC_FILE_NAME] under `bottomTabs`, next to the repository's sync
 * settings, so the repository keeps one `.beanbook-sync.json` file that travels with git and
 * reaches the phone through the existing read-only GitHub sync. It describes the whole bar rather
 * than just the Reports page: which tabs exist (built-in destinations and custom report
 * shortcuts), their order, the page each custom tab opens, and the Reports tab's default page.
 *
 * ```json
 * {
 *   "rootFile": "index.bean",
 *   "requiredPlugins": ["fava-dashboards"],
 *   "bottomTabs": {
 *     "version": 1,
 *     "defaultReport": "INCOME_STATEMENT",
 *     "tabs": [
 *       { "page": "home" },
 *       { "page": "journal" },
 *       { "page": "balances" },
 *       { "page": "reports" },
 *       {
 *         "page": "dashboard",
 *         "id": "_investments-",
 *         "label": "Investments",
 *         "icon": "trending_up"
 *       },
 *       { "page": "more" }
 *     ]
 *   }
 * }
 * ```
 *
 * A custom tab can also use `"page": "report"` with a standard report name in `"report"`, or
 * `"page": "path"` with any Fava path in `"path"`. `label` and `icon` are required/optional for
 * custom tabs; `more` is added at the end if the file omits it, and the bar's existing limits
 * (at most five destinations, no duplicate built-ins) still apply.
 *
 * The standalone [LEGACY_FILE_NAME] written by 1.0.36 is still read as a fallback when
 * [SYNC_FILE_NAME] has no `bottomTabs` section.
 */
object LedgerTabsConfig {
    const val SYNC_FILE_NAME = ".beanbook-sync.json"
    const val LEGACY_FILE_NAME = ".beanbook-tabs.json"
    const val VERSION = 1

    /** Parses a standalone tabs object, as used by the legacy `.beanbook-tabs.json`. */
    fun parse(text: String): Result<LedgerTabsStore.Saved> = runCatching {
        val root = Json.parse(text) as? Json.Obj
            ?: error("the file is not a JSON object")
        parseObject(root)
    }

    /**
     * Parses the `bottomTabs` section from `.beanbook-sync.json`.
     *
     * Returns a successful `null` when the file has no `bottomTabs` section, so callers can fall
     * back to the legacy standalone file. A present but malformed section is a failure.
     */
    fun parseSyncConfig(text: String): Result<LedgerTabsStore.Saved?> = runCatching {
        val root = Json.parse(text) as? Json.Obj
            ?: error("the sync file is not a JSON object")
        val section = root["bottomTabs"] ?: return@runCatching null
        if (section is Json.Null) return@runCatching null
        val obj = section as? Json.Obj
            ?: error("bottomTabs must be a JSON object")
        parseObject(obj)
    }

    private fun parseObject(root: Json.Obj): LedgerTabsStore.Saved {
        val version = root.number("version")?.toInt()
        if (version != null && version != VERSION) {
            error("unsupported version $version")
        }
        val tabsJson = root.array("tabs")
            ?: error("missing tabs")
        var defaultReport = root.string("defaultReport")
            ?.takeIf { it.isNotBlank() }
            ?.let(::reportKey)
            .orEmpty()
        val tabs = tabsJson.mapIndexed { index, node ->
            val obj = node as? Json.Obj
                ?: error("tab ${index + 1} must be an object")
            parseTab(obj, index) { reportTab ->
                if (reportTab.isNotEmpty()) defaultReport = reportTab
            }
        }
        if (tabs.isEmpty()) error("tabs is empty")
        return LedgerTabsStore.Saved(
            tabs = BottomTabs.sanitize(tabs),
            defaultReport = defaultReport,
        )
    }

    private fun parseTab(
        obj: Json.Obj,
        index: Int,
        onReportsPage: (String) -> Unit,
    ): BottomTab {
        val rawPage = obj.string("page")?.trim().orEmpty()
        val page = rawPage.lowercase()
        if (page.isEmpty()) error("tab ${index + 1} is missing page")
        val builtin = when (page) {
            "home" -> Surface.HOME
            "journal" -> Surface.JOURNAL
            "balances" -> Surface.BALANCES
            "reports" -> Surface.REPORTS
            "more" -> Surface.MORE
            else -> null
        }
        if (builtin != null) {
            if (builtin == Surface.REPORTS) {
                obj.string("report")?.takeIf { it.isNotBlank() }?.let { onReportsPage(reportKey(it)) }
            }
            return BottomTabs.builtin(builtin)
        }
        val label = obj.string("label")?.trim().orEmpty()
        if (label.isEmpty()) error("custom tab ${index + 1} is missing label")
        val iconKey = TabIcon.fromKey(obj.string("icon")?.trim()?.lowercase()).key
        val path = when (page) {
            "report" -> {
                val raw = obj.string("report")?.trim().orEmpty()
                if (raw.isEmpty()) error("custom tab ${index + 1} is missing report")
                val key = reportKey(raw)
                DefaultReport.fromKey(key).path
            }
            "dashboard" -> {
                val id = obj.string("dashboard")?.trim()
                    ?: obj.string("id")?.trim().orEmpty()
                if (id.isEmpty()) error("custom tab ${index + 1} is missing dashboard id")
                BottomTabs.dashboardPath(id)
            }
            "path" -> {
                val raw = obj.string("path")?.trim().orEmpty()
                if (raw.isEmpty()) error("custom tab ${index + 1} is missing path")
                raw.trimStart('/')
            }
            else -> {
                // A direct report path is accepted as a shortcut, as long as it is not a typo
                // for one of the named page types above.
                if (rawPage.contains('/') || rawPage.contains('.')) rawPage.trimStart('/') else {
                    error("tab ${index + 1} has unknown page '$rawPage'")
                }
            }
        }
        val id = obj.string("id")?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { if (it.startsWith("custom.")) it else "custom.$it" }
            ?: "custom.repo.$index"
        return BottomTab(
            id = id,
            label = label,
            iconKey = iconKey,
            reportPath = path,
        )
    }

    /** Maps a report name, enum key, or path to a [DefaultReport] key; empty means ledger default. */
    private fun reportKey(raw: String): String {
        val clean = raw.trim()
        if (clean.isEmpty()) return ""
        val report = DefaultReport.entries.firstOrNull { entry ->
            entry.name.equals(clean, ignoreCase = true) ||
                entry.path.equals(clean, ignoreCase = true) ||
                entry.path.trimStart('/').equals(clean.trimStart('/'), ignoreCase = true)
        } ?: error("unknown report '$raw'")
        return if (report == DefaultReport.LEDGER_DEFAULT) "" else report.name
    }
}