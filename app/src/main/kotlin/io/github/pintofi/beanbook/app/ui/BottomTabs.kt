package io.github.pintofi.beanbook.app.ui

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material.icons.outlined.Flight
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.MedicalServices
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PieChart
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material.icons.outlined.Star
import androidx.compose.ui.graphics.vector.ImageVector
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.Surface
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID

/** The icon choices offered for a custom bottom tab. Keys are stored, so labels can change. */
enum class TabIcon(
    val key: String,
    @StringRes val labelRes: Int,
    val icon: ImageVector,
) {
    BAR_CHART("bar_chart", R.string.tab_icon_chart, Icons.Outlined.BarChart),
    TRENDING_UP("trending_up", R.string.tab_icon_trending, Icons.AutoMirrored.Outlined.TrendingUp),
    PIE_CHART("pie_chart", R.string.tab_icon_pie, Icons.Outlined.PieChart),
    WALLET("wallet", R.string.tab_icon_wallet, Icons.Outlined.AccountBalanceWallet),
    SAVINGS("savings", R.string.tab_icon_savings, Icons.Outlined.Savings),
    SHOW_CHART("show_chart", R.string.tab_icon_line, Icons.AutoMirrored.Outlined.ShowChart),
    DESCRIPTION("description", R.string.tab_icon_document, Icons.Outlined.Description),
    FOLDER("folder", R.string.tab_icon_folder, Icons.Outlined.Folder),
    STAR("star", R.string.tab_icon_star, Icons.Outlined.Star),
    HOME("home", R.string.tab_icon_home, Icons.Outlined.Home),
    FAVORITE("favorite", R.string.tab_icon_health, Icons.Outlined.Favorite),
    CALENDAR_MONTH("calendar_month", R.string.tab_icon_calendar, Icons.Outlined.CalendarMonth),
    ACCOUNT_BALANCE("account_balance", R.string.tab_icon_assets, Icons.Outlined.AccountBalance),
    CREDIT_CARD("credit_card", R.string.tab_icon_card, Icons.Outlined.CreditCard),
    RECEIPT_LONG("receipt_long", R.string.tab_icon_bills, Icons.AutoMirrored.Outlined.ReceiptLong),
    CATEGORY("category", R.string.tab_icon_category, Icons.Outlined.Category),
    SHOPPING_CART("shopping_cart", R.string.tab_icon_shopping, Icons.Outlined.ShoppingCart),
    RESTAURANT("restaurant", R.string.tab_icon_food, Icons.Outlined.Restaurant),
    DIRECTIONS_CAR("directions_car", R.string.tab_icon_transport, Icons.Outlined.DirectionsCar),
    FLIGHT("flight", R.string.tab_icon_travel, Icons.Outlined.Flight),
    MEDICAL_SERVICES("medical_services", R.string.tab_icon_medical, Icons.Outlined.MedicalServices),
    FITNESS_CENTER("fitness_center", R.string.tab_icon_fitness, Icons.Outlined.FitnessCenter),
    NOTIFICATIONS("notifications", R.string.tab_icon_reminder, Icons.Outlined.Notifications),
    ;

    companion object {
        fun fromKey(key: String?): TabIcon = entries.firstOrNull { it.key == key } ?: BAR_CHART
    }
}

/**
 * One destination in the app's bottom navigation.
 *
 * A built-in tab points at a [Surface]; a custom tab points at a Fava report or dashboard path.
 * Built-in tabs always use the app's own label and icon, so only [id] and [builtin] are stored for
 * them. Custom tabs carry a user-chosen label, icon key and report path.
 */
data class BottomTab(
    val id: String,
    val builtin: Surface? = null,
    val label: String = "",
    val iconKey: String = "",
    val reportPath: String = "",
) {
    val isCustom: Boolean get() = builtin == null

    fun iconVector(): ImageVector = builtin?.icon ?: TabIcon.fromKey(iconKey).icon
}

/**
 * The bottom navigation configuration for one ledger.
 *
 * Layout notes: the bar has room for five destinations, and More is always present as the way back
 * to settings (including this screen). A ledger without saved tabs gets the five built-ins in their
 * original order, so existing installs keep working unchanged.
 */
data class BottomTabsUi(
    val tabs: List<BottomTab> = BottomTabs.DEFAULT,
    val defaultReport: String = "",
    /** Set when the selected tab is a custom report tab; overrides the Reports tab's default. */
    val customReportPath: String? = null,
    /** Where this ledger's current layout comes from. */
    val mode: TabsMode = TabsMode.LEDGER,
    /** True when a valid bottom-tabs config was read from the ledger repository. */
    val hasLedgerConfig: Boolean = false,
    /** Why the repository file could not be used, if it exists but is invalid. */
    val ledgerConfigError: String? = null,
    val onModeChange: (TabsMode) -> Unit = {},
    val onDefaultReport: (String) -> Unit = {},
    val onTabsChange: (List<BottomTab>) -> Unit = {},
)

object BottomTabs {
    const val MAX_TABS = 5
    const val DASHBOARDS_PREFIX = "extension/FavaDashboards"
    private const val DASHBOARDS_QUERY = "dashboard="

    val DEFAULT: List<BottomTab> = listOf(
        builtin(Surface.HOME),
        builtin(Surface.JOURNAL),
        builtin(Surface.BALANCES),
        builtin(Surface.REPORTS),
        builtin(Surface.MORE),
    )

    fun builtin(surface: Surface): BottomTab = BottomTab(
        id = "builtin.${surface.name}",
        builtin = surface,
    )

    fun newCustom(label: String, iconKey: String, reportPath: String): BottomTab = BottomTab(
        id = "custom.${UUID.randomUUID()}",
        label = label.trim(),
        iconKey = TabIcon.fromKey(iconKey).key,
        reportPath = reportPath.trim().trimStart('/'),
    )

    /**
     * Validates [input] for use by the navigation bar: no duplicates, at most five destinations,
     * and More always last. Invalid custom entries are dropped rather than breaking the bar.
     */
    fun sanitize(input: List<BottomTab>): List<BottomTab> {
        val seenIds = mutableSetOf<String>()
        val seenBuiltins = mutableSetOf<Surface>()
        val usable = mutableListOf<BottomTab>()
        for (tab in input) {
            val builtin = tab.builtin
            val clean = if (builtin != null) {
                if (seenBuiltins.add(builtin)) builtin(builtin) else null
            } else {
                val label = tab.label.trim()
                val path = tab.reportPath.trim().trimStart('/')
                if (label.isEmpty() || path.isEmpty() || tab.id.isBlank() || !seenIds.add(tab.id)) {
                    null
                } else {
                    tab.copy(
                        label = label,
                        iconKey = TabIcon.fromKey(tab.iconKey).key,
                        reportPath = path,
                    )
                }
            }
            if (clean != null && clean.builtin != Surface.MORE) {
                if (usable.size < MAX_TABS - 1) usable += clean
            }
        }
        val more = input.firstOrNull { it.builtin == Surface.MORE }?.let { builtin(Surface.MORE) }
            ?: builtin(Surface.MORE)
        return usable + more
    }

    /** Adds [tab] before More when there is room; otherwise returns null. */
    fun add(tabs: List<BottomTab>, tab: BottomTab): List<BottomTab>? {
        val current = sanitize(tabs)
        val extra = if (tab.builtin != null) builtin(tab.builtin) else tab
        val duplicate = current.any {
            if (extra.builtin != null) it.builtin == extra.builtin else it.builtin == null && it.id == extra.id
        }
        if (duplicate) return current
        if (current.size >= MAX_TABS) return null
        val withoutMore = current.filterNot { it.builtin == Surface.MORE }
        val inserted = if (extra.builtin != null) {
            // Restoring a built-in slot puts it back among the built-ins in the original order,
            // so removing Balances and restoring it lands it between Journal and Reports again.
            val ordinal = extra.builtin.ordinal
            val before = withoutMore.indexOfFirst { it.builtin != null && it.builtin.ordinal > ordinal }
            val at = if (before < 0) withoutMore.size else before
            withoutMore.toMutableList().apply { add(at, extra) }
        } else {
            // A new custom shortcut joins the end, just before More.
            withoutMore.toMutableList().apply { add(extra) }
        }
        return sanitize(inserted + builtin(Surface.MORE))
    }

    /** Removes [id]; More cannot be removed and an unknown id leaves the list unchanged. */
    fun remove(tabs: List<BottomTab>, id: String): List<BottomTab> {
        val current = sanitize(tabs)
        val tab = current.firstOrNull { it.id == id } ?: return current
        if (tab.builtin == Surface.MORE) return current
        return sanitize(current.filterNot { it.id == id })
    }

    /** Moves a non-More tab by [delta]; More stays last and cannot be moved. */
    fun move(tabs: List<BottomTab>, id: String, delta: Int): List<BottomTab> {
        val current = sanitize(tabs)
        val index = current.indexOfFirst { it.id == id }
        if (index < 0 || current[index].builtin == Surface.MORE) return current
        return moveTo(current, id, index + delta)
    }

    /** Moves a non-More tab to [targetIndex] among the movable slots; More stays last. */
    fun moveTo(tabs: List<BottomTab>, id: String, targetIndex: Int): List<BottomTab> {
        val current = sanitize(tabs)
        val index = current.indexOfFirst { it.id == id }
        if (index < 0 || current[index].builtin == Surface.MORE) return current
        val lastMovable = current.indexOfLast { it.builtin != Surface.MORE }
        val target = targetIndex.coerceIn(0, lastMovable)
        if (target == index) return current
        val mutable = current.toMutableList()
        val item = mutable.removeAt(index)
        mutable.add(target, item)
        return sanitize(mutable)
    }

    /** Replaces a tab with the same id, or returns the unchanged list when it is missing. */
    fun replace(tabs: List<BottomTab>, tab: BottomTab): List<BottomTab> {
        val current = sanitize(tabs)
        if (current.none { it.id == tab.id }) return current
        val clean = if (tab.builtin != null) builtin(tab.builtin) else newCleanCustom(tab)
        if (clean == null) return current
        return sanitize(current.map { if (it.id == tab.id) clean else it })
    }

    private fun newCleanCustom(tab: BottomTab): BottomTab? {
        val label = tab.label.trim()
        val path = tab.reportPath.trim().trimStart('/')
        if (label.isEmpty() || path.isEmpty()) return null
        return tab.copy(label = label, iconKey = TabIcon.fromKey(tab.iconKey).key, reportPath = path)
    }

    /** The path of a specific fava-dashboards page from its `dashboard=` identifier. */
    fun dashboardPath(id: String): String {
        val clean = normalizeDashboardId(id)
        return "$DASHBOARDS_PREFIX/?$DASHBOARDS_QUERY${percentEncode(clean)}"
    }

    /** The dashboard identifier in a path, or null when the path names another page. */
    fun dashboardId(path: String): String? {
        val clean = path.trim()
        if (!clean.startsWith(DASHBOARDS_PREFIX)) return null
        val index = clean.indexOf(DASHBOARDS_QUERY)
        if (index < 0) return null
        val raw = clean.substring(index + DASHBOARDS_QUERY.length)
            .substringBefore('&')
            .substringBefore('#')
        return percentDecode(raw).trim().takeIf { it.isNotEmpty() }
    }

    /**
     * Accepts either a bare dashboard identifier or a pasted dashboard link/path containing
     * `dashboard=`, so the editor can take whatever the person copied.
     */
    fun normalizeDashboardId(raw: String): String {
        val trimmed = raw.trim()
        val index = trimmed.indexOf(DASHBOARDS_QUERY)
        val value = if (index >= 0) {
            trimmed.substring(index + DASHBOARDS_QUERY.length)
                .substringBefore('&')
                .substringBefore('#')
        } else {
            trimmed
        }
        return percentDecode(value).trim()
    }

    /** One `|`-separated record per tab, percent-encoded, then `;`-separated. */
    fun encode(tabs: List<BottomTab>): String = sanitize(tabs).joinToString(";") { tab ->
        listOf(
            percentEncode(tab.id),
            tab.builtin?.name.orEmpty(),
            percentEncode(tab.label),
            percentEncode(tab.iconKey),
            percentEncode(tab.reportPath),
        ).joinToString("|")
    }

    /** Parses a value written by [encode]; null when nothing usable can be read. */
    fun decode(raw: String): List<BottomTab>? {
        if (raw.isBlank()) return null
        val parsed = raw.split(';').filter { it.isNotBlank() }.mapNotNull { record ->
            val parts = record.split('|')
            if (parts.size < 2) return@mapNotNull null
            val id = percentDecode(parts.getOrNull(0).orEmpty())
            val builtinName = parts.getOrNull(1).orEmpty()
            val label = percentDecode(parts.getOrNull(2).orEmpty())
            val iconKey = percentDecode(parts.getOrNull(3).orEmpty())
            val reportPath = percentDecode(parts.getOrNull(4).orEmpty())
            if (builtinName.isNotEmpty()) {
                val surface = Surface.entries.firstOrNull { it.name == builtinName } ?: return@mapNotNull null
                builtin(surface)
            } else {
                if (id.isBlank() || label.isBlank() || reportPath.isBlank()) return@mapNotNull null
                BottomTab(
                    id = id,
                    label = label,
                    iconKey = TabIcon.fromKey(iconKey).key,
                    reportPath = reportPath,
                )
            }
        }
        if (parsed.isEmpty()) return null
        return sanitize(parsed)
    }

    private fun percentEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun percentDecode(value: String): String = runCatching {
        URLDecoder.decode(value, "UTF-8")
    }.getOrDefault(value)
}