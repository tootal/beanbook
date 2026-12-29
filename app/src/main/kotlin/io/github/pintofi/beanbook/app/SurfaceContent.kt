package io.github.pintofi.beanbook.app

import androidx.compose.ui.res.stringResource

import io.github.pintofi.beanbook.app.ui.AppDataUi
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import io.github.pintofi.beanbook.core.domain.filteredBy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.pintofi.beanbook.app.ui.EntryDetailScreen
import io.github.pintofi.beanbook.core.domain.JournalEntry
import io.github.pintofi.beanbook.app.ui.HomeScreen
import io.github.pintofi.beanbook.app.ui.BalancesScreen
import io.github.pintofi.beanbook.app.ui.JournalScreen
import io.github.pintofi.beanbook.app.ui.ReportsPane
import io.github.pintofi.beanbook.app.ui.EditableFile
import io.github.pintofi.beanbook.app.ui.ProjectPickerScreen
import io.github.pintofi.beanbook.app.ui.RawEditorScreen
import io.github.pintofi.beanbook.app.ui.BackupScreen
import io.github.pintofi.beanbook.app.ui.EditAccountDetails
import io.github.pintofi.beanbook.app.ui.ScheduleEncryption
import io.github.pintofi.beanbook.app.ui.MirrorScreen
import io.github.pintofi.beanbook.app.ui.AppearanceScreen
import io.github.pintofi.beanbook.app.ui.PluginsScreen
import io.github.pintofi.beanbook.app.ui.RemoteScreen
import io.github.pintofi.beanbook.core.data.MirrorAction
import io.github.pintofi.beanbook.app.ui.DocumentCaptureHandle
import io.github.pintofi.beanbook.app.ui.DocumentsScreen
import io.github.pintofi.beanbook.core.data.RestoreStaged
import io.github.pintofi.beanbook.core.domain.CapturedPages
import io.github.pintofi.beanbook.core.domain.DirectiveDraft
import io.github.pintofi.beanbook.core.domain.DocumentRow
import java.io.File as JavaFile
import io.github.pintofi.beanbook.app.ui.QuickAddScreen
import io.github.pintofi.beanbook.core.domain.EntryTemplate
import io.github.pintofi.beanbook.core.data.ProjectSummary
import io.github.pintofi.beanbook.core.domain.LedgerVocabulary
import io.github.pintofi.beanbook.core.domain.TransactionDraft
import io.github.pintofi.beanbook.app.web.FavaWebView
import io.github.pintofi.beanbook.app.web.installSessionToken
import io.github.pintofi.beanbook.core.domain.LedgerSnapshot
import io.github.pintofi.beanbook.core.engine.EngineStatus
import io.github.pintofi.beanbook.core.engine.OriginAllowlist
import io.github.pintofi.beanbook.core.engine.ReportPath
// What each destination renders. Split out of MainActivity.kt; see LedgerApp.kt.
@Composable
internal fun SurfaceContent(
    selected: Surface,
    /** The add form is open over [selected]; it is an action, not a destination. */
    adding: Boolean,
    /** Whether the open entry form holds anything that would be lost by leaving. */
    onAddDirtyChange: (Boolean) -> Unit = {},
    documentCapture: DocumentCaptureHandle,
    documents: List<DocumentRow>,
    /** The app's own record of what it did, and what a person can do with it. */
    diagnostics: io.github.pintofi.beanbook.app.ui.DiagnosticsUi,
    /** A document's file inside the open project, for reading it in the app. */
    backup: io.github.pintofi.beanbook.app.ui.BackupUi,
    mirror: io.github.pintofi.beanbook.app.ui.MirrorUi,
    remote: io.github.pintofi.beanbook.app.ui.RemoteUi,
    githubSync: io.github.pintofi.beanbook.app.ui.GitHubSyncUi? = null,
    moreSection: MoreSection?,
    onMoreSection: (MoreSection?) -> Unit,
    /** Moving to another destination from inside one, which is what Home's rows do. */
    onSelectSurface: (Surface) -> Unit = {},
    twoPane: Boolean,
    themeChoice: io.github.pintofi.beanbook.app.ui.theme.ThemeChoice,
    dynamicColour: Boolean,
    onThemeChoice: (io.github.pintofi.beanbook.app.ui.theme.ThemeChoice) -> Unit,
    onDynamicColour: (Boolean) -> Unit,
    hideWidgetAmounts: Boolean,
    /** An entry being entered again, and the way to ask for one. */
    prefill: TransactionDraft? = null,
    onPrefillApplied: () -> Unit = {},
    onEnterAgain: (JournalEntry) -> Unit = {},
    onEditEntry: (JournalEntry) -> Unit = {},
    onDeleteEntry: (JournalEntry) -> Unit = {},
    onHideWidgetAmounts: (Boolean) -> Unit,
    /** Which bottom tabs this ledger shows, and what its Reports tab opens on. */
    navigation: io.github.pintofi.beanbook.app.ui.BottomTabsUi =
        io.github.pintofi.beanbook.app.ui.BottomTabsUi(),
    plugins: io.github.pintofi.beanbook.app.ui.PluginsUi,
    /** Modules the open ledger names, and the way to add or remove one. */
    onSaveEntry: (TransactionDraft) -> Unit,
    templates: List<EntryTemplate>,
    onSaveTemplate: (EntryTemplate) -> Unit,
    onDeleteTemplate: (String) -> Unit,
    onSaveDirective: (io.github.pintofi.beanbook.core.domain.DirectiveDraft) -> Unit,
    saveTargets: io.github.pintofi.beanbook.app.ui.SaveTargets? = null,
    entryFiles: io.github.pintofi.beanbook.app.ui.EntryFilesSettings? = null,
    entryDraft: io.github.pintofi.beanbook.app.ui.EntryDraftHandle? = null,
    sharedInto: io.github.pintofi.beanbook.app.ui.SharedInto? = null,
    onOpenAccount: ((io.github.pintofi.beanbook.core.domain.DirectiveDraft) -> Unit)? = null,
    entryAsWritten: (suspend (io.github.pintofi.beanbook.core.domain.JournalEntry) ->
        io.github.pintofi.beanbook.core.domain.TransactionDraft?)? = null,
    onEditAccountDetails: EditAccountDetails? = null,
    saveState: String?,
    /** Entries committed from the form this session: what the save sweep marks. */
    entryCommits: Int = 0,
    /** An entry already in the file, open in the form. */
    editSession: EntryEditSession? = null,
    projects: List<ProjectSummary>,
    projectsUi: io.github.pintofi.beanbook.app.ui.ProjectsUi,
    editor: io.github.pintofi.beanbook.app.ui.EditorUi,
    documentsUi: io.github.pintofi.beanbook.app.ui.DocumentsUi,
    activeProjectId: String?,
    engineStatus: EngineStatus,
    ledger: LedgerSnapshot?,
    token: String?,
    debuggingAllowed: Boolean,
    onOpenExternally: (Uri) -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onRestartApp: () -> Unit = {},
    onDeleteEntries: (List<JournalEntry>) -> Unit = {},
    /** Starts the engine again after it failed, or restarts it when it stopped answering. */
    onEngineRetry: () -> Unit = {},
    onEngineUnreachable: () -> Unit = {},
    /** The ledger is in balance again: Home stamps it. */
    stamped: Boolean = false,
    /** Lets the Reports top bar toggle Fava's sidebar inside the WebView. */
    reportsSidebar: io.github.pintofi.beanbook.app.web.ReportsSidebarHandle? = null,
    /** Lets in-page chart fullscreen hide the app shell and lock landscape. */
    chartFullscreenHost: io.github.pintofi.beanbook.app.web.ChartFullscreenHost? = null,
) {
    val padding = androidx.compose.foundation.layout.PaddingValues(0.dp)
    // The ledger as the shared filter sees it, for the three screens that obey it. The entry open on
    // a detail page, deletes, edits and every other surface keep working on the whole ledger.
    val filterState = io.github.pintofi.beanbook.app.ui.ledgerFilter()
    val filter = filterState.filter
    // Fava's own filter runs in the engine; it is asked again whenever the ledger or the expression
    // changes, and a stale answer is refused by `filteredBy` rather than shown.
    androidx.compose.runtime.LaunchedEffect(ledger, filter.view) { filterState.resolve() }
    val answer = filterState.answer
    val shown = remember(ledger, filter, answer) { ledger?.filteredBy(filter, answer) }
    // The tags and links the ledger has, whatever is filtered, so the filter sheet can offer them.
    val tagSuggestions = remember(ledger) {
        ledger?.let { all ->
            all.journal.flatMap { it.tags }.distinct().sorted().map { "#$it" } +
                all.journal.flatMap { it.links }.distinct().sorted().map { "^$it" }
        }.orEmpty()
    }
    // The tab the Documents screen is on, held above this function so Home can send people to Organize.
    val documentsTabState = io.github.pintofi.beanbook.app.ui.documentsTabState()
    run {
        // `null` is the add form, open over `selected`. Written this way so the form is one
        // branch beside the destinations rather than a second copy of this dispatch.
        val showing: Surface? = if (adding) null else selected
        when (showing) {
            Surface.HOME -> Refreshable(refreshing, onRefresh) {
                HomeScreen(
                    header = {
                        io.github.pintofi.beanbook.app.ui.DueEntriesHost()
                        // The tour first, then what's new; the support notice, if it is due, waits for the next launch.
                        if (!io.github.pintofi.beanbook.app.about.TourHost() &&
                            !io.github.pintofi.beanbook.app.about.WhatsNewHost()
                        ) {
                            io.github.pintofi.beanbook.app.about.SupportNoticeHost()
                        }
                    },
                    stamped = stamped,
                    ledger = shown,
                    hideAmounts = hideWidgetAmounts,
                    // Counted here rather than in the composable: these come from the
                    // documents reconciliation and the mirror, and Home only reports them.
                    unfiledDocuments = documents.count {
                        it.status == io.github.pintofi.beanbook.core.domain.DocumentStatus.UNFILED &&
                            it.attachedTo.isEmpty()
                    },
                    brokenDocumentLinks = documents.count {
                        it.status == io.github.pintofi.beanbook.core.domain.DocumentStatus.MISSING
                    },
                    mirrorConflicts = mirror.conflicts.size,
                    onOpenJournal = { onSelectSurface(Surface.JOURNAL) },
                    onOpenBalances = { onSelectSurface(Surface.BALANCES) },
                    onOpenEntry = { onSelectSurface(Surface.JOURNAL) },
                    onOpenDocuments = {
                        // Home only offers this for a document with a problem to fix (not
                        // linked, or its file gone), and that is done in Organize.
                        documentsTabState.tab = io.github.pintofi.beanbook.app.ui.DocumentsMode.ORGANIZE
                        onSelectSurface(Surface.MORE)
                        onMoreSection(MoreSection.DOCUMENTS)
                    },
                    onOpenPlugins = {
                        onSelectSurface(Surface.MORE)
                        onMoreSection(MoreSection.PLUGINS)
                    },
                    onOpenMirror = {
                        onSelectSurface(Surface.MORE)
                        onMoreSection(MoreSection.MIRROR)
                    },
                )
            }

            null -> {
                // Entry is free, always: adding entries is never gated
                // (docs/distribution.md 4.4).
                if (ledger == null) {
                    LoadingOrError(engineStatus, onRetry = onEngineRetry)
                } else {
                    var otherDirectives by androidx.compose.runtime.saveable.rememberSaveable {
                        androidx.compose.runtime.mutableStateOf(false)
                    }
                    if (editSession != null) {
                        // Keyed on the entry, so opening another one starts from it rather
                        // than from what the last edit left in the fields.
                        androidx.compose.runtime.key(editSession.editing.original) {
                            QuickAddScreen(
                                vocabulary = LedgerVocabulary.from(ledger),
                                format = ledger.format,
                                names = ledger.accountNames,
                                onDirtyChange = onAddDirtyChange,
                                onSave = editSession.onSave,
                                saveState = saveState,
                                committed = entryCommits,
                                prefill = editSession.editing.original,
                                templates = templates,
                                onSaveTemplate = onSaveTemplate,
                                onDeleteTemplate = onDeleteTemplate,
                                capture = documentCapture,
                                editing = editSession.editing,
                                onOpenAccount = onOpenAccount,
                                entryAsWritten = entryAsWritten,
                            )
                        }
                    } else androidx.compose.foundation.layout.Column {
                        // One or the other, never both: a connected choice rather than chips,
                        // matching the flag and valuation selectors elsewhere.
                        val txLabel = stringResource(R.string.entry_mode_transaction)
                        val otherLabel = stringResource(R.string.entry_mode_other_directives)
                        io.github.pintofi.beanbook.app.ui.ConnectedChoiceRow(
                            options = listOf(false, true),
                            selected = otherDirectives,
                            onSelect = { otherDirectives = it },
                            label = { if (it) otherLabel else txLabel },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                        if (otherDirectives) {
                            io.github.pintofi.beanbook.app.ui.DirectiveEntryScreen(
                                vocabulary = LedgerVocabulary.from(ledger),
                                onSave = onSaveDirective,
                                saveTargets = saveTargets,
                                saveState = saveState,
                                committed = entryCommits,
                                onDirtyChange = onAddDirtyChange,
                                currencyColumn = ledger.format.currencyColumn,
                            )
                        } else {
                            androidx.compose.runtime.key(activeProjectId) {
QuickAddScreen(
                                vocabulary = LedgerVocabulary.from(ledger),
                                format = ledger.format,
                                names = ledger.accountNames,
                                onDirtyChange = onAddDirtyChange,
                                onSave = onSaveEntry,
                                saveTargets = saveTargets,
                                entryDraft = entryDraft,
                                sharedInto = sharedInto,
                                saveState = saveState,
                                committed = entryCommits,
                                prefill = prefill,
                                onPrefillApplied = onPrefillApplied,
                                templates = templates,
                                onSaveTemplate = onSaveTemplate,
                                onDeleteTemplate = onDeleteTemplate,
                                capture = documentCapture,
                                onOpenAccount = onOpenAccount,
                                entryAsWritten = entryAsWritten,
                            )
}
                        }
                    }
                }
            }

            Surface.MORE -> {
                val section = moreSection
                Column(modifier = Modifier.padding(padding)) {
                    // A list, not a row of chips. Seven sections never fitted across a phone,
                    // so the row scrolled horizontally and the last two were off-screen —
                    // reaching Plugins took three swipes, every time, and nothing on screen
                    // suggested they were there at all.
                    if (section == null) {
                        MoreMenu(
                            onOpen = onMoreSection,
                            onRestartApp = onRestartApp,
                        )
                        return@Column
                    }

                    when (section) {
                        MoreSection.PROJECTS -> ProjectPickerScreen(
                            projects = projects,
                            activeId = activeProjectId,
                            onOpen = projectsUi.onOpen,
                            onCreateNew = projectsUi.onCreate,
                            onOpenFolder = projectsUi.onImportFolder,
                            onOpenArchive = projectsUi.onImportArchive,
                            onExport = projectsUi.onExport,
                            onDelete = projectsUi.onDelete,
                            onRename = projectsUi.onRename,
                            onOpenBottomTabs = { onMoreSection(MoreSection.DEFAULT_REPORT) },
                            trash = projectsUi.trash,
                            busyMessage = projectsUi.message,
                        )

                        MoreSection.ABOUT -> io.github.pintofi.beanbook.app.about.AboutSection(
                            onOpenLicences = { onMoreSection(MoreSection.LICENCES) },
                        )

                        MoreSection.STORAGE -> io.github.pintofi.beanbook.app.ui.StorageScreen(
                            modifier = Modifier.padding(padding),
                        )

                        MoreSection.LICENCES -> io.github.pintofi.beanbook.app.ui.LicencesScreen()

                        MoreSection.DIAGNOSTICS -> io.github.pintofi.beanbook.app.ui.DiagnosticsScreen(
                            read = diagnostics.read,
                            onCopy = diagnostics.onCopy,
                            onShare = diagnostics.onShare,
                            onClear = diagnostics.onClear,
                            message = diagnostics.message,
                            readSystem = diagnostics.readSystem,
                            onCopyLine = diagnostics.onCopyLine,
                            onCopyLines = diagnostics.onCopyLines,
                            onShareText = diagnostics.onShareText,
                            modifier = Modifier.padding(padding),
                        )

                        MoreSection.ACCOUNTS -> io.github.pintofi.beanbook.app.ui.AccountsScreen(
                            accounts = ledger?.accounts.orEmpty(),
                            names = ledger?.accountNames ?: io.github.pintofi.beanbook.core.domain.AccountNames.DEFAULT,
                            onSave = onOpenAccount,
                            onEditDetails = onEditAccountDetails,
                            format = ledger?.format ?: io.github.pintofi.beanbook.core.domain.LedgerFormat.PLAIN,
                            message = saveState,
                            projectKey = activeProjectId.orEmpty(),
                            modifier = Modifier.padding(padding),
                        )

                        MoreSection.FILES -> RawEditorScreen(
                            twoPane = twoPane,
                            files = editor.files,
                            state = editor.state,
                            errors = ledger?.errors.orEmpty(),
                            message = editor.message,
                            onOpen = editor.onOpenFile,
                            onClose = editor.onCloseFile,
                            onTextChanged = editor.onTextChanged,
                            onSave = editor.onSaveFile,
                            onDiscardDraft = editor.onDiscardDraft,
                            checks = editor.checks,
                            vocabulary = androidx.compose.runtime.remember(ledger) {
                                ledger?.let { LedgerVocabulary.from(it) }
                            },
                        )

                        MoreSection.ENTRY_FILES ->
                            if (entryFiles != null) {
                                io.github.pintofi.beanbook.app.ui.EntryFilesScreen(entryFiles)
                            } else {
                                androidx.compose.material3.Text(
                                    stringResource(R.string.open_a_ledger_to_choose_where_its_entrie),
                                )
                            }

                        MoreSection.DEFAULT_REPORT -> {
                            val hasDashboards = io.github.pintofi.beanbook.app.ui.dashboardsExtensionLoaded(
                                ledger?.extensionHealth.orEmpty(),
                            )
                            io.github.pintofi.beanbook.app.ui.BottomTabsScreen(
                                tabs = navigation.tabs,
                                defaultReport = io.github.pintofi.beanbook.app.ui.DefaultReport.available(
                                    key = navigation.defaultReport,
                                    hasDashboards = hasDashboards,
                                ),
                                hasDashboards = hasDashboards,
                                mode = navigation.mode,
                                hasLedgerConfig = navigation.hasLedgerConfig,
                                ledgerConfigError = navigation.ledgerConfigError,
                                onModeChange = navigation.onModeChange,
                                onDefaultReport = { navigation.onDefaultReport(it.name) },
                                onTabsChange = navigation.onTabsChange,
                                modifier = Modifier.padding(padding),
                            )
                        }

                        MoreSection.APPEARANCE ->
                            AppearanceScreen(
                                choice = themeChoice,
                                dynamicColour = dynamicColour,
                                dynamicColourSupported =
                                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S,
                                onChoice = onThemeChoice,
                                onDynamicColour = onDynamicColour,
                                hideWidgetAmounts = hideWidgetAmounts,
                                onHideWidgetAmounts = onHideWidgetAmounts,
                            )

                        MoreSection.SCRIPTS ->
                            io.github.pintofi.beanbook.app.ui.ScriptRunnerScreen(
                                running = plugins.scriptRunning,
                                outcome = plugins.scriptOutcome,
                                message = plugins.scriptMessage,
                                bridgeAvailable = currentPluginPolicy().allowsAndroidBridge,
                                onPick = plugins.onPickScript,
                                onCancel = plugins.onCancelScript,
                                saved = plugins.savedScripts,
                                onRunSaved = plugins.onRunSavedScript,
                                onForgetSaved = plugins.onForgetSavedScript,
                            )


                        MoreSection.PLUGINS ->
                            PluginsScreen(
                                rows = plugins.rows,
                                safeMode = plugins.safeMode,
                                policy = currentPluginPolicy(),
                                onInstall = plugins.onInstall,
                                onSetEnabled = plugins.onSetEnabled,
                                onRemove = plugins.onRemove,
                                onSetSafeMode = plugins.onSetSafeMode,
                                packages = plugins.packages,
                                message = plugins.message,
                                // What the last load said about each catalogue plugin's
                                // modules: extension imports and plugin import errors.
                                status = { id ->
                                    // While the ledger or the engine is reloading, the last
                                    // answer may be stale: say so rather than flash an
                                    // error that is about to clear.
                                    val reloading = refreshing ||
                                        engineStatus !is io.github.pintofi.beanbook.core.engine.EngineStatus.Serving
                                    if (reloading) {
                                        return@PluginsScreen io.github.pintofi.beanbook.app.ui.PluginStatus.Checking
                                    }
                                    val modules = plugins.packages.catalogue.entries
                                        .firstOrNull { it.id == id }?.install?.modules.orEmpty()
                                    io.github.pintofi.beanbook.app.ui.pluginStatusFor(
                                        modules = modules,
                                        extensionHealth = ledger?.extensionHealth.orEmpty(),
                                        ledgerPlugins = ledger?.plugins.orEmpty().map { it.name },
                                        errors = ledger?.errors.orEmpty().map { it.message },
                                        safeMode = plugins.safeMode,
                                    )
                                },
                            )


                        MoreSection.REMOTE ->
                            RemoteScreen(
                                status = remote.status,
                                capabilities = remote.capabilities,
                                savedAddress = remote.savedAddress,
                                savedUsername = remote.savedUsername,
                                pendingRetry = remote.pendingRetry,
                                onConnect = remote.onConnect,
                                onDisconnect = remote.onDisconnect,
                                onForget = remote.onForget,
                                onRetryPending = remote.onRetry,
                                onDiscardPending = remote.onDiscard,
                                message = remote.message,
                            )


                        MoreSection.SHARING ->
                            io.github.pintofi.beanbook.app.ui.SharingScreen()

                        MoreSection.GITHUB_SYNC ->
                            githubSync?.let { ui ->
                                io.github.pintofi.beanbook.app.ui.GitHubSyncScreen(
                                    uiState = ui.state,
                                    onSaveConfig = ui.onSaveConfig,
                                    onSaveToken = ui.onSaveToken,
                                    onClearToken = ui.onClearToken,
                                    onSyncNow = ui.onSyncNow,
                                    onRefreshStatus = ui.onRefreshStatus,
                                    onStartSignIn = ui.onStartSignIn,
                                    onCancelSignIn = ui.onCancelSignIn,
                                    onSignOut = ui.onSignOut,
                                    onRefreshRepos = ui.onRefreshRepos,
                                )
                            }

                        MoreSection.MIRROR ->
                            MirrorScreen(
                                enabled = mirror.enabled,
                                folder = mirror.folder,
                                conflicts = mirror.conflicts,
                                status = mirror.status,
                                onChooseFolder = mirror.onChooseFolder,
                                onEnabledChanged = mirror.onEnabledChanged,
                                onSyncNow = mirror.onSyncNow,
                                onKeepMine = mirror.onKeepMine,
                                onKeepTheirs = mirror.onKeepTheirs,
                                message = mirror.message,
                            )


                        MoreSection.BACKUP -> BackupScreen(
                            projectTitle = projects.firstOrNull { it.id == activeProjectId }
                                ?.title.orEmpty(),
                            pendingRestore = backup.pendingRestore,
                            passphraseNeeded = backup.passphraseNeeded,
                            onUnlockRestore = backup.onUnlockRestore,
                            scheduleEnabled = backup.scheduleEnabled,
                            scheduleFolder = backup.scheduleFolder,
                            lastRun = backup.lastRun,
                            rollbackPoints = backup.rollbackPoints,
                            onBackUpNow = backup.onBackUpNow,
                            onChooseRestoreFile = backup.onChooseRestoreFile,
                            onAcceptRestore = backup.onAcceptRestore,
                            loadAppData = backup.loadAppData,
                            onDiscardRestore = backup.onDiscardRestore,
                            onChooseScheduleFolder = backup.onChooseScheduleFolder,
                            onScheduleChanged = backup.onScheduleChanged,
                            scheduleEncryption = backup.scheduleEncryption,
                            message = backup.message,
                        )

                        // Pull down to read the folder and the ledger again: a receipt
                        // saved into the documents folder from elsewhere had no way in.
                        MoreSection.DOCUMENTS -> Refreshable(refreshing, onRefresh) {
                            DocumentsScreen(
                                capture = documentCapture,
                                names = ledger?.accountNames
                                    ?: io.github.pintofi.beanbook.core.domain.AccountNames.DEFAULT,
                                documents = documents,
                                vocabulary = ledger?.let { LedgerVocabulary.from(it) }
                                    ?: LedgerVocabulary(
                                        accounts = emptyList(),
                                        payees = emptyList(),
                                        narrations = emptyList(),
                                        currencies = emptyList(),
                                        tags = emptyList(),
                                    ),
                                onSave = documentsUi.onSave,
                                onDiscard = documentsUi.onDiscardPages,
                                onRefile = documentsUi.onRefile,
                                onUnlink = documentsUi.onUnlink,
                                onDeleteFile = documentsUi.onDeleteFile,
                                trash = documentsUi.trash,
                                onShare = documentsUi.onShare,
                                fileForDocument = documentsUi.fileFor,
                                message = documentsUi.message,
                                mode = documentsTabState.tab,
                                onModeChange = { documentsTabState.tab = it },
                            )
                        }

                    }
                }
            }

            Surface.JOURNAL, Surface.BALANCES -> {
                if (ledger == null) {
                    LoadingOrError(engineStatus, Modifier.padding(padding), onRetry = onEngineRetry)
                } else if (selected == Surface.JOURNAL) {
                    // The open entry lives here rather than in LedgerApp: it means nothing
                    // unless the Journal is showing, and its Back behaviour belongs with it.
                    var openEntry by remember { mutableStateOf<JournalEntry?>(null) }
                    BackHandler(enabled = openEntry != null) { openEntry = null }

                    val entry = openEntry
                    if (entry == null) {
                        Refreshable(refreshing, onRefresh) {
                            JournalScreen(
                                shown ?: ledger,
                                Modifier.padding(padding),
                                onOpenEntry = { openEntry = it },
                                onDeleteEntries = onDeleteEntries,
                            )
                        }
                    } else {
                        EntryDetailScreen(
                            entry = entry,
                            onClone = { onEnterAgain(entry); openEntry = null },
                            onClose = { openEntry = null },
                            onEdit = { onEditEntry(entry); openEntry = null },
                            onDelete = { onDeleteEntry(entry); openEntry = null },
                            onOpenDocument = documentsUi.onShare,
                            fileForDocument = documentsUi.fileFor,
                            format = ledger.format,
                            // What Beancount said about this entry, so the message is where
                            // the entry is rather than only in the list at the top.
                            errors = io.github.pintofi.beanbook.core.domain.JournalErrors
                                .attach(ledger.journal, ledger.errors)[
                                io.github.pintofi.beanbook.core.domain.JournalErrors.keyOf(entry)
                            ].orEmpty(),
                            modifier = Modifier.padding(padding),
                        )
                    }
                } else {
                    Refreshable(refreshing, onRefresh) {
                        BalancesScreen(
                            shown ?: ledger,
                            Modifier.padding(padding),
                            tagSuggestions = tagSuggestions,
                        )
                    }
                }
            }

            Surface.REPORTS -> {
                val serving = engineStatus as? EngineStatus.Serving
                val remoteReports = remote.reports
                val activating = (plugins.packages.catalogue.status as? io.github.pintofi.beanbook.app.plugins.CatalogueStatus.Installing)
                    ?.takeIf { it.progress.stage == io.github.pintofi.beanbook.app.plugins.InstallStage.ACTIVATING }
                if (remoteReports != null) {
                    // Remote mode wins when it is connected: the user pointed the app at
                    // their own server, and showing the local ledger's reports instead
                    // would be showing them someone else's numbers.
                    var problem by remember(remoteReports.url) { mutableStateOf<String?>(null) }
                    if (problem != null) {
                        RemoteReportProblem(problem!!, Modifier.padding(padding))
                    } else {
                        FavaWebView(
                            url = remoteReports.url,
                            allowlist = OriginAllowlist(remoteReports.origins),
                            modifier = Modifier.fillMaxSize().padding(padding),
                            debuggingAllowed = debuggingAllowed,
                            onExternalLink = onOpenExternally,
                            httpAuth = remoteReports.auth,
                            onLoadProblem = { problem = it },
                            sidebarHandle = reportsSidebar,
                            fullscreenHost = chartFullscreenHost,
                        )
                    }
                } else if (serving == null || (ledger == null && activating != null)) {
                    // A plugin install restarts the engine and reads the ledger again: say that,
                    // with the bar, rather than the generic "reading the ledger" page. While the
                    // ledger snapshot has not arrived yet, extensionHealth is empty; deciding
                    // that a plugin failed to load at that moment flashes a false "report plugin
                    // unavailable" notice in front of the loading page.
                    if (activating != null) {
                        val pluginName = plugins.packages.catalogue.entries
                            .firstOrNull { it.id == activating.id }?.name ?: activating.id
                        io.github.pintofi.beanbook.app.ui.ReportPluginActivatingNotice(
                            name = pluginName,
                            progress = activating.progress,
                            modifier = Modifier.fillMaxSize().padding(padding),
                        )
                    } else {
                        LoadingOrError(engineStatus, Modifier.padding(padding), onRetry = onEngineRetry)
                    }
                } else if (ledger == null &&
                    navigation.customReportPath.isNullOrBlank() &&
                    navigation.defaultReport == io.github.pintofi.beanbook.app.ui.DefaultReport.DASHBOARDS.name
                ) {
                    // A pinned dashboards report cannot open until the snapshot says the extension
                    // loaded. Every other report, custom tabs included, has a route Fava can serve
                    // as soon as the engine is up, so do not wait for the native snapshot just to
                    // start the WebView.
                    LoadingOrError(engineStatus, Modifier.padding(padding), onRetry = onEngineRetry)
                } else {
                    // Once per origin and token, not on every recomposition: the cookie has to
                    // be in place before the page loads, and setting it again each time the
                    // screen redraws only flushes the cookie store.
                    if (token != null) {
                        // Returns the token only because `remember` must not return Unit.
                        remember(serving.origin, token) {
                            installSessionToken(serving.origin, token)
                            token
                        }
                    }
                    // Starts at the chosen report, or at the ledger's own index so Fava serves
                    // whatever the file's default-page option asks for; picking a report from the
                    // list overrides it from then on.
                    val extensionHealth = ledger?.extensionHealth.orEmpty()
                    // While Fava is still loading, an empty health map is unknown. Keep a
                    // pinned dashboards route instead of falling back as if the plugin were absent.
                    val dashboardsAvailable = ledger?.extensionHealthComplete == false ||
                        io.github.pintofi.beanbook.app.ui.dashboardsExtensionLoaded(extensionHealth)
                    val openingPath = navigation.customReportPath?.takeIf { it.isNotBlank() }
                        ?: io.github.pintofi.beanbook.app.ui.DefaultReport.available(
                            key = navigation.defaultReport,
                            hasDashboards = dashboardsAvailable,
                        ).path
                    // A custom tab list has no ledger-default report to fall back to. If a
                    // transient recomposition drops the selected tab's path, keep the last
                    // dashboard instead of requesting the bare ledger root (which would load
                    // a second document and race the next dashboard switch).
                    val hasBuiltInReports = navigation.tabs.any {
                        it.builtin == io.github.pintofi.beanbook.app.Surface.REPORTS
                    }
                    var lastReportPath by remember { mutableStateOf(openingPath) }
                    if (openingPath.isNotBlank()) lastReportPath = openingPath
                    val stableOpeningPath = if (!openingPath.isNotBlank() && !hasBuiltInReports) {
                        lastReportPath
                    } else {
                        openingPath
                    }
                    var reportPath by remember(stableOpeningPath) { mutableStateOf(stableOpeningPath) }
                    val catalogue = plugins.packages.catalogue
                    val pluginCatalogue = io.github.pintofi.beanbook.core.data.PluginCatalogue(catalogue.entries)
                    val targetPage = reportPath.trim().ifBlank { ledger?.defaultPage.orEmpty().trim() }
                    // Before the snapshot arrives extensionHealth is empty, so every plugin would
                    // look missing. The page itself reports a real failure; do not cover a working
                    // dashboard with a false "plugin unavailable" notice.
                    val pageProblem = if (ledger == null) {
                        null
                    } else {
                        io.github.pintofi.beanbook.app.ui.reportPluginProblem(
                            page = targetPage,
                            ledger = ledger,
                            catalogue = pluginCatalogue,
                            installed = catalogue.installed,
                            canInstall = catalogue.canInstall,
                            safeMode = plugins.safeMode,
                        )
                    }
                    val requiredProblems = if (ledger == null) {
                        emptyList()
                    } else {
                        io.github.pintofi.beanbook.app.ui.requiredPluginProblems(
                            requiredPlugins = plugins.requiredPlugins,
                            ledger = ledger,
                            catalogue = pluginCatalogue,
                            installed = catalogue.installed,
                            canInstall = catalogue.canInstall,
                            safeMode = plugins.safeMode,
                        ).filterNot { candidate -> pageProblem?.samePluginAs(candidate) == true }
                    }
                    val openPlugins: () -> Unit = {
                        onSelectSurface(Surface.MORE)
                        onMoreSection(MoreSection.PLUGINS)
                    }
                    val installProblem: (io.github.pintofi.beanbook.app.ui.ReportPluginProblem) -> Unit = { problem ->
                        if (problem.catalogueId != null) catalogue.onInstall(problem.catalogueId)
                    }
                    // Kept by the app, so returning to Reports finds the report that was open
                    // rather than starting Fava again. Back first returns to the page the
                    // ledger opens on -- its `default-page` Fava option -- then leaves Reports.
                    val page = io.github.pintofi.beanbook.app.web.LocalReportsPage.current
                    BackHandler(enabled = page?.awayFromLanding == true) {
                        page?.landing?.let { page.load(it) }
                    }
                    val swipeUrls = remember(navigation.tabs, serving.origin, serving.ledgerSlug) {
                        navigation.tabs
                            .mapNotNull { tab ->
                                if (!tab.isCustom) return@mapNotNull null
                                val path = tab.reportPath.trim().trimStart('/')
                                val dashboard = io.github.pintofi.beanbook.app.ui.BottomTabs
                                    .dashboardId(path) ?: return@mapNotNull null
                                val raw = "${serving.origin}/${serving.ledgerSlug}/$path"
                                dashboard to if ('?' in raw || '#' in raw) raw else raw.trimEnd('/') + "/"
                            }
                            .distinctBy { it.first }
                            .map { it.second }
                    }
                    val web: @Composable () -> Unit = {
                        val reportUrl = "${serving.origin}/${serving.ledgerSlug}/$reportPath"
                        FavaWebView(
                            retained = page,
                            // A dashboard page carries a query string; appending the trailing slash
                            // after it would alter the dashboard id.
                            url = if ('?' in reportUrl || '#' in reportUrl) {
                                reportUrl
                            } else {
                                reportUrl.trimEnd('/') + "/"
                            },
                            allowlist = OriginAllowlist(setOf(serving.origin)),
                            modifier = Modifier.fillMaxSize(),
                            debuggingAllowed = debuggingAllowed,
                            onExternalLink = onOpenExternally,
                            // The local server stopped answering: its process is gone. A new
                            // one is started instead of leaving the browser's error page up.
                            onLoadProblem = { onEngineUnreachable() },
                            // A restarted engine always gets a new session token, even if the OS
                            // hands it the same port; reload the retained report for that new
                            // session instead of leaving stale "Failed to fetch" content on screen.
                            reloadKey = token,
                            sidebarHandle = reportsSidebar,
                            fullscreenHost = chartFullscreenHost,
                            swipeUrls = swipeUrls,
                        )
                    }
                    val workingReports: @Composable () -> Unit = {
                        if (requiredProblems.isEmpty()) {
                            web()
                        } else {
                            Column(Modifier.fillMaxSize()) {
                                io.github.pintofi.beanbook.app.ui.RequiredPluginsBanner(
                                    problems = requiredProblems,
                                    plugins = plugins,
                                    onInstall = installProblem,
                                    onOpenPlugins = openPlugins,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                )
                                androidx.compose.foundation.layout.Box(
                                    Modifier.weight(1f).fillMaxWidth(),
                                ) { web() }
                            }
                        }
                    }
                    val reportBody: @Composable () -> Unit = if (pageProblem != null) {
                        val problem = pageProblem
                        val notice: @Composable () -> Unit = {
                            io.github.pintofi.beanbook.app.ui.ReportPluginProblemNotice(
                                problem = problem,
                                plugins = plugins,
                                onInstall = { installProblem(problem) },
                                onOpenPlugins = openPlugins,
                                modifier = Modifier.fillMaxSize(),
                                onOpenNativeReport = { reportPath = ReportPath.INCOME_STATEMENT.path },
                            )
                        }
                        notice
                    } else {
                        workingReports
                    }
                    if (twoPane) {
                        // docs/ux.md section 7: on an expanded window the Fava WebView gets the wider
                        // pane, with the report list beside it.
                        val selectedReport = ReportPath.entries.firstOrNull {
                            it != ReportPath.LEDGER_DEFAULT && it.path == reportPath
                        } ?: ReportPath.LEDGER_DEFAULT
                        ReportsPane(
                            selected = selectedReport,
                            onSelect = { reportPath = it.path },
                            modifier = Modifier.fillMaxSize().padding(padding),
                            report = reportBody,
                        )
                    } else {
                        androidx.compose.foundation.layout.Box(
                            Modifier.fillMaxSize().padding(padding),
                        ) { reportBody() }
                    }
                }
            }
        }
    }
}

/**
 * Pull down to read the open ledger from disk again.
 *
 * The file watcher catches most outside changes by itself; this is for the ones it cannot see
 * (a folder that only changes while the app is closed, a provider that sends no events), and
 * for anyone who wants to be sure.
 *
 * **Only on the surfaces that draw ledger data, and Documents.** Reports is Fava's own page inside a
 * WebView and has its own reload; the file editor holds an unsaved draft that a reload would
 * be entitled to lose; and the entry detail view is about one entry, which a reload could
 * remove from under it. Adding the gesture there would offer a promise this cannot keep.
 *
 * The indicator is worth the wiring rather than being decoration: a reload is seconds, not
 * milliseconds, on a large ledger — far past the point where a user assumes the pull did
 * nothing and pulls again (the Doherty Threshold).
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun Refreshable(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    content: @Composable () -> Unit,
) {
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        content()
    }
}
