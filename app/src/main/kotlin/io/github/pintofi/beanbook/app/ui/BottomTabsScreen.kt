package io.github.pintofi.beanbook.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.Surface as AppSurface
import io.github.pintofi.beanbook.app.ui.theme.BeanbookShape
import io.github.pintofi.beanbook.app.ui.theme.Measure
import io.github.pintofi.beanbook.app.ui.theme.readableMeasureCentred
import kotlin.math.roundToInt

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
    mode: TabsMode = TabsMode.CUSTOM,
    hasLedgerConfig: Boolean = false,
    ledgerConfigError: String? = null,
    onModeChange: (TabsMode) -> Unit = {},
    onDefaultReport: (DefaultReport) -> Unit,
    onTabsChange: (List<BottomTab>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val editable = mode == TabsMode.CUSTOM || mode == TabsMode.GLOBAL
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

    // The dragged order is kept locally until drop, so a half-finished gesture never reaches
    // storage (and a cancelled gesture snaps straight back to what was saved).
    val haptics = LocalHapticFeedback.current
    val rowHeights = remember { mutableMapOf<String, Float>() }
    var dragPreview by remember { mutableStateOf<List<BottomTab>?>(null) }
    var dragTabId by remember { mutableStateOf<String?>(null) }
    var dragStartIndex by remember { mutableIntStateOf(-1) }
    var dragTargetIndex by remember { mutableIntStateOf(-1) }
    var dragTotalY by remember { mutableFloatStateOf(0f) }
    var dragRowHeight by remember { mutableFloatStateOf(0f) }
    val displayed = dragPreview ?: current

    fun beginDrag(tab: BottomTab) {
        if (dragTabId != null || tab.builtin == AppSurface.MORE) return
        val start = current.indexOfFirst { it.id == tab.id }
        if (start < 0) return
        dragTabId = tab.id
        dragStartIndex = start
        dragTargetIndex = start
        dragTotalY = 0f
        dragRowHeight = rowHeights[tab.id]?.takeIf { it > 0f } ?: 1f
        dragPreview = current
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    fun dragBy(tabId: String, deltaY: Float) {
        if (dragTabId != tabId) return
        val lastMovable = current.indexOfLast { it.builtin != AppSurface.MORE }
        val minY = -dragStartIndex * dragRowHeight
        val maxY = (lastMovable - dragStartIndex) * dragRowHeight
        dragTotalY = (dragTotalY + deltaY).coerceIn(minY, maxY)
        val shift = if (dragRowHeight > 0f) (dragTotalY / dragRowHeight).roundToInt() else 0
        val target = (dragStartIndex + shift).coerceIn(0, lastMovable)
        if (target != dragTargetIndex) {
            dragTargetIndex = target
            dragPreview = BottomTabs.moveTo(current, tabId, target)
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    fun finishDrag(commit: Boolean) {
        val preview = dragPreview
        if (commit && preview != null && preview != current) onTabsChange(preview)
        dragTabId = null
        dragPreview = null
        dragStartIndex = -1
        dragTargetIndex = -1
        dragTotalY = 0f
        dragRowHeight = 0f
    }

    Column(modifier = modifier.verticalScroll(rememberScrollState())) {
        FolioPage(modifier = Modifier.readableMeasureCentred()) {
            FolioHeading(stringResource(R.string.bottom_tabs_source_heading))
            FolioGroup {
                TabsMode.entries.forEach { option ->
                    item {
                        val selected = option == mode
                        FolioRow(
                            title = stringResource(modeTitle(option)),
                            detail = stringResource(modeDetail(option)),
                            onClick = if (selected) null else ({ onModeChange(option) }),
                            trailing = { RadioButton(selected = selected, onClick = null) },
                        )
                    }
                }
            }
            when (mode) {
                TabsMode.LEDGER -> {
                    if (ledgerConfigError != null) {
                        FolioNote(stringResource(R.string.bottom_tabs_ledger_error, ledgerConfigError))
                    } else if (!hasLedgerConfig) {
                        FolioNote(stringResource(R.string.bottom_tabs_ledger_missing))
                    } else {
                        FolioNote(stringResource(R.string.bottom_tabs_ledger_present))
                    }
                    FolioNote(stringResource(R.string.bottom_tabs_ledger_readonly))
                }
                TabsMode.CUSTOM -> FolioNote(stringResource(R.string.bottom_tabs_note))
                TabsMode.DEFAULT -> FolioNote(stringResource(R.string.bottom_tabs_default_note))
                TabsMode.GLOBAL -> FolioNote(stringResource(R.string.bottom_tabs_global_note))
            }

            FolioHeading(stringResource(R.string.bottom_tabs_shown))
            if (!editable) {
                FolioGroup {
                    current.forEach { tab ->
                        item {
                            val title = if (tab.builtin != null) {
                                stringResource(tab.builtin.labelRes)
                            } else {
                                tab.label
                            }
                            FolioRow(
                                title = title,
                                detail = tabDetail(tab, defaultReportLabel),
                                icon = tab.iconVector(),
                            )
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(Measure.seam),
                ) {
                    displayed.forEachIndexed { index, tab ->
                        key(tab.id) {
                            val movable = tab.builtin != AppSurface.MORE
                            val lastMovable = displayed.indexOfLast { it.builtin != AppSurface.MORE }
                            val dragging = dragTabId == tab.id
                            val translation = if (dragging) {
                                dragTotalY - (dragTargetIndex - dragStartIndex) * dragRowHeight
                            } else {
                                0f
                            }
                            val title = if (tab.builtin != null) {
                                stringResource(tab.builtin.labelRes)
                            } else {
                                tab.label
                            }
                            Surface(
                                shape = BeanbookShape.Folio.at(index, displayed.size),
                                color = folioContainer(),
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                shadowElevation = if (dragging) 8.dp else 0.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .zIndex(if (dragging) 1f else 0f)
                                    .graphicsLayer {
                                        translationY = translation
                                        val scale = if (dragging) 1.015f else 1f
                                        scaleX = scale
                                        scaleY = scale
                                    },
                            ) {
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
                                    onDragStart = if (movable) ({ beginDrag(tab) }) else null,
                                    onDrag = if (movable) ({ delta -> dragBy(tab.id, delta) }) else null,
                                    onDragEnd = { finishDrag(true) },
                                    onDragCancel = { finishDrag(false) },
                                    onHeightMeasured = { height -> rowHeights[tab.id] = height },
                                )
                            }
                        }
                    }
                }
                if (displayed.any { it.builtin != AppSurface.MORE }) {
                    FolioNote(stringResource(R.string.bottom_tabs_drag_hint))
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
            }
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

@androidx.annotation.StringRes
private fun modeTitle(mode: TabsMode): Int = when (mode) {
    TabsMode.LEDGER -> R.string.bottom_tabs_source_ledger
    TabsMode.CUSTOM -> R.string.bottom_tabs_source_custom
    TabsMode.DEFAULT -> R.string.bottom_tabs_source_default
    TabsMode.GLOBAL -> R.string.bottom_tabs_source_global
}

@androidx.annotation.StringRes
private fun modeDetail(mode: TabsMode): Int = when (mode) {
    TabsMode.LEDGER -> R.string.bottom_tabs_source_ledger_detail
    TabsMode.CUSTOM -> R.string.bottom_tabs_source_custom_detail
    TabsMode.DEFAULT -> R.string.bottom_tabs_source_default_detail
    TabsMode.GLOBAL -> R.string.bottom_tabs_source_global_detail
}

@Composable
private fun tabDetail(tab: BottomTab, defaultReportLabel: String): String {
    if (tab.builtin == AppSurface.MORE) {
        return stringResource(R.string.bottom_tabs_more_detail)
    }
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
    onDragStart: (() -> Unit)?,
    onDrag: ((Float) -> Unit)?,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onHeightMeasured: (Float) -> Unit,
) {
    val movable = tab.builtin != AppSurface.MORE
    val editable = onEdit != null
    val startState = rememberUpdatedState(onDragStart)
    val dragState = rememberUpdatedState(onDrag)
    val endState = rememberUpdatedState(onDragEnd)
    val cancelState = rememberUpdatedState(onDragCancel)
    val contentDrag = if (movable) {
        Modifier.pointerInput(tab.id) {
            detectDragGesturesAfterLongPress(
                onDragStart = { startState.value?.invoke() },
                onDrag = { change, amount ->
                    change.consume()
                    dragState.value?.invoke(amount.y)
                },
                onDragEnd = { endState.value() },
                onDragCancel = { cancelState.value() },
            )
        }
    } else {
        Modifier
    }
    val handleDrag = if (movable) {
        Modifier.pointerInput(tab.id) {
            detectDragGestures(
                onDragStart = { startState.value?.invoke() },
                onDrag = { change, amount ->
                    change.consume()
                    dragState.value?.invoke(amount.y)
                },
                onDragEnd = { endState.value() },
                onDragCancel = { cancelState.value() },
            )
        }
    } else {
        Modifier
    }
    val moveUpLabel = stringResource(R.string.bottom_tabs_move_up)
    val moveDownLabel = stringResource(R.string.bottom_tabs_move_down)
    val accessibilityActions = buildList {
        if (canMoveUp) add(CustomAccessibilityAction(moveUpLabel) { onMoveUp(); true })
        if (canMoveDown) add(CustomAccessibilityAction(moveDownLabel) { onMoveDown(); true })
    }
    val dragLabel = stringResource(R.string.bottom_tabs_drag_handle_cd, title)
    val removeLabel = stringResource(R.string.bottom_tabs_remove_cd, title)
    val lockedLabel = stringResource(R.string.bottom_tabs_more_locked)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { onHeightMeasured(it.height.toFloat()) }
            .heightIn(min = 72.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 72.dp)
                .then(contentDrag)
                .then(if (onEdit != null) Modifier.clickable(role = Role.Button, onClick = onEdit) else Modifier)
                .semantics(mergeDescendants = true) {
                    customActions = accessibilityActions
                }
                .padding(start = Measure.indent, end = Measure.snug, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FolioBadge(tab.iconVector())
            Spacer(Modifier.width(Measure.indent))
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
        if (tab.builtin == AppSurface.MORE) {
            Icon(
                Icons.Outlined.Lock,
                contentDescription = lockedLabel,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, end = Measure.indent),
            )
        } else {
            IconButton(onClick = onRemove) {
                Icon(
                    Icons.Outlined.DeleteOutline,
                    contentDescription = removeLabel,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box(
                modifier = Modifier
                    .size(width = 48.dp, height = 72.dp)
                    .then(handleDrag)
                    .semantics { contentDescription = dragLabel },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.DragHandle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private sealed interface TabTarget {
    data class Standard(val report: DefaultReport) : TabTarget
    data object Dashboard : TabTarget
}

@OptIn(ExperimentalLayoutApi::class)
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
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    maxItemsInEachRow = 6,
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