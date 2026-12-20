package io.github.pintofi.beanbook.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.ui.theme.Measure
import io.github.pintofi.beanbook.app.ui.theme.readableMeasureCentred

/**
 * Chooses what the Reports tab opens on for the current ledger.
 *
 * A radio list rather than a dropdown: there are only a handful of destinations and seeing all of
 * them, including the ledger's own default, is more useful than saving a few lines of height.
 */
@Composable
fun DefaultReportScreen(
    selected: DefaultReport,
    hasDashboards: Boolean,
    onSelect: (DefaultReport) -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = DefaultReport.entries.filter { it != DefaultReport.DASHBOARDS || hasDashboards }
    Column(modifier = modifier.verticalScroll(rememberScrollState())) {
        FolioPage(modifier = Modifier.readableMeasureCentred()) {
            FolioHeading(stringResource(R.string.default_report_heading))
            FolioGroup {
                options.forEach { option ->
                    item {
                        val title = stringResource(option.labelRes)
                        val detail = option.detailRes?.let { stringResource(it) }
                        val picked = option == selected
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = picked,
                                    role = Role.RadioButton,
                                    onClick = { if (!picked) onSelect(option) },
                                )
                                .padding(horizontal = Measure.indent, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = picked, onClick = null)
                            Column(modifier = Modifier.padding(start = 12.dp)) {
                                Text(title, style = MaterialTheme.typography.bodyLarge)
                                if (detail != null) {
                                    Text(
                                        detail,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            FolioNote(stringResource(R.string.default_report_note))
        }
    }
}