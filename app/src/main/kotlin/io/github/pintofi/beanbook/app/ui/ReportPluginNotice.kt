package io.github.pintofi.beanbook.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.plugins.CatalogueStatus
import io.github.pintofi.beanbook.app.ui.theme.Measure

/**
 * The Reports tab's replacement for a Fava 404 when the page's extension is not usable.
 *
 * Says which plugin the ledger needs, why it is unavailable, and the action that fixes it:
 * install here when the Expert edition can fetch it, or open Plugins for Safe mode and files.
 */
@Composable
fun ReportPluginProblemNotice(
    problem: ReportPluginProblem,
    plugins: PluginsUi,
    onInstall: () -> Unit,
    onOpenPlugins: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenNativeReport: (() -> Unit)? = null,
) {
    val catalogue = plugins.packages.catalogue
    val installing = (catalogue.status as? CatalogueStatus.Installing)?.id == problem.catalogueId
    val detail = when (problem.kind) {
        ReportPluginProblemKind.NOT_INSTALLED ->
            stringResource(R.string.report_plugin_missing_detail, problem.name)
        ReportPluginProblemKind.LOAD_FAILED -> if (problem.reason.isNullOrBlank()) {
            stringResource(R.string.report_plugin_not_loaded_detail, problem.name)
        } else {
            stringResource(R.string.report_plugin_failed_detail, problem.name, problem.reason)
        }
        ReportPluginProblemKind.SAFE_MODE ->
            stringResource(R.string.report_plugin_safe_mode_detail, problem.name)
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(Measure.gutter),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EmptyState(
            title = stringResource(R.string.report_plugin_problem_title),
            detail = detail,
            action = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Measure.tight),
                ) {
                    when {
                        problem.kind == ReportPluginProblemKind.NOT_INSTALLED &&
                            problem.installable &&
                            problem.catalogueId != null -> Button(
                            onClick = onInstall,
                            enabled = !installing,
                        ) {
                            if (installing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(Modifier.width(Measure.tight))
                            }
                            Text(
                                if (installing) {
                                    stringResource(R.string.report_plugin_installing)
                                } else {
                                    stringResource(R.string.report_plugin_install, problem.name)
                                },
                            )
                        }

                        problem.kind == ReportPluginProblemKind.SAFE_MODE -> Button(
                            onClick = { plugins.onSetSafeMode(false) },
                        ) {
                            Text(stringResource(R.string.report_plugin_disable_safe_mode))
                        }
                    }
                    OutlinedButton(onClick = onOpenPlugins) {
                        Text(stringResource(R.string.report_plugin_open_plugins))
                    }
                    if (onOpenNativeReport != null) {
                        TextButton(onClick = onOpenNativeReport) {
                            Text(stringResource(R.string.report_plugin_use_native))
                        }
                    }
                }
            },
        )
        catalogue.message?.takeIf { it.isNotBlank() }?.let { message ->
            Spacer(Modifier.height(Measure.gap))
            StatusLine(message)
        }
    }
}

/**
 * A compact reminder above otherwise working reports when `.beanbook-sync.json` declares a
 * plugin that is not ready on this device.
 */
@Composable
fun RequiredPluginsBanner(
    problems: List<ReportPluginProblem>,
    plugins: PluginsUi,
    onInstall: (ReportPluginProblem) -> Unit,
    onOpenPlugins: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (problems.isEmpty()) return
    val catalogue = plugins.packages.catalogue
    val names = problems.joinToString(", ") { it.name }
    Notice(NoticeTone.ATTENTION, modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.report_plugin_declared_title),
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            stringResource(R.string.report_plugin_declared_detail, names),
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Measure.tight)) {
            val only = problems.singleOrNull()
            if (
                only != null &&
                only.kind == ReportPluginProblemKind.NOT_INSTALLED &&
                only.installable &&
                only.catalogueId != null
            ) {
                val installing = (catalogue.status as? CatalogueStatus.Installing)?.id == only.catalogueId
                TextButton(onClick = { onInstall(only) }, enabled = !installing) {
                    Text(
                        if (installing) {
                            stringResource(R.string.report_plugin_installing)
                        } else {
                            stringResource(R.string.report_plugin_install, only.name)
                        },
                    )
                }
            }
            TextButton(onClick = onOpenPlugins) {
                Text(stringResource(R.string.report_plugin_open_plugins))
            }
        }
    }
}