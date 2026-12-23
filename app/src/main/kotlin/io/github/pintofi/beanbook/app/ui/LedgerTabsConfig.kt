package io.github.pintofi.beanbook.app.ui

import io.github.pintofi.beanbook.app.Surface
import io.github.pintofi.beanbook.core.data.Json

/**
 * Reads the bottom navigation configuration a ledger repository keeps in [SYNC_FILE_NAME].
 *
 * The configuration lives under `bottomTabs`, next to the repository's sync settings, so the
 * repository keeps one `.beanbook-sync.json` file that travels with git and reaches the phone
 * through the existing read-only GitHub sync. It describes the whole bar: which tabs exist
 * (built-in destinations and custom dashboard/report shortcuts), their order and the page each
 * custom tab opens.
 *
 * ```json
 * {
 *   "rootFile": "index.bean",
 *   "requiredPlugins": ["fava-dashboards"],
 *   "bottomTabs": {
 *     "version": 2,
 *     "tabs": [
 *       { "page": "dashboard", "dashboardId": "_overview-", "label": "Overview", "icon": "bar_chart" },
 *       { "page": "dashboard", "dashboardId": "_investments-", "label": "Investments", "icon": "trending_up" },
 *       { "page": "report", "report": "INCOME_STATEMENT", "label": "Income", "icon": "savings" },
 *       { "page": "path", "path": "extension/Custom/", "label": "Custom" },
 *       { "page": "more" }
 *     ]
 *   }
 * }
 * ```
 *
 * A custom tab can use `"page": "dashboard"` with a `dashboardId`, `"page": "report"` with a
 * standard report name in `"report"`, or `"page": "path"` with any Fava path in `"path"`.
 * `label` is required for custom tabs and `icon` is optional. `more` is added at the end if the
 * file omits it, and the bar's existing limits (at most five destinations, no duplicate built-ins)
 * still apply.
 */
object LedgerTabsConfig {
    const val SYNC_FILE_NAME = ".beanbook-sync.json"
    const val VERSION = 2

    /**
     * Parses the `bottomTabs` section from `.beanbook-sync.json`.
     *
     * Returns a successful `null` when the file has no `bottomTabs` section. A present but
     * malformed section is a failure.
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
            error("unsupported bottomTabs version $version")
        }
        val tabsJson = root.array("tabs")
            ?: error("missing tabs")
        val tabs = tabsJson.mapIndexed { index, node ->
            val obj = node as? Json.Obj
                ?: error("tab ${index + 1} must be an object")
            parseTab(obj, index)
        }
        if (tabs.isEmpty()) error("tabs is empty")
        return LedgerTabsStore.Saved(tabs = BottomTabs.sanitize(tabs))
    }

    private fun parseTab(obj: Json.Obj, index: Int): BottomTab {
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
        if (builtin != null) return BottomTabs.builtin(builtin)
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
                val id = obj.string("dashboardId")?.trim()
                    ?: obj.string("dashboard")?.trim()
                    ?: obj.string("id")?.trim().orEmpty()
                if (id.isEmpty()) error("custom tab ${index + 1} is missing dashboardId")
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
        val explicitId = obj.string("tabId")?.trim()?.takeIf { it.isNotEmpty() }
            ?: obj.string("id")?.trim()?.takeIf { it.isNotEmpty() }
            ?: obj.string("dashboardId")?.trim()?.takeIf { it.isNotEmpty() }
            ?: obj.string("dashboard")?.trim()?.takeIf { it.isNotEmpty() }
        val id = explicitId?.let { if (it.startsWith("custom.")) it else "custom.$it" }
            ?: "custom.repo.$index"
        return BottomTab(
            id = id,
            label = label,
            iconKey = iconKey,
            reportPath = path,
        )
    }

    /** Maps a standard report name, enum key, or path to a [DefaultReport] key. */
    private fun reportKey(raw: String): String {
        val clean = raw.trim()
        if (clean.isEmpty()) error("missing report")
        val report = DefaultReport.entries.firstOrNull { entry ->
            entry != DefaultReport.LEDGER_DEFAULT && (
                entry.name.equals(clean, ignoreCase = true) ||
                    entry.path.equals(clean, ignoreCase = true) ||
                    entry.path.trimStart('/').equals(clean.trimStart('/'), ignoreCase = true)
                )
        } ?: error("unknown report '$raw'")
        return report.name
    }
}