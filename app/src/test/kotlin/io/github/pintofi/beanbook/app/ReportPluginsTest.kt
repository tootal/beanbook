package io.github.pintofi.beanbook.app.ui

import io.github.pintofi.beanbook.core.data.PluginCatalogue
import io.github.pintofi.beanbook.core.domain.LedgerSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportPluginsTest {

    private fun ledger(
        health: Map<String, String?> = emptyMap(),
        defaultPage: String? = null,
        healthComplete: Boolean = true,
    ) = LedgerSnapshot(
        title = "Test",
        operatingCurrencies = emptyList(),
        entryCount = 0,
        entryCounts = emptyMap(),
        accounts = emptyList(),
        journal = emptyList(),
        errors = emptyList(),
        includedFiles = emptyList(),
        loadMillis = 0,
        extensionHealth = health,
        extensionHealthComplete = healthComplete,
        defaultPage = defaultPage,
    )

    private fun entry(
        id: String,
        name: String = id,
        modules: List<String> = listOf(id.replace('-', '_')),
        installable: Boolean = true,
    ) = PluginCatalogue.Entry(
        id = id,
        name = name,
        kind = "fava-extension",
        description = "",
        repo = "",
        licence = "MIT",
        licenceNote = null,
        status = "partial",
        statusReason = null,
        install = if (installable) {
            PluginCatalogue.Install(
                source = "pypi",
                archive = "https://example.com/${modules.first()}.whl",
                sha256 = "b".repeat(64),
                version = "1.0",
                strip = "",
                paths = modules,
                importName = null,
                requires = emptyList(),
                modules = modules,
            )
        } else {
            null
        },
    )

    private val dashboards = PluginCatalogue(listOf(entry("fava-dashboards", modules = listOf("fava_dashboards"))))

    @Test
    fun `a loaded extension route needs nothing`() {
        assertNull(
            reportPluginProblem(
                page = "extension/FavaDashboards/",
                ledger = ledger(mapOf("fava_dashboards" to null)),
                catalogue = dashboards,
                installed = mapOf("fava-dashboards" to "2.0.2"),
                canInstall = true,
                safeMode = false,
            ),
        )
    }

    @Test
    fun `a missing dashboard plugin names the catalogue entry`() {
        val problem = reportPluginProblem(
            page = "/extension/FavaDashboards/?x=1",
            ledger = ledger(emptyMap(), defaultPage = "extension/FavaDashboards/"),
            catalogue = dashboards,
            installed = emptyMap(),
            canInstall = true,
            safeMode = false,
        )
        assertEquals("fava_dashboards", problem?.module)
        assertEquals("fava-dashboards", problem?.catalogueId)
        assertEquals(ReportPluginProblemKind.NOT_INSTALLED, problem?.kind)
        assertTrue(problem?.installable == true)
    }

    @Test
    fun `the play edition cannot install from the notice`() {
        val problem = reportPluginProblem(
            page = "extension/FavaDashboards",
            ledger = ledger(),
            catalogue = dashboards,
            installed = emptyMap(),
            canInstall = false,
            safeMode = false,
        )
        assertEquals(ReportPluginProblemKind.NOT_INSTALLED, problem?.kind)
        assertFalse(problem?.installable == true)
    }

    @Test
    fun `an installed extension that failed keeps the loaders reason`() {
        val problem = reportPluginProblem(
            page = "extension/FavaDashboards/",
            ledger = ledger(mapOf("fava_dashboards" to "No module named 'yaml'")),
            catalogue = dashboards,
            installed = mapOf("fava-dashboards" to "2.0.2"),
            canInstall = true,
            safeMode = false,
        )
        assertEquals(ReportPluginProblemKind.LOAD_FAILED, problem?.kind)
        assertEquals("No module named 'yaml'", problem?.reason)
        assertEquals("2.0.2", problem?.installedVersion)
    }

    @Test
    fun `safe mode is reported before install state`() {
        val problem = reportPluginProblem(
            page = "extension/FavaDashboards/",
            ledger = ledger(mapOf("fava_dashboards" to "disabled by safe mode")),
            catalogue = dashboards,
            installed = mapOf("fava-dashboards" to "2.0.2"),
            canInstall = true,
            safeMode = true,
        )
        assertEquals(ReportPluginProblemKind.SAFE_MODE, problem?.kind)
    }

    @Test
    fun `normal fava reports are not treated as extensions`() {
        assertNull(
            reportPluginProblem(
                page = "income_statement/",
                ledger = ledger(),
                catalogue = dashboards,
                installed = emptyMap(),
                canInstall = true,
                safeMode = false,
            ),
        )
    }

    @Test
    fun `requiredPlugins reports missing plugins and ignores loaded ones`() {
        val problems = requiredPluginProblems(
            requiredPlugins = listOf("fava-dashboards"),
            ledger = ledger(mapOf("fava_invest" to null)),
            catalogue = dashboards,
            installed = emptyMap(),
            canInstall = true,
            safeMode = false,
        )
        assertEquals(1, problems.size)
        assertEquals("fava-dashboards", problems.single().catalogueId)

        assertTrue(
            requiredPluginProblems(
                requiredPlugins = listOf("fava-dashboards"),
                ledger = ledger(mapOf("fava_dashboards" to null)),
                catalogue = dashboards,
                installed = mapOf("fava-dashboards" to "2.0.2"),
                canInstall = true,
                safeMode = false,
            ).isEmpty(),
        )
    }

    @Test
    fun `requiredPlugins accepts a module name that is not in the catalogue`() {
        val problems = requiredPluginProblems(
            requiredPlugins = listOf("fava_invest"),
            ledger = ledger(mapOf("fava_invest" to "No module named 'fava_invest'")),
            catalogue = dashboards,
            installed = emptyMap(),
            canInstall = true,
            safeMode = false,
        )
        assertEquals(1, problems.size)
        assertEquals("fava_invest", problems.single().module)
        assertNull(problems.single().catalogueId)
        assertFalse(problems.single().installable)
    }

    @Test
    fun `extension routes follow fava class naming`() {
        assertEquals("FavaDashboards", extensionRouteName("fava_dashboards"))
        assertEquals("FavaInvest", extensionRouteName("vendor.fava_invest"))
    }

    @Test
    fun `dashboards count as available only after loading without error`() {
        assertTrue(dashboardsExtensionLoaded(mapOf("fava_dashboards" to null)))
        assertFalse(dashboardsExtensionLoaded(mapOf("fava_dashboards" to "No module named 'yaml'")))
        assertFalse(dashboardsExtensionLoaded(emptyMap()))
    }

    @Test
    fun `unknown extension health is not reported as a missing plugin`() {
        val loading = ledger(healthComplete = false)
        assertNull(
            reportPluginProblem(
                page = "extension/FavaDashboards/",
                ledger = loading,
                catalogue = dashboards,
                installed = mapOf("fava-dashboards" to "2.0.2"),
                canInstall = true,
                safeMode = false,
            ),
        )
        assertTrue(
            requiredPluginProblems(
                requiredPlugins = listOf("fava-dashboards"),
                ledger = loading,
                catalogue = dashboards,
                installed = mapOf("fava-dashboards" to "2.0.2"),
                canInstall = true,
                safeMode = false,
            ).isEmpty(),
        )
    }

    @Test
    fun `an unknown health answer does not claim dashboards are loaded`() {
        assertFalse(dashboardsExtensionLoaded(emptyMap(), complete = false))
        assertFalse(dashboardsExtensionLoaded(mapOf("fava_dashboards" to null), complete = false))
    }
}