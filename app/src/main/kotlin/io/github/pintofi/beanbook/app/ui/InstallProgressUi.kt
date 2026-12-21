package io.github.pintofi.beanbook.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.plugins.CatalogueInstallProgress
import io.github.pintofi.beanbook.app.plugins.InstallStage
import io.github.pintofi.beanbook.app.ui.theme.Measure
import kotlin.math.roundToInt

/**
 * What a catalogue install is doing right now, in the words of the step that is actually
 * running: "Checking what it needs…", "Downloading…", "Restarting the engine…". One
 * "Installing…" over more than a minute of silence read as stuck.
 */
@Composable
fun installStageLine(progress: CatalogueInstallProgress, pluginName: String): String = when (progress.stage) {
    InstallStage.PREPARING -> stringResource(R.string.catalogue_stage_preparing)
    InstallStage.RESOLVING -> stringResource(R.string.catalogue_stage_resolving)
    InstallStage.DOWNLOADING_PLUGIN -> stringResource(
        R.string.catalogue_stage_downloading_plugin,
        progress.item.ifBlank { pluginName },
    )
    InstallStage.INSTALLING_PACKAGES -> stringResource(R.string.catalogue_stage_installing_packages)
    InstallStage.ACTIVATING -> stringResource(R.string.catalogue_stage_activating)
}

/**
 * The rule and the figure under it for an install in progress: a determinate bar once bytes are
 * counted, an indeterminate one while they are not, never a made-up percentage.
 */
@Composable
fun InstallProgressDetail(progress: CatalogueInstallProgress, modifier: Modifier = Modifier) {
    val fraction = progress.fraction
    val detail = installDetailLine(progress)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Measure.tight),
        horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
    ) {
        LedgerProgressRule(progress = fraction?.let { value -> { value } })
        if (detail.isNotBlank()) {
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

/** The line under the rule: what is being fetched or unpacked, how far along, or what the wait is. */
@Composable
private fun installDetailLine(progress: CatalogueInstallProgress): String {
    val context = LocalContext.current
    val fraction = progress.fraction
    return when (progress.stage) {
        InstallStage.DOWNLOADING_PLUGIN, InstallStage.INSTALLING_PACKAGES -> {
            val parts = mutableListOf<String>()
            if (progress.stage == InstallStage.INSTALLING_PACKAGES && progress.item.isNotBlank()) {
                parts += if (progress.count > 1) {
                    stringResource(R.string.catalogue_stage_item_of, progress.item, progress.index, progress.count)
                } else {
                    progress.item
                }
            }
            when {
                fraction != null -> parts += stringResource(R.string.catalogue_stage_percent, (fraction * 100).roundToInt())
                progress.doneBytes > 0L ->
                    parts += android.text.format.Formatter.formatShortFileSize(context, progress.doneBytes)
            }
            parts.joinToString(" · ")
        }
        InstallStage.ACTIVATING -> stringResource(R.string.catalogue_stage_activating_detail)
        else -> ""
    }
}