package io.github.pintofi.beanbook.app.ui

import io.github.pintofi.beanbook.core.data.PluginCatalogue
import io.github.pintofi.beanbook.core.domain.LedgerSnapshot

/** Why a report page cannot open its Fava extension. */
enum class ReportPluginProblemKind { NOT_INSTALLED, LOAD_FAILED, SAFE_MODE }

/**
 * A Fava extension the Reports tab needs but cannot use.
 *
 * Carries what the notice must say: the name people can find in Plugins, whether this build can
 * install it directly, and the loader's own failure reason when it was installed but did not load.
 */
data class ReportPluginProblem(
    val module: String,
    val name: String,
    val catalogueId: String?,
    val reason: String?,
    val kind: ReportPluginProblemKind,
    val installable: Boolean,
    val installedVersion: String?,
) {
    fun samePluginAs(other: ReportPluginProblem): Boolean =
        (catalogueId != null && catalogueId == other.catalogueId) || module == other.module
}

/**
 * Whether the ledger declared fava-dashboards and Fava loaded it without error.
 *
 * When [complete] is false the ledger snapshot was taken before Fava finished loading, so an
 * empty health map says nothing about the plugin; callers must not treat it as absent.
 */
fun dashboardsExtensionLoaded(
    extensionHealth: Map<String, String?>,
    complete: Boolean = true,
): Boolean =
    complete &&
        DefaultReport.DASHBOARDS_EXTENSION in extensionHealth &&
        extensionHealth[DefaultReport.DASHBOARDS_EXTENSION] == null

/**
 * The plugin a report page needs, when [page] is a Fava `/extension/<Name>/` route and that
 * extension either failed to load or is not named in the ledger's extension health at all.
 *
 * `page` is the path the Reports tab is about to open: either the report picked on this device
 * or the ledger's own `default-page`. A normal Fava report path returns null.
 */
fun reportPluginProblem(
    page: String,
    ledger: LedgerSnapshot?,
    catalogue: PluginCatalogue,
    installed: Map<String, String>,
    canInstall: Boolean,
    safeMode: Boolean,
): ReportPluginProblem? {
    val clean = page.trim().trimStart('/').substringBefore('?').substringBefore('#')
    if (!clean.startsWith("extension/")) return null
    val route = clean.removePrefix("extension/").substringBefore('/').trim()
    if (route.isEmpty()) return null
    // Fava has not finished loading yet: an empty health map is unknown, not a missing plugin.
    if (ledger != null && !ledger.extensionHealthComplete) return null

    val health = ledger?.extensionHealth.orEmpty()
    val matched = catalogueEntryForRoute(route, catalogue)
    val module = matched?.first
        ?: health.keys.firstOrNull { extensionRouteName(it).equals(route, ignoreCase = true) }
        ?: route
    return pluginProblem(
        module = module,
        entry = matched?.second,
        health = health,
        installed = installed,
        canInstall = canInstall,
        safeMode = safeMode,
    )
}

/**
 * Problems for plugins a synced ledger declares in `.beanbook-sync.json`'s `requiredPlugins`.
 *
 * Each token is a catalogue id (`fava-dashboards`) or a Python module name (`fava_invest`).
 * Healthy modules are omitted, so an empty list means every declared dependency is loaded.
 */
fun requiredPluginProblems(
    requiredPlugins: List<String>,
    ledger: LedgerSnapshot?,
    catalogue: PluginCatalogue,
    installed: Map<String, String>,
    canInstall: Boolean,
    safeMode: Boolean,
): List<ReportPluginProblem> {
    // The snapshot arrived before Fava reported its extensions; leave the notice out until a
    // later snapshot knows the answer, rather than claiming an installed plugin was not loaded.
    if (ledger != null && !ledger.extensionHealthComplete) return emptyList()
    val health = ledger?.extensionHealth.orEmpty()
    return requiredPlugins.map { it.trim() }.filter { it.isNotEmpty() }.distinct().mapNotNull { token ->
        val entry = catalogue.entries.firstOrNull { candidate ->
            candidate.id.equals(token, ignoreCase = true) ||
                candidate.name.equals(token, ignoreCase = true) ||
                candidate.install?.modules.orEmpty().any { it.equals(token, ignoreCase = true) }
        }
        val modules = entry?.install?.modules.orEmpty().takeIf { it.isNotEmpty() }
            ?: health.keys.filter { key -> key.equals(token, ignoreCase = true) }.takeIf { it.isNotEmpty() }
            ?: listOf(token)
        val module = modules.firstOrNull { candidate ->
            val reason = health[candidate]
            reason != null || !health.containsKey(candidate)
        } ?: modules.first()
        pluginProblem(
            module = module,
            entry = entry,
            health = health,
            installed = installed,
            canInstall = canInstall,
            safeMode = safeMode,
        )
    }
}

private fun pluginProblem(
    module: String,
    entry: PluginCatalogue.Entry?,
    health: Map<String, String?>,
    installed: Map<String, String>,
    canInstall: Boolean,
    safeMode: Boolean,
): ReportPluginProblem? {
    val reason = health[module]
    if (health.containsKey(module) && reason == null) return null
    val version = entry?.let { installed[it.id] }
    val kind = when {
        safeMode -> ReportPluginProblemKind.SAFE_MODE
        version == null -> ReportPluginProblemKind.NOT_INSTALLED
        else -> ReportPluginProblemKind.LOAD_FAILED
    }
    return ReportPluginProblem(
        module = module,
        name = entry?.name ?: module,
        catalogueId = entry?.id,
        reason = reason,
        kind = kind,
        installable = entry?.install != null && canInstall,
        installedVersion = version,
    )
}

private fun catalogueEntryForRoute(
    route: String,
    catalogue: PluginCatalogue,
): Pair<String, PluginCatalogue.Entry?>? {
    if (route.equals("FavaDashboards", ignoreCase = true)) {
        val entry = catalogue.entries.firstOrNull { candidate ->
            candidate.id == "fava-dashboards" || candidate.install?.modules?.contains("fava_dashboards") == true
        }
        return (entry?.install?.modules?.firstOrNull() ?: "fava_dashboards") to entry
    }
    for (entry in catalogue.entries) {
        val module = entry.install?.modules.orEmpty().firstOrNull { candidate ->
            candidate.equals(route, ignoreCase = true) ||
                extensionRouteName(candidate).equals(route, ignoreCase = true)
        } ?: if (extensionRouteName(entry.id.replace('-', '_')).equals(route, ignoreCase = true)) {
            entry.install?.modules?.firstOrNull() ?: entry.id.replace('-', '_')
        } else {
            null
        }
        if (module != null) return module to entry
    }
    return null
}

/** The `/extension/<Name>/` route segment a Python module gets in Fava, e.g. `fava_dashboards` → `FavaDashboards`. */
internal fun extensionRouteName(module: String): String =
    module.split('.').last().split('_').filter { it.isNotEmpty() }
        .joinToString("") { part -> part.replaceFirstChar { it.uppercaseChar() } }