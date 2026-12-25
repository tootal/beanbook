package io.github.pintofi.beanbook.app

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.compose.material3.OutlinedButton
import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.pintofi.beanbook.core.domain.LedgerSnapshot
import io.github.pintofi.beanbook.core.engine.EngineStatus
import io.github.pintofi.beanbook.app.ui.theme.BeancountTheme
import io.github.pintofi.beanbook.app.ui.theme.Measure
import io.github.pintofi.beanbook.app.ui.theme.readableMeasureCentred
import io.github.pintofi.beanbook.app.ui.RuledColumn
import io.github.pintofi.beanbook.app.ui.NoticeTone
import io.github.pintofi.beanbook.app.ui.Notice
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.remember
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.Strings
// The smaller pieces the shell is built from: the rail and top bar, the banners, and the
// states a surface falls back to. Split out of MainActivity.kt; see LedgerApp.kt.
/**
 * Why the remote reports are not on screen.
 *
 * A WebView that refuses a load shows a blank white page, which is indistinguishable from a
 * server with nothing to say. This is the difference.
 */
@Composable
internal fun RemoteReportProblem(message: String, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
    ) {
        androidx.compose.material3.Text(
            stringResource(R.string.reports_load_failed),
            style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
        )
        androidx.compose.material3.Text(
            message,
            style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
        )
    }
}

/** Which of the three layouts in docs/ux.md §7 the current window calls for. */
internal enum class PaneLayout { COMPACT, MEDIUM, EXPANDED }

/**
 * The app bar: whose ledger this is, and whether it is healthy.
 *
 * ux.md §2 asks for project name and health here, and the reason is that neither was
 * anywhere before — the open project's name appeared only inside the Projects screen, so
 * anyone with two ledgers had no way to tell at a glance which one they were adding an
 * entry to.
 *
 * Inside More it doubles as a section header with a back arrow, because a list you cannot
 * get back to is a list you visit once.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun LedgerTopBar(
    projectName: String,
    health: String?,
    sectionTitle: String?,
    onBack: () -> Unit,
    onSwitchProject: () -> Unit,
    /**
     * Whether the entry form is what is on screen.
     *
     * The form is a task, not a destination: it is opened by the action button, it has no
     * place in the bar of destinations, and the way out of it is a close, not a step back
     * through a hierarchy. Material calls this a full-screen dialog, and the difference from
     * a section is exactly the icon in this corner -- a cross closes something you opened,
     * an arrow walks back through where you have been.
     */
    adding: Boolean = false,
    /** The form is open on an entry already in the file. */
    editing: Boolean = false,
    /** Whether the rule beside the name says "in balance" ([ledgerHealthy]). */
    healthy: Boolean = health?.contains(Strings.get(R.string.health_no_errors)) == true,
    /** Ledger errors plus failed report extensions; zero hides the error details button. */
    attentionCount: Int = 0,
    /** Opens the ledger error details page; null hides the button. */
    onOpenErrors: (() -> Unit)? = null,
    /** Opens the entry form from the + menu; null leaves New entry out of the menu. */
    onAddEntry: (() -> Unit)? = null,
    /** Shares the diagnostics report directly from the Diagnostics row; null leaves it out. */
    onShareDiagnostics: (() -> Unit)? = null,
    /** Opens Diagnostics from the + menu; null leaves the row out of the menu. */
    onOpenDiagnostics: (() -> Unit)? = null,
    /**
     * On Reports the mark at the far left opens Fava's own navigation drawer instead of
     * switching ledgers. Null everywhere else, where the mark stays part of the ledger
     * switcher as before.
     */
    onOpenReportsMenu: (() -> Unit)? = null,
    /**
     * The filter button sits left of +: on Reports it opens Fava's half-screen filter panel,
     * and on Home, Journal and Balances it opens the shared ledger filters sheet. Null on
     * every other surface.
     */
    onOpenFilters: (() -> Unit)? = null,
    /** Adds the ledger sync row to the + menu when GitHub sync is configured. */
    githubSync: io.github.pintofi.beanbook.app.ui.GitHubSyncUi? = null,
    /** Opens the GitHub Sync settings page from the ledger sync row. */
    onOpenGitHubSync: (() -> Unit)? = null,
    /** Opens the About page from the bottom row of the + menu. */
    onOpenAbout: (() -> Unit)? = null,
) {
    androidx.compose.material3.TopAppBar(
        // The band: a tint one step off the paper, so the chrome reads as a strip laid over
        // the page rather than as more page. The rule below starts here and continues
        // down the surface, which is what ties the chrome to the ledger under it.
        colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
        ),
        title = {
            // The name of the open ledger *is* the control that switches it. A separate
            // "Switch" button said the same thing twice -- the name, and a word meaning
            // "change the name" -- and spent the right-hand corner of every screen on it.
            // The caret is what says the title is a control; the description says what
            // tapping it does, so nothing depends on noticing the caret.
            val switchable = !adding && sectionTitle == null
            val switchCd = stringResource(R.string.nav_switch_ledger_cd, projectName)
            val reportsMenuCd = stringResource(R.string.nav_reports_menu_cd)
            val reportsMenuAction = onOpenReportsMenu
            val titleBlock: @Composable (Modifier) -> Unit = { titleModifier ->
                LedgerTitleBlock(
                    projectName = projectName,
                    health = health,
                    switchable = switchable,
                    editing = editing,
                    adding = adding,
                    sectionTitle = sectionTitle,
                    modifier = titleModifier,
                )
            }
            if (switchable && reportsMenuAction != null) {
                // On Reports the two rules are the menu button; the ledger name and its
                // caret remain the switcher beside it. Splitting the press targets keeps
                // the old whole-row switch on every other surface and stops Reports from
                // confusing "open the report menu" with "switch ledgers".
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier
                            .width(40.dp)
                            .heightIn(min = 48.dp)
                            .clip(io.github.pintofi.beanbook.app.ui.theme.BeanbookShape.control)
                            .clickable(role = Role.Button, onClick = reportsMenuAction)
                            .padding(start = 8.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = reportsMenuCd
                            },
                        contentAlignment = androidx.compose.ui.Alignment.CenterStart,
                    ) {
                        HealthRule(healthy = healthy, describe = false)
                    }
                    Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clip(io.github.pintofi.beanbook.app.ui.theme.BeanbookShape.control)
                            .clickable(role = Role.Button, onClick = onSwitchProject)
                            .heightIn(min = 48.dp)
                            .padding(end = 8.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = switchCd
                            },
                    ) {
                        titleBlock(Modifier.weight(1f, fill = false))
                        Icon(
                            Icons.Filled.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
            } else {
                Row(
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    modifier = if (switchable) {
                        Modifier
                            .clip(io.github.pintofi.beanbook.app.ui.theme.BeanbookShape.control)
                            .clickable(role = Role.Button, onClick = onSwitchProject)
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 8.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = switchCd
                            }
                    } else {
                        Modifier
                    },
                ) {
                    // The rule, in the chrome. Two rules where the ledger is healthy and one
                    // where it is not: the same vocabulary as the mark beside an entry, so the
                    // shape says "in balance" before the words under it are read.
                    if (switchable) {
                        HealthRule(healthy = healthy)
                        androidx.compose.foundation.layout.Spacer(Modifier.width(12.dp))
                    }
                    titleBlock(Modifier.weight(1f, fill = false))
                    if (switchable) {
                        Icon(
                            Icons.Filled.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
            }
        },
        navigationIcon = {
            // The corner changes with the page rather than a frame before it: a cross for a
            // form you opened, an arrow for a section you walked into, and nothing at the top
            // level. Cross-fades in place, because the two icons mean different things and
            // sliding one into the other would imply they were the same control.
            io.github.pintofi.beanbook.app.ui.LedgerContent(
                targetState = when {
                    adding -> NavigationAffordance.CLOSE
                    sectionTitle != null -> NavigationAffordance.BACK
                    else -> NavigationAffordance.NONE
                },
                label = stringResource(R.string.navigationicon),
                move = { _, _ -> io.github.pintofi.beanbook.app.ui.Move.none },
            ) { affordance ->
                val closeEntryCd = stringResource(R.string.nav_close_entry_cd)
                val backMoreCd = stringResource(R.string.nav_back_to_more_cd)
                when (affordance) {
                    NavigationAffordance.CLOSE -> IconButton(
                        onClick = onBack,
                        modifier = Modifier.semantics {
                            contentDescription = closeEntryCd
                        },
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = null)
                    }

                    // An arrow, which is what a person expects in this corner. AutoMirrored,
                    // so it points the other way in a right-to-left layout.
                    NavigationAffordance.BACK -> IconButton(
                        onClick = onBack,
                        modifier = Modifier.semantics { contentDescription = backMoreCd },
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }

                    NavigationAffordance.NONE -> Unit
                }
            }
        },
        actions = {
            val openErrors = onOpenErrors
            if (openErrors != null && attentionCount > 0) {
                val errorCd = stringResource(R.string.error_page_open_cd, attentionCount)
                IconButton(
                    onClick = openErrors,
                    modifier = Modifier.semantics { contentDescription = errorCd },
                ) {
                    androidx.compose.material3.BadgedBox(
                        badge = {
                            androidx.compose.material3.Badge(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ) {
                                Text(errorBadgeLabel(attentionCount))
                            }
                        },
                    ) {
                        Icon(
                            Icons.Filled.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            val openFilters = onOpenFilters
            if (openFilters != null) {
                val filtersCd = if (onOpenReportsMenu != null) {
                    stringResource(R.string.nav_reports_filters_cd)
                } else {
                    val active = io.github.pintofi.beanbook.app.ui.activeFilterCount()
                    if (active == 0) {
                        stringResource(R.string.filters_cd_none)
                    } else {
                        stringResource(R.string.filters_cd_active, active)
                    }
                }
                IconButton(
                    onClick = openFilters,
                    modifier = Modifier.semantics { contentDescription = filtersCd },
                ) {
                    Icon(Icons.Filled.FilterList, contentDescription = null)
                }
            }
            if (onAddEntry != null || onOpenDiagnostics != null || onShareDiagnostics != null ||
                githubSync?.state?.isConfigured == true || onOpenAbout != null
            ) {
                TopBarMenuAction(
                    onAddEntry = onAddEntry,
                    onOpenDiagnostics = onOpenDiagnostics,
                    onShareDiagnostics = onShareDiagnostics,
                    githubSync = githubSync,
                    onOpenGitHubSync = onOpenGitHubSync,
                    onOpenAbout = onOpenAbout,
                )
            }
        },
    )
}

/** The ledger name, its health line and the section title animation, shared by both title layouts. */
@Composable
private fun LedgerTitleBlock(
    projectName: String,
    health: String?,
    switchable: Boolean,
    editing: Boolean,
    adding: Boolean,
    sectionTitle: String?,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        // The title changes when the app moves, and it changes *as* the app
        // moves: a section's name rises into place and the project's name settles
        // back, so the bar and the page are telling the same story.
        io.github.pintofi.beanbook.app.ui.LedgerContent(
            targetState = when {
                editing -> stringResource(R.string.edit_entry)
                adding -> stringResource(R.string.new_entry)
                sectionTitle != null -> sectionTitle
                else -> projectName
            },
            label = stringResource(R.string.title),
            move = { _, _ ->
                io.github.pintofi.beanbook.app.ui.Move.label(deeper = !switchable)
            },
        ) { title ->
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
        io.github.pintofi.beanbook.app.ui.LedgerReveal(
            visible = switchable && health != null,
            label = stringResource(R.string.health),
        ) {
            val shown = remember(health) { health }
            // Ends in an ellipsis rather than a cut word at large text: "1 error
            // · 2" read as a different count. A screen reader still gets the whole
            // line: the row merges it.
            Text(
                shown.orEmpty(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
    }
}

private enum class TopBarMenuTrailing { NONE, PROGRESS, DONE }

/** One row in the + menu: white glyph and label on the dark card. */
private data class TopBarMenuItem(
    val title: String,
    val icon: ImageVector,
    /** Spoken label that adds context the visible title alone lacks; null reads the title. */
    val description: String? = null,
    /** Optional second line, used by the sync row to show its current status. */
    val subtitle: String? = null,
    /** Optional compact pill at the end of the row, such as Sync or Retry. */
    val trailingLabel: String? = null,
    val trailing: TopBarMenuTrailing = TopBarMenuTrailing.NONE,
    /** Shows a small chevron when tapping the row opens a detail page. */
    val showChevron: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
    /** When set, the trailing label becomes its own button instead of joining the row's tap. */
    val onTrailingClick: (() -> Unit)? = null,
    /** Optional one-tap icon at the end of the row, separate from opening the row. */
    val trailingIcon: ImageVector? = null,
    val trailingIconDescription: String? = null,
    val onTrailingIconClick: (() -> Unit)? = null,
)

/**
 * The + in the top bar, and the floating menu it opens.
 *
 * Modelled on WeChat's +: a dark rounded card anchored under the button, with a small
 * pointer aimed at it. New entry comes first when it has been tucked in there, followed by
 * ledger sync, Diagnostics and About.
 */
@Composable
private fun TopBarMenuAction(
    onAddEntry: (() -> Unit)?,
    onOpenDiagnostics: (() -> Unit)?,
    onShareDiagnostics: (() -> Unit)?,
    githubSync: io.github.pintofi.beanbook.app.ui.GitHubSyncUi?,
    onOpenGitHubSync: (() -> Unit)?,
    onOpenAbout: (() -> Unit)?,
) {
    val moreDescription = stringResource(R.string.nav_more_options_cd)
    val newEntryLabel = stringResource(R.string.new_entry)
    val syncLabel = stringResource(R.string.gh_sync_menu_title)
    val syncDatePattern = stringResource(R.string.gh_sync_menu_date_pattern)
    val diagnosticsLabel = stringResource(R.string.more_section_diagnostics)
    val shareCd = stringResource(R.string.share_report_cd)
    val aboutLabel = stringResource(R.string.more_section_about)
    val aboutVersionWithBuild = stringResource(
        R.string.about_version_with_build,
        BuildConfig.VERSION_NAME,
        BuildConfig.VERSION_CODE,
    )
    val aboutBuildKind = stringResource(
        if (BuildConfig.DEBUG) R.string.about_build_debug else R.string.about_build_release,
    )
    val aboutVersion = stringResource(
        R.string.about_version_line,
        aboutVersionWithBuild,
        io.github.pintofi.beanbook.app.about.EditionFacts.NAME,
        aboutBuildKind,
    )
    var open by remember { androidx.compose.runtime.mutableStateOf(false) }
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val gap = with(androidx.compose.ui.platform.LocalDensity.current) { 4.dp.roundToPx() }

    val syncState = githubSync?.state?.takeIf { it.isConfigured }
    val syncConfigured = syncState != null
    val syncStatus = if (syncState != null) topBarSyncStatus(syncState) else null
    val syncAction = if (syncState != null) topBarSyncAction(syncState) else TopBarSyncAction.NONE
    // Refresh the relative "minutes ago" subtitle while the menu stays open.
    var nowMs by remember { androidx.compose.runtime.mutableStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(open) {
        if (open) {
            while (true) {
                nowMs = System.currentTimeMillis()
                kotlinx.coroutines.delay(30_000L)
            }
        }
    }
    val cloudUpdatedAtMs = if (syncState != null) topBarCloudUpdatedAtMs(syncState) else null
    val syncSubtitle: String? = when (syncStatus) {
        null -> null
        TopBarSyncStatus.SYNCING -> syncState?.progressText ?: stringResource(R.string.gh_sync_syncing)
        TopBarSyncStatus.FAILED -> stringResource(R.string.gh_sync_menu_failed, syncState?.error.orEmpty())
        TopBarSyncStatus.CHECKING -> stringResource(R.string.gh_sync_menu_checking)
        TopBarSyncStatus.NOT_SYNCED -> stringResource(R.string.gh_sync_menu_not_synced)
        TopBarSyncStatus.BEHIND -> stringResource(R.string.gh_sync_menu_update_available)
        TopBarSyncStatus.UP_TO_DATE -> when (val age = topBarSyncAge(cloudUpdatedAtMs, nowMs)) {
            null -> stringResource(R.string.gh_sync_menu_up_to_date)
            TopBarSyncAge.JustNow -> stringResource(R.string.gh_sync_menu_up_to_date_just_now)
            is TopBarSyncAge.Minutes ->
                stringResource(R.string.gh_sync_menu_up_to_date_minutes, age.value)
            is TopBarSyncAge.Hours ->
                stringResource(R.string.gh_sync_menu_up_to_date_hours, age.value)
            is TopBarSyncAge.Date -> {
                val dateText = java.time.format.DateTimeFormatter
                    .ofPattern(syncDatePattern, java.util.Locale.getDefault())
                    .withZone(java.time.ZoneId.systemDefault())
                    .format(java.time.Instant.ofEpochMilli(age.epochMs))
                stringResource(R.string.gh_sync_menu_up_to_date_date, dateText)
            }
        }
        TopBarSyncStatus.CHECK_FAILED ->
            stringResource(R.string.gh_sync_menu_check_failed, syncState?.statusError.orEmpty())
        TopBarSyncStatus.UNKNOWN -> stringResource(R.string.gh_sync_menu_status_unknown)
    }
    val syncActionLabel: String? = when {
        syncAction == TopBarSyncAction.SYNC -> stringResource(R.string.gh_sync_menu_sync_action)
        syncAction == TopBarSyncAction.REFRESH && syncStatus == TopBarSyncStatus.UNKNOWN ->
            stringResource(R.string.gh_sync_menu_check_action)
        syncAction == TopBarSyncAction.REFRESH -> stringResource(R.string.gh_sync_menu_retry_action)
        else -> null
    }
    val syncDescription = if (syncSubtitle != null) {
        stringResource(R.string.gh_sync_menu_description, syncSubtitle)
    } else {
        null
    }
    val syncTrailing = when (syncStatus) {
        TopBarSyncStatus.SYNCING, TopBarSyncStatus.CHECKING -> TopBarMenuTrailing.PROGRESS
        TopBarSyncStatus.UP_TO_DATE -> TopBarMenuTrailing.DONE
        else -> TopBarMenuTrailing.NONE
    }

    // Opening the menu asks GitHub for the branch head so the row can say whether the cloud
    // moved; the controller ignores this while a sync or another check is already running.
    androidx.compose.runtime.LaunchedEffect(open, syncConfigured) {
        if (open && syncConfigured && githubSync != null) githubSync.onRefreshStatus()
    }
    // Keep the menu open while a sync runs so progress stays visible, and close it once the
    // sync succeeds. A failure keeps the row on screen with its retry action.
    var syncStartedWhileOpen by remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(open, syncState?.running, syncState?.error) {
        val running = syncState?.running == true
        when {
            !open -> syncStartedWhileOpen = false
            running -> syncStartedWhileOpen = true
            syncStartedWhileOpen && syncState?.error == null -> {
                syncStartedWhileOpen = false
                open = false
            }
        }
    }

    val items = buildList {
        onAddEntry?.let { action ->
            add(
                TopBarMenuItem(
                    title = newEntryLabel,
                    icon = Icons.Outlined.Add,
                    onClick = {
                        open = false
                        action()
                    },
                ),
            )
        }
        if (githubSync != null && syncState != null && syncSubtitle != null) {
            val trailingClick: (() -> Unit)? = when (syncAction) {
                TopBarSyncAction.SYNC -> ({
                    syncStartedWhileOpen = true
                    githubSync.onSyncNow(syncState.config)
                })
                TopBarSyncAction.REFRESH -> ({ githubSync.onRefreshStatus() })
                TopBarSyncAction.NONE -> null
            }
            add(
                TopBarMenuItem(
                    title = syncLabel,
                    icon = Icons.Filled.Sync,
                    description = syncDescription,
                    subtitle = syncSubtitle,
                    trailingLabel = syncActionLabel,
                    trailing = syncTrailing,
                    showChevron = onOpenGitHubSync != null,
                    enabled = onOpenGitHubSync != null || trailingClick != null,
                    onClick = {
                        // The row opens the sync page for details; the trailing pill stays the
                        // one-tap action, falling back to it when no detail page is wired.
                        if (onOpenGitHubSync != null) {
                            open = false
                            onOpenGitHubSync()
                        } else {
                            trailingClick?.invoke()
                        }
                    },
                    onTrailingClick = trailingClick,
                ),
            )
        }
        if (onOpenDiagnostics != null) {
            add(
                TopBarMenuItem(
                    title = diagnosticsLabel,
                    icon = Icons.Filled.BugReport,
                    showChevron = onShareDiagnostics == null,
                    trailingIcon = onShareDiagnostics?.let { Icons.Filled.Share },
                    trailingIconDescription = shareCd,
                    onTrailingIconClick = onShareDiagnostics?.let { share ->
                        {
                            open = false
                            share()
                        }
                    },
                    onClick = {
                        open = false
                        onOpenDiagnostics()
                    },
                ),
            )
        }
        if (onOpenAbout != null) {
            add(
                TopBarMenuItem(
                    title = aboutLabel,
                    icon = Icons.Filled.Info,
                    subtitle = aboutVersion,
                    showChevron = true,
                    onClick = {
                        open = false
                        onOpenAbout()
                    },
                ),
            )
        }
    }

    androidx.compose.foundation.layout.Box {
        IconButton(
            onClick = { open = true },
            modifier = Modifier.semantics { contentDescription = moreDescription },
        ) {
            Icon(Icons.Outlined.AddCircleOutline, contentDescription = null)
        }
        if (open) {
            androidx.compose.ui.window.Popup(
                popupPositionProvider = remember(gap) { TopBarMenuPosition(gap) },
                onDismissRequest = { open = false },
                properties = androidx.compose.ui.window.PopupProperties(focusable = true),
            ) {
                TopBarMenu(items = items, layoutDirection = layoutDirection)
            }
        }
    }
}

/** Where the menu sits: under the button, its end edge lined up with the button's end. */
private class TopBarMenuPosition(
    private val gap: Int,
) : androidx.compose.ui.window.PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: androidx.compose.ui.unit.IntRect,
        windowSize: androidx.compose.ui.unit.IntSize,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        popupContentSize: androidx.compose.ui.unit.IntSize,
    ): androidx.compose.ui.unit.IntOffset {
        val ltr = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr
        val wantedX = if (ltr) anchorBounds.right - popupContentSize.width else anchorBounds.left
        val x = wantedX.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        var y = anchorBounds.bottom + gap
        if (y + popupContentSize.height > windowSize.height) {
            y = (anchorBounds.top - gap - popupContentSize.height).coerceAtLeast(0)
        }
        return androidx.compose.ui.unit.IntOffset(x, y)
    }
}

/**
 * The menu card itself: a dark rounded surface with a little pointer on its top edge and
 * rows of white icon + label, like WeChat's + panel.
 */
@Composable
private fun TopBarMenu(
    items: List<TopBarMenuItem>,
    layoutDirection: androidx.compose.ui.unit.LayoutDirection,
) {
    val container = MaterialTheme.colorScheme.inverseSurface
    val content = MaterialTheme.colorScheme.inverseOnSurface
    val ltr = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr
    val menuWidth = when {
        items.any { it.subtitle != null } -> 236.dp
        items.any { it.onTrailingIconClick != null } -> 184.dp
        else -> 136.dp
    }
    androidx.compose.foundation.layout.Column(
        horizontalAlignment = if (ltr) androidx.compose.ui.Alignment.End else androidx.compose.ui.Alignment.Start,
    ) {
        // The pointer sits 24.dp from the menu's end -- the centre of a 48.dp IconButton --
        // so it points straight at the plus without depending on screen width.
        androidx.compose.foundation.Canvas(
            modifier = (if (ltr) Modifier.padding(end = 16.dp) else Modifier.padding(start = 16.dp))
                .width(16.dp)
                .height(8.dp)
                .offset(y = 1.dp),
        ) {
            val pointer = androidx.compose.ui.graphics.Path().apply {
                moveTo(0f, size.height)
                lineTo(size.width / 2f, 0f)
                lineTo(size.width, size.height)
                close()
            }
            drawPath(pointer, container)
        }
        Surface(
            color = container,
            contentColor = content,
            shape = io.github.pintofi.beanbook.app.ui.theme.BeanbookShape.control,
            shadowElevation = 6.dp,
        ) {
            androidx.compose.foundation.layout.Column(
                // A fixed card width keeps the menu compact while giving the sync row room
                // for its two-line status; without a sync row the menu stays its old width.
                modifier = Modifier.width(menuWidth),
            ) {
                items.forEachIndexed { index, item ->
                    if (index > 0) {
                        androidx.compose.material3.HorizontalDivider(
                            color = content.copy(alpha = 0.14f),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                    Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = if (item.subtitle != null) 64.dp else 48.dp),
                    ) {
                        val hasTrailingButton = item.trailingLabel != null && item.onTrailingClick != null
                        val hasTrailingIcon = item.trailingIcon != null && item.onTrailingIconClick != null
                        val rowVertical = if (item.subtitle != null) 9.dp else 10.dp
                        Row(
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            modifier = Modifier
                                .weight(1f)
                                .clickable(enabled = item.enabled, role = Role.Button, onClick = item.onClick)
                                .padding(
                                    start = 18.dp,
                                    end = if (hasTrailingButton || hasTrailingIcon) 6.dp else 18.dp,
                                    top = rowVertical,
                                    bottom = rowVertical,
                                )
                                .semantics(mergeDescendants = true) {
                                    item.description?.let { contentDescription = it }
                                },
                        ) {
                            Icon(
                                item.icon,
                                contentDescription = null,
                                tint = content,
                                modifier = Modifier.width(22.dp).height(22.dp),
                            )
                            androidx.compose.foundation.layout.Spacer(Modifier.width(14.dp))
                            androidx.compose.foundation.layout.Column(
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    item.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = content,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                                item.subtitle?.let { subtitle ->
                                    Text(
                                        subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = content.copy(alpha = 0.68f),
                                        maxLines = 2,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                            }
                            when (item.trailing) {
                                TopBarMenuTrailing.PROGRESS -> {
                                    androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                                    CircularProgressIndicator(
                                        modifier = Modifier.width(16.dp).height(16.dp),
                                        strokeWidth = 2.dp,
                                        color = content,
                                    )
                                }
                                TopBarMenuTrailing.DONE -> {
                                    androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                                    Icon(
                                        Icons.Filled.CheckCircle,
                                        contentDescription = null,
                                        tint = content.copy(alpha = 0.72f),
                                        modifier = Modifier.width(18.dp).height(18.dp),
                                    )
                                }
                                TopBarMenuTrailing.NONE -> Unit
                            }
                            if (item.showChevron && !hasTrailingIcon) {
                                androidx.compose.foundation.layout.Spacer(Modifier.width(4.dp))
                                Icon(
                                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = content.copy(alpha = 0.6f),
                                    modifier = Modifier.width(16.dp).height(16.dp),
                                )
                            }
                        }
                        if (hasTrailingIcon) {
                            val icon = item.trailingIcon!!
                            val cd = item.trailingIconDescription
                            IconButton(
                                onClick = item.onTrailingIconClick!!,
                                modifier = Modifier
                                    .padding(end = 4.dp)
                                    .width(44.dp)
                                    .height(44.dp)
                                    .semantics { if (cd != null) contentDescription = cd },
                            ) {
                                Icon(
                                    icon,
                                    contentDescription = null,
                                    tint = content.copy(alpha = 0.86f),
                                    modifier = Modifier.width(20.dp).height(20.dp),
                                )
                            }
                        }
                        if (hasTrailingButton) {
                            Surface(
                                onClick = item.onTrailingClick!!,
                                shape = io.github.pintofi.beanbook.app.ui.theme.BeanbookShape.control,
                                color = content,
                                contentColor = container,
                                modifier = Modifier
                                    .padding(end = 10.dp)
                                    .height(40.dp),
                            ) {
                                androidx.compose.foundation.layout.Box(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    contentAlignment = androidx.compose.ui.Alignment.Center,
                                ) {
                                    Text(
                                        item.trailingLabel!!,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The two rules from the launcher icon, at the size of a glyph, saying whether the open
 * ledger parses.
 *
 * Equal rules means every entry balanced and the file loaded. A short second rule means
 * Beancount had something to say about it. The line of text beside this says the same thing
 * in words and in numbers -- this is the glance version, and it is why the app's own mark is
 * a pair of rules in the first place.
 */
@Composable
private fun HealthRule(healthy: Boolean, describe: Boolean = true) {
    val ledger = io.github.pintofi.beanbook.app.ui.theme.BeancountTheme.ledger
    val colour = if (healthy) ledger.rule else ledger.pending
    val ruleCd = stringResource(if (healthy) R.string.nav_in_balance_cd else R.string.nav_needs_attention_cd)
    val base = Modifier
        .width(14.dp)
        .androidHeight()
    val modifier = if (describe) {
        base.semantics { contentDescription = ruleCd }
    } else {
        base
    }
    androidx.compose.foundation.Canvas(
        modifier = modifier,
    ) {
        val thickness = 2.5.dp.toPx()
        val gap = 6.dp.toPx()
        val top = (size.height - (thickness * 2 + gap)) / 2f
        drawRect(
            color = colour,
            topLeft = androidx.compose.ui.geometry.Offset(0f, top),
            size = androidx.compose.ui.geometry.Size(size.width, thickness),
        )
        drawRect(
            color = colour,
            topLeft = androidx.compose.ui.geometry.Offset(0f, top + thickness + gap),
            size = androidx.compose.ui.geometry.Size(
                if (healthy) size.width else size.width * 0.45f,
                thickness,
            ),
        )
    }
}

/** The glyph's own height: tall enough to carry two rules and their gap, no taller. */
private fun Modifier.androidHeight(): Modifier = this.then(Modifier.height(20.dp))

/**
 * One line saying whether the ledger is in good order.
 *
 * Parse errors are an ordinary state for a plain-text ledger, not a failure — you get them
 * halfway through typing an entry in the raw editor — so they are reported as a count, in
 * the same quiet line as everything else, and never as an error screen (docs/ux.md §2).
 */
/** Localized version of [ledgerHealth] for the Compose top app bar. */
@Composable
internal fun ledgerHealthText(status: EngineStatus, ledger: LedgerSnapshot?): String = when {
    ledger == null && status is EngineStatus.Failed -> stringResource(R.string.could_not_read_ledger)
    ledger == null -> stringResource(R.string.loading_ellipsis)
    else -> listOfNotNull(
        (ledger.entryCounts["Transaction"] ?: 0).let { n ->
            pluralStringResource(R.plurals.health_transactions, n, n)
        },
        if (ledger.errors.isEmpty()) {
            stringResource(R.string.health_no_errors)
        } else {
            pluralStringResource(R.plurals.health_errors, ledger.errors.size, ledger.errors.size)
        },
        ledger.extensionFailures.takeIf { it > 0 }?.let { n ->
            pluralStringResource(R.plurals.health_extensions_failed, n, n)
        },
    ).joinToString(" · ")
}

internal fun ledgerHealth(status: EngineStatus, ledger: LedgerSnapshot?): String? = when {
    ledger == null && status is EngineStatus.Failed -> Strings.get(R.string.chrome_could_not_read)
    ledger == null -> Strings.get(R.string.chrome_loading)
    else -> listOfNotNull(
        // Beancount calls every directive an entry, so the total included each open and balance line. The
        // Journal lists transactions, and that is what people count.
        ledger.entryCounts["Transaction"].let { n -> Strings.quantity(R.plurals.health_transactions, n ?: 0, n ?: 0) },
        when (ledger.errors.size) {
            0 -> Strings.get(R.string.health_no_errors)
            else -> Strings.quantity(R.plurals.health_errors, ledger.errors.size, ledger.errors.size)
        },
        // A report extension that does not import is not in Beancount's list, so the count
        // above was one short of Fava's Errors page (found in a device audit).
        when (ledger.extensionFailures) {
            0 -> null
            else -> Strings.quantity(R.plurals.health_extensions_failed, ledger.extensionFailures, ledger.extensionFailures)
        },
    ).joinToString(" · ")
}

/**
 * Whether the header's rule says "in balance": no ledger errors *and* every report extension
 * imports. Decided from the ledger, not by reading [ledgerHealth]'s words, which can say
 * "no errors" beside "1 extension failed".
 */
internal fun ledgerHealthy(ledger: LedgerSnapshot?): Boolean =
    ledger != null && ledger.errors.isEmpty() && ledger.extensionFailures == 0

/** How many items the error details page holds: Beancount errors plus failed extensions. */
internal fun ledgerAttentionCount(ledger: LedgerSnapshot?): Int =
    (ledger?.errors?.size ?: 0) + (ledger?.extensionFailures ?: 0)

/** The number on the top bar's error button; 99+ keeps the badge from outgrowing the icon. */
internal fun errorBadgeLabel(count: Int): String =
    if (count > 99) "99+" else count.coerceAtLeast(0).toString()

/**
 * The sections behind More, as a list.
 *
 * Each carries a line of explanation: "Mirror" and "Remote" mean nothing on their own, and a
 * list of bare nouns makes people open things to find out what they are.
 */
@Composable
internal fun MoreMenu(
    onOpen: (MoreSection) -> Unit,
    /** Ends the engine and the app and opens it again. */
    onRestartApp: () -> Unit = {},
) {
    var confirmingRestart by remember { androidx.compose.runtime.mutableStateOf(false) }
    var touring by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (touring) io.github.pintofi.beanbook.app.about.TourSheet(onClose = { touring = false })
    val context = androidx.compose.ui.platform.LocalContext.current
    val descriptions = mapOf(
        MoreSection.PROJECTS to stringResource(R.string.more_desc_projects),
        MoreSection.FILES to stringResource(R.string.more_desc_files),
        MoreSection.ACCOUNTS to stringResource(R.string.more_desc_accounts),
        MoreSection.ENTRY_FILES to stringResource(R.string.more_desc_entry_files),
        MoreSection.DOCUMENTS to stringResource(R.string.more_desc_documents),
        MoreSection.BACKUP to stringResource(R.string.more_desc_backup),
        MoreSection.MIRROR to stringResource(R.string.more_desc_mirror),
        MoreSection.GITHUB_SYNC to stringResource(R.string.more_desc_github_sync),
        MoreSection.REMOTE to stringResource(R.string.more_desc_remote),
        MoreSection.SHARING to stringResource(R.string.more_desc_sharing),
        MoreSection.PLUGINS to stringResource(R.string.more_desc_plugins),
        MoreSection.DEFAULT_REPORT to stringResource(R.string.more_desc_default_report),
        MoreSection.APPEARANCE to stringResource(R.string.more_desc_appearance),
        MoreSection.SCRIPTS to stringResource(R.string.more_desc_scripts),
        MoreSection.LICENCES to stringResource(R.string.more_desc_licences),
        MoreSection.DIAGNOSTICS to stringResource(R.string.more_desc_diagnostics),
        MoreSection.STORAGE to stringResource(R.string.more_desc_storage),
        MoreSection.ABOUT to stringResource(R.string.more_desc_about),
    )

    // Every section is in both editions. Updates used to be the exception -- the Play build
    // has no self-update anything, by policy, so the entry would have been a dead end -- but
    // neither edition self-updates now, and both have a version worth showing.
    val sections = MoreSection.entries

    // Grouped by what a person came to do: thirteen rows of two-line text
    // read as one block, and the row you wanted was found by reading every label. Each group is
    // a folio; each row a target with its icon on a badge, the anchor the eye finds first.
    val yourLedgerHeading = stringResource(R.string.more_group_ledger)
    val thisAppHeading = stringResource(R.string.more_group_app)
    val groups = listOf(
        yourLedgerHeading to listOf(
            MoreSection.PROJECTS,
            MoreSection.DEFAULT_REPORT,
            MoreSection.ACCOUNTS,
            MoreSection.ENTRY_FILES,
            MoreSection.FILES,
            MoreSection.DOCUMENTS,
        ),
        stringResource(R.string.more_group_safe) to listOf(MoreSection.BACKUP, MoreSection.MIRROR),
        stringResource(R.string.more_group_elsewhere) to listOf(MoreSection.GITHUB_SYNC, MoreSection.REMOTE, MoreSection.SHARING),
        stringResource(R.string.more_group_add_to) to listOf(MoreSection.PLUGINS, MoreSection.SCRIPTS),
        thisAppHeading to listOf(
            MoreSection.APPEARANCE,
            MoreSection.DIAGNOSTICS,
            MoreSection.STORAGE,
            MoreSection.LICENCES,
            MoreSection.ABOUT,
        ),
    )
    // Every section is listed exactly once, so a section added to the enum and forgotten here
    // still appears -- at the end of "This app" -- rather than becoming unreachable.
    val grouped = groups.flatMap { it.second }.toSet()
    val leftOver = sections.filterNot { it in grouped }

    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
        // What this edition is, and what the other one adds. Said in More, where people
        // go looking for what the app can do, rather than over their ledger.
        io.github.pintofi.beanbook.app.about.EditionNotice()
        io.github.pintofi.beanbook.app.ui.FolioPage(modifier = Modifier.readableMeasureCentred()) {
            groups.forEach { (heading, members) ->
                val rows = if (heading == thisAppHeading) members + leftOver else members
                io.github.pintofi.beanbook.app.ui.FolioHeading(heading)
                io.github.pintofi.beanbook.app.ui.FolioGroup {
                    if (heading == thisAppHeading) {
                        item {
                            io.github.pintofi.beanbook.app.ui.FolioRow(
                                title = stringResource(R.string.help),
                                detail = stringResource(R.string.help_detail),
                                icon = Icons.Filled.HelpOutline,
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            android.content.Intent(
                                                android.content.Intent.ACTION_VIEW,
                                                android.net.Uri.parse(
                                                    io.github.pintofi.beanbook.app.about.HELP_URL,
                                                ),
                                            ),
                                        )
                                    }
                                },
                                describe = stringResource(R.string.help_describe),
                            )
                        }
                        item {
                            io.github.pintofi.beanbook.app.ui.FolioRow(
                                title = stringResource(R.string.tour_row),
                                detail = stringResource(R.string.tour_row_detail),
                                icon = Icons.Filled.HelpOutline,
                                onClick = { touring = true },
                            )
                        }
                    }
                    rows.forEach { entry ->
                        item {
                            val title = stringResource(entry.labelRes)
                            io.github.pintofi.beanbook.app.ui.FolioRow(
                                title = title,
                                detail = descriptions[entry],
                                icon = iconFor(entry),
                                tone = if (entry == MoreSection.PROJECTS) {
                                    io.github.pintofi.beanbook.app.ui.FolioTone.ACCENT
                                } else {
                                    io.github.pintofi.beanbook.app.ui.FolioTone.PLAIN
                                },
                                opens = true,
                                onClick = { onOpen(entry) },
                                describe = stringResource(R.string.chrome_nav_cd, title, descriptions[entry].orEmpty()),
                            )
                        }
                    }
                }
            }
            // Last, and an action rather than a section: it does not open a screen, it starts
            // the app again.
            androidx.compose.foundation.layout.Spacer(Modifier.height(Measure.gap))
            io.github.pintofi.beanbook.app.ui.FolioGroup {
                item {
                    io.github.pintofi.beanbook.app.ui.FolioRow(
                        title = stringResource(R.string.restart_the_app),
                        detail = stringResource(R.string.restart_app_detail),
                        icon = Icons.Filled.RestartAlt,
                        onClick = { confirmingRestart = true },
                        describe = stringResource(R.string.restart_app_cd),
                    )
                }
            }
        }
    }

    if (confirmingRestart) {
        val restartNowCd = stringResource(R.string.restart_app_now_cd)
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmingRestart = false },
            icon = { androidx.compose.material3.Icon(Icons.Filled.RestartAlt, contentDescription = null) },
            title = { Text(stringResource(R.string.restart_the_app_2)) },
            text = {
                Text(stringResource(R.string.restart_body))
            },
            confirmButton = {
                androidx.compose.material3.Button(
                    onClick = {
                        confirmingRestart = false
                        onRestartApp()
                    },
                    modifier = Modifier.semantics { contentDescription = restartNowCd },
                ) { Text(stringResource(R.string.restart)) }
            },
            dismissButton = {
                OutlinedButton(onClick = { confirmingRestart = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/** What the top-left corner offers: nothing, a way back, or a way out of a form. */
private enum class NavigationAffordance { NONE, BACK, CLOSE }

/**
 * Something had to be put right before the app could start, and the user is told what.
 *
 * Dismissible, and only ever shown when something actually happened: a banner that appears
 * on every launch is a banner nobody reads. It is not a dialog either — the app has already
 * recovered by the time this is on screen, so there is nothing to decide.
 */
@Composable
internal fun RecoveryBanner(message: String, onDismiss: () -> Unit) {
    Notice(
        NoticeTone.ATTENTION,
        modifier = Modifier.padding(horizontal = Measure.gutter, vertical = Measure.snug),
    ) {
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics {
                contentDescription = "$message"
            },
        )
        val dismissCd = stringResource(R.string.dismiss_notice_cd)
        OutlinedButton(
            onClick = onDismiss,
            modifier = Modifier.semantics { contentDescription = dismissCd },
        ) { Text(stringResource(R.string.dismiss)) }
    }
}

@Composable
internal fun LoadingOrError(
    status: EngineStatus,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit = {},
) {
    // No edition line here: which edition this is belongs on More, not on a screen that
    // is only waiting for the ledger.
    Column(
        modifier = modifier.padding(horizontal = Measure.gutter, vertical = Measure.chapter),
        verticalArrangement = Arrangement.spacedBy(Measure.section),
    ) {
        when (status) {
            is EngineStatus.Failed -> {
                val (headline, detail) = engineFailure(status.message)
                Notice(NoticeTone.PROBLEM) {
                    Text(headline, style = MaterialTheme.typography.titleSmall)
                    Text(detail, style = MaterialTheme.typography.bodyMedium)
                }
                androidx.compose.material3.Button(onClick = onRetry) { Text(stringResource(R.string.try_again)) }
            }
            else -> {
                // A rule filling, rather than a spinner: the mark the rest of the app uses to
                // say "this is the ledger", drawn while there is not a ledger yet.
                // Still when animations are off (LedgerProgressRule): the audit found this bar
                // sliding regardless.
                io.github.pintofi.beanbook.app.ui.LedgerProgressRule()
                Text(
                    stringResource(R.string.reading_your_ledger),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * What to tell a person when the engine did not start: what happened, why, what to do.
 *
 * The raw message was shown as it came -- "RuntimeError: engine already started; call stop()
 * first", "Transaction failed on small parcel; remote process probably died" -- which names
 * the app's internals and asks the reader to act on them. When the cause is the engine's
 * process going away, that is said in words and the fix is Try again. When Beancount could
 * not open the ledger itself, its own message is the useful part and is kept.
 */
@Composable
internal fun engineFailure(message: String): Pair<String, String> {
    val processTrouble = listOf(
        "already started", "remote process", "binder", "DeadObject", "engine unavailable",
        "did not report", "not available",
    ).any { message.contains(it, ignoreCase = true) }
    val title = stringResource(R.string.engine_failed_title)
    return if (processTrouble) {
        title to stringResource(R.string.engine_failed_process)
    } else {
        title to stringResource(R.string.engine_failed_beancount, message)
    }
}

/** One icon per More section. Chosen to be recognisable rather than clever. */
internal fun iconFor(section: MoreSection): ImageVector = when (section) {
    MoreSection.PROJECTS -> Icons.Filled.FolderOpen
    MoreSection.FILES -> Icons.Filled.Description
    MoreSection.ACCOUNTS -> Icons.Filled.AccountBalance
    MoreSection.ENTRY_FILES -> Icons.Filled.Folder
    MoreSection.DOCUMENTS -> Icons.Filled.PhotoLibrary
    MoreSection.BACKUP -> Icons.Filled.Backup
    MoreSection.MIRROR -> Icons.Filled.Sync
    MoreSection.GITHUB_SYNC -> Icons.Filled.Sync
    MoreSection.REMOTE -> Icons.Filled.Dns
    MoreSection.SHARING -> Icons.Filled.Wifi
    MoreSection.PLUGINS -> Icons.Filled.Extension
    MoreSection.DEFAULT_REPORT -> Icons.Filled.Description
    MoreSection.APPEARANCE -> Icons.Filled.Palette
    MoreSection.SCRIPTS -> Icons.Filled.Terminal
    MoreSection.LICENCES -> Icons.Filled.Gavel
    MoreSection.DIAGNOSTICS -> Icons.Filled.BugReport
    MoreSection.STORAGE -> Icons.Filled.Inventory
    MoreSection.ABOUT -> Icons.Filled.Info
}
