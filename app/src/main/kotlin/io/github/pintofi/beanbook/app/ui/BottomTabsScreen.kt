package io.github.pintofi.beanbook.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.Surface as AppSurface
import io.github.pintofi.beanbook.app.ui.theme.Measure
import io.github.pintofi.beanbook.app.ui.theme.readableMeasureCentred

/**
 * Configures the ledger's bottom navigation.
 *
 * Built-in tabs can be reordered or removed (More stays as the way back here), and custom tabs can
 * open a standard report or a specific fava-dashboards page. The bar holds five destinations, so
 * adding a sixth is refused with an explanation rather than squeezing labels until they clip.
 */
@Composable
fun BottomTabsScreen(
    tabs: List<BottomTab>,
    defaultReport: DefaultReport,
    hasDashboards: Boolean,
    onDefaultReport: (DefaultReport) -> Unit,
    onTabsChange: (List<BottomTab>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val current = remember(tabs) { BottomTabs.sanitize(tabs) }
    val hiddenBuiltins = remember(current) {
        AppSurface.entries.filter { surface ->
            surface != AppSurface.MORE && current.none { it.builtin == surface }
        }
    }
    val full = current.size >= BottomTabs.MAX_TABS
    val defaultReportLabel = stringResource(defaultReport.labelRes)
    var editing by remember { mutableStateOf<BottomTab?>(null) }
    var editingExisting by remember { mutableStateOf(false) }
    var pickingDefaultReport by remember { mutableStateOf(false) }
    var confirmingReset by remember { mutableStateOf(false) }

    Column(modifier = modifier.verticalScroll(rememberScrollState())) {
        FolioPage(modifier = Modifier.readableMeasureCentred()) {
            FolioHeading(stringResource(R.string.bottom_tabs_shown))
            FolioGroup {
                current.forEachIndexed { index, tab ->
                    item {
                        val movable = tab.builtin != AppSurface.MORE
                        val lastMovable = current.indexOfLast { it.builtin != AppSurface.MORE }
                        val title = if (tab.builtin != null) {
                            stringResource(tab.builtin.labelRes)
                        } else {
                            tab.label
                        }
                        TabConfigRow(
                            tab = tab,
                            title = title,
                            detail = tabDetail(tab, defaultReportLabel),
                            canMoveUp = movable && index > 0,
                            canMoveDown = movable && index < lastMovable,
                            onMoveUp = { onTabsChange(BottomTabs.move(current, tab.id, -1)) },
                            onMoveDown = { onTabsChange(BottomTabs.move(current, tab.id, 1)) },
                            onRemove = { onTabsChange(BottomTabs.remove(current, tab.id)) },
                            onEdit = when {
                                tab.isCustom -> ({ editingExisting = true; editing = tab })
                                tab.builtin == AppSurface.REPORTS -> ({ pickingDefaultReport = true })
                                else -> null
                            },
                            editLabel = when {
                                tab.isCustom -> stringResource(R.string.bottom_tabs_editor_title)
                                tab.builtin == AppSurface.REPORTS -> stringResource(R.string.bottom_tabs_default_report_title)
                                else -> null
                            },
                        )
                    }
                }
            }
            if (full) {
                FolioNote(stringResource(R.string.bottom_tabs_full))
            }

            if (hiddenBuiltins.isNotEmpty()) {
                FolioHeading(stringResource(R.string.bottom_tabs_hidden))
                FolioGroup {
                    hiddenBuiltins.forEach { surface ->
                        item {
                            val title = stringResource(surface.labelRes)
                            FolioRow(
                                title = title,
                                detail = stringResource(R.string.bottom_tabs_builtin_detail),
                                icon = surface.icon,
                                trailing = {
                                    TextButton(
                                        onClick = {
                                            BottomTabs.add(current, BottomTabs.builtin(surface))?.let(onTabsChange)
                                        },
                                        enabled = !full,
                                    ) {
                                        Text(stringResource(R.string.bottom_tabs_restore))
                                    }
                                },
                                describe = stringResource(R.string.bottom_tabs_restore_cd, title),
                            )
                        }
                    }
                }
            }

            FolioHeading(stringResource(R.string.bottom_tabs_heading))
            FolioGroup {
                item {
                    FolioRow(
                        title = stringResource(R.string.bottom_tabs_add),
                        detail = stringResource(R.string.bottom_tabs_add_detail),
                        icon = Icons.Outlined.Add,
                        onClick = if (full) null else ({
                            editingExisting = false
                            editing = BottomTabs.newCustom("", TabIcon.TRENDING_UP.key, "")
                        }),
                        enabled = !full,
                        opens = !full,
                    )
                }
                item {
                    FolioRow(
                        title = stringResource(R.string.bottom_tabs_reset),
                        icon = Icons.Outlined.SettingsBackupRestore,
                        onClick = { confirmingReset = true },
                        opens = true,
                    )
                }
            }
            FolioNote(stringResource(R.string.bottom_tabs_note))
        }
    }

    editing?.let { initial ->
        CustomTabEditorDialog(
            initial = initial,
            isExisting = editingExisting,
            hasDashboards = hasDashboards,
            onDismiss = { editing = null },
            onSave = { edited ->
                val next = if (editingExisting) {
                    BottomTabs.replace(current, edited)
                } else {
                    BottomTabs.add(current, edited) ?: current
                }
                onTabsChange(next)
                editing = null
            },
            onDelete = if (editingExisting) {
                {
                    onTabsChange(BottomTabs.remove(current, initial.id))
                    editing = null
                }
            } else {
                null
            },
        )
    }

    if (pickingDefaultReport) {
        DefaultReportPickerDialog(
            selected = defaultReport,
            hasDashboards = hasDashboards,
            onSelect = {
                onDefaultReport(it)
                pickingDefaultReport = false
            },
            onDismiss = { pickingDefaultReport = false },
        )
    }

    if (confirmingReset) {
        AlertDialog(
            onDismissRequest = { confirmingReset = false },
            title = { Text(stringResource(R.string.bottom_tabs_reset_title)) },
            text = { Text(stringResource(R.string.bottom_tabs_reset_message)) },
            confirmButton = {
                Button(
                    onClick = {
                        onTabsChange(BottomTabs.DEFAULT)
                        confirmingReset = false
                    },
                ) { Text(stringResource(R.string.bottom_tabs_reset)) }
            },
            dismissButton = {
                OutlinedButton(onClick = { confirmingReset = false }) {
                    Text(stringResource(R.string.bottom_tabs_cancel))
                }
            },
        )
    }
}

@Composable
private fun tabDetail(tab: BottomTab, defaultReportLabel: String): String {
    if (tab.builtin == AppSurface.REPORTS) {
        return stringResource(R.string.bottom_tabs_opens, defaultReportLabel)
    }
    if (tab.builtin != null) return stringResource(R.string.bottom_tabs_builtin_detail)
    val dashboardId = BottomTabs.dashboardId(tab.reportPath)
    if (dashboardId != null) {
        return stringResource(R.string.bottom_tabs_dashboard_opens, dashboardId)
    }
    val report = DefaultReport.entries.firstOrNull { it.path == tab.reportPath }
    val label = if (report != null) stringResource(report.labelRes) else tab.reportPath
    return stringResource(R.string.bottom_tabs_opens, label)
}

@Composable
private fun TabConfigRow(
    tab: BottomTab,
    title: String,
    detail: String,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
    onEdit: (() -> Unit)?,
    editLabel: String?,
) {
    Column(Modifier.fillMaxWidth()) {
        val editable = onEdit != null
        val editModifier = if (onEdit != null) {
            Modifier.clickable(role = Role.Button, onClick = onEdit)
        } else {
            Modifier
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(editModifier)
                .heightIn(min = 64.dp)
                .padding(horizontal = Measure.indent, vertical = Measure.gap)
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FolioBadge(tab.iconVector())
            Spacer(Modifier.width(Measure.indent))
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (editable) {
                Spacer(Modifier.width(Measure.snug))
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = editLabel,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = Measure.indent, end = Measure.indent)
                .padding(bottom = 2.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (tab.builtin == AppSurface.MORE) {
                Text(
                    stringResource(R.string.bottom_tabs_more_locked),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            } else {
                val compact = PaddingValues(horizontal = 8.dp)
                TextButton(onClick = onMoveUp, enabled = canMoveUp, contentPadding = compact) {
                    Text(stringResource(R.string.bottom_tabs_move_up))
                }
                TextButton(onClick = onMoveDown, enabled = canMoveDown, contentPadding = compact) {
                    Text(stringResource(R.string.bottom_tabs_move_down))
                }
                TextButton(onClick = onRemove, contentPadding = compact) {
                    Text(stringResource(R.string.bottom_tabs_remove))
                }
            }
        }
    }
}

private sealed interface TabTarget {
    data class Standard(val report: DefaultReport) : TabTarget
    data object Dashboard : TabTarget
}

@Composable
private fun CustomTabEditorDialog(
    initial: BottomTab,
    isExisting: Boolean,
    hasDashboards: Boolean,
    onDismiss: () -> Unit,
    onSave: (BottomTab) -> Unit,
    onDelete: (() -> Unit)?,
) {
    val initialDashboard = remember(initial.id) { BottomTabs.dashboardId(initial.reportPath) }
    var name by remember(initial.id) { mutableStateOf(initial.label) }
    var iconKey by remember(initial.id) { mutableStateOf(TabIcon.fromKey(initial.iconKey).key) }
    var target by remember(initial.id) {
        mutableStateOf<TabTarget>(
            if (initialDashboard != null) {
                TabTarget.Dashboard
            } else {
                TabTarget.Standard(
                    DefaultReport.entries.firstOrNull {
                        it != DefaultReport.LEDGER_DEFAULT && it.path == initial.reportPath
                    } ?: DefaultReport.INCOME_STATEMENT,
                )
            },
        )
    }
    var dashboardInput by remember(initial.id) { mutableStateOf(initialDashboard.orEmpty()) }
    var errorRes by remember(initial.id) { mutableStateOf<Int?>(null) }

    val chosenStandard = (target as? TabTarget.Standard)?.report
    val standardOptions = DefaultReport.entries.filter { report ->
        report != DefaultReport.LEDGER_DEFAULT &&
            (report != DefaultReport.DASHBOARDS || hasDashboards || report == chosenStandard)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .padding(20.dp)
                .fillMaxWidth()
                .widthIn(max = 520.dp),
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.bottom_tabs_editor_title),
                    style = MaterialTheme.typography.titleLarge,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; errorRes = null },
                    label = { Text(stringResource(R.string.bottom_tabs_editor_name)) },
                    placeholder = { Text(stringResource(R.string.bottom_tabs_editor_name_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.bottom_tabs_editor_icon),
                    style = MaterialTheme.typography.titleSmall,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TabIcon.entries.forEach { icon ->
                        val chosen = icon.key == iconKey
                        val label = stringResource(icon.labelRes)
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .selectable(
                                    selected = chosen,
                                    role = Role.RadioButton,
                                    onClick = { iconKey = icon.key },
                                )
                                .background(
                                    if (chosen) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                                )
                                .semantics {
                                    contentDescription = label
                                    this.selected = chosen
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                icon.icon,
                                contentDescription = null,
                                tint = if (chosen) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                }
                Text(
                    stringResource(R.string.bottom_tabs_editor_page),
                    style = MaterialTheme.typography.titleSmall,
                )
                Column {
                    standardOptions.forEach { report ->
                        val title = stringResource(report.labelRes)
                        val detail = report.detailRes?.let { stringResource(it) }
                        ChoiceRow(
                            title = title,
                            detail = detail,
                            selected = chosenStandard == report,
                            onClick = { target = TabTarget.Standard(report); errorRes = null },
                        )
                    }
                    ChoiceRow(
                        title = stringResource(R.string.bottom_tabs_editor_dashboard),
                        detail = null,
                        selected = target is TabTarget.Dashboard,
                        onClick = { target = TabTarget.Dashboard; errorRes = null },
                    )
                }
                if (target is TabTarget.Dashboard) {
                    OutlinedTextField(
                        value = dashboardInput,
                        onValueChange = { dashboardInput = it; errorRes = null },
                        label = { Text(stringResource(R.string.bottom_tabs_editor_dashboard_id)) },
                        placeholder = { Text(stringResource(R.string.bottom_tabs_editor_dashboard_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.bottom_tabs_editor_dashboard_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                errorRes?.let { error ->
                    Text(
                        stringResource(error),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isExisting && onDelete != null) {
                        TextButton(onClick = onDelete) {
                            Text(stringResource(R.string.bottom_tabs_remove))
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.bottom_tabs_cancel))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val cleanName = name.trim()
                            if (cleanName.isEmpty()) {
                                errorRes = R.string.bottom_tabs_editor_name_missing
                                return@Button
                            }
                            val path = when (val picked = target) {
                                is TabTarget.Standard -> {
                                    if (picked.report.path.isBlank()) {
                                        errorRes = R.string.bottom_tabs_editor_page_missing
                                        return@Button
                                    }
                                    picked.report.path
                                }
                                is TabTarget.Dashboard -> {
                                    val id = BottomTabs.normalizeDashboardId(dashboardInput)
                                    if (id.isEmpty()) {
                                        errorRes = R.string.bottom_tabs_editor_dashboard_missing
                                        return@Button
                                    }
                                    BottomTabs.dashboardPath(id)
                                }
                            }
                            onSave(
                                initial.copy(
                                    label = cleanName,
                                    iconKey = iconKey,
                                    reportPath = path,
                                ),
                            )
                        },
                    ) {
                        Text(stringResource(R.string.bottom_tabs_save))
                    }
                }
            }
        }
    }
}

@Composable
private fun DefaultReportPickerDialog(
    selected: DefaultReport,
    hasDashboards: Boolean,
    onSelect: (DefaultReport) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .padding(20.dp)
                .fillMaxWidth()
                .widthIn(max = 520.dp),
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.bottom_tabs_default_report_title),
                    style = MaterialTheme.typography.titleLarge,
                )
                DefaultReport.entries
                    .filter { it != DefaultReport.DASHBOARDS || hasDashboards }
                    .forEach { option ->
                        ChoiceRow(
                            title = stringResource(option.labelRes),
                            detail = option.detailRes?.let { stringResource(it) },
                            selected = option == selected,
                            onClick = { onSelect(option) },
                        )
                    }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.bottom_tabs_cancel))
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceRow(
    title: String,
    detail: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 12.dp)) {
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