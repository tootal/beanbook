package io.github.pintofi.beanbook.app.ui

import io.github.pintofi.beanbook.app.Strings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.github.GitHubSyncUiState
import io.github.pintofi.beanbook.app.ui.theme.Measure
import io.github.pintofi.beanbook.app.ui.theme.readableMeasureCentred
import io.github.pintofi.beanbook.core.data.github.GitHubCommitSummary
import io.github.pintofi.beanbook.core.data.github.GitHubSyncConfig
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** UI callbacks and state for the GitHub Sync screen. */
data class GitHubSyncUi(
    val state: GitHubSyncUiState,
    val onSaveConfig: (GitHubSyncConfig) -> Unit,
    val onSaveToken: (CharArray) -> Unit,
    val onClearToken: () -> Unit,
    val onSyncNow: (GitHubSyncConfig) -> Unit,
    val onRefreshStatus: () -> Unit = {},
    val onStartSignIn: (customClientId: String) -> Unit = {},
    val onCancelSignIn: () -> Unit = {},
    val onSignOut: () -> Unit = {},
    val onRefreshRepos: () -> Unit = {},
)

/**
 * Configures one-way incremental sync from a private GitHub repository into app-private
 * storage (`filesDir`), keeping credentials encrypted in Android Keystore.
 */
@Composable
fun GitHubSyncScreen(
    uiState: GitHubSyncUiState,
    onSaveConfig: (GitHubSyncConfig) -> Unit,
    onSaveToken: (CharArray) -> Unit,
    onClearToken: () -> Unit,
    onSyncNow: (GitHubSyncConfig) -> Unit,
    modifier: Modifier = Modifier,
    showTopBack: Boolean = false,
    onBack: () -> Unit = {},
    onRefreshStatus: () -> Unit = {},
    onStartSignIn: (customClientId: String) -> Unit = {},
    onCancelSignIn: () -> Unit = {},
    onSignOut: () -> Unit = {},
    onRefreshRepos: () -> Unit = {},
) {
    val cfg = uiState.config
    val configured = uiState.isConfigured
    var configExpanded by rememberSaveable { mutableStateOf(!configured) }
    var repo by remember(cfg.repo) { mutableStateOf(cfg.repo) }
    var branch by remember(cfg.branch) { mutableStateOf(cfg.branch) }
    var projectId by remember(cfg.projectId) { mutableStateOf(cfg.projectId) }
    var rootFile by remember(cfg.rootFile) { mutableStateOf(cfg.rootFile) }
    var excludesText by remember(cfg.excludePrefixes) {
        mutableStateOf(cfg.excludePrefixes.joinToString(", "))
    }
    var skipIncludesText by remember(cfg.skipIncludes) {
        mutableStateOf(cfg.skipIncludes.joinToString(", "))
    }
    var skipPluginsText by remember(cfg.skipPlugins) {
        mutableStateOf(cfg.skipPlugins.joinToString(", "))
    }
    var pythonDirsText by remember(cfg.pythonDirs) {
        mutableStateOf(cfg.pythonDirs.joinToString(", "))
    }
    var requiredPluginsText by remember(cfg.requiredPlugins) {
        mutableStateOf(cfg.requiredPlugins.joinToString(", "))
    }
    var customClientId by remember(cfg.customClientId) { mutableStateOf(cfg.customClientId) }
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var tokenInput by remember { mutableStateOf("") }
    var showToken by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current

    fun currentConfig() = GitHubSyncConfig(
        repo = repo.trim(),
        branch = branch.trim().ifBlank { "main" },
        projectId = projectId.trim().ifBlank { GitHubSyncConfig.DEFAULT_PROJECT_ID },
        rootFile = rootFile.trim().ifBlank { GitHubSyncConfig.DEFAULT_ROOT_FILE },
        excludePrefixes = GitHubSyncConfig.parseList(excludesText),
        skipIncludes = GitHubSyncConfig.parseList(skipIncludesText),
        skipPlugins = GitHubSyncConfig.parseList(skipPluginsText),
        pythonDirs = GitHubSyncConfig.parseList(pythonDirsText),
        requiredPlugins = GitHubSyncConfig.parseList(requiredPluginsText),
        customClientId = customClientId.trim(),
    )

    fun openExternalUrl(url: String) {
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun copyAndOpenDeviceFlow(userCode: String, verificationUri: String) {
        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("GitHub device code", userCode))
        openExternalUrl(verificationUri)
    }

    LaunchedEffect(uiState.hasOAuthToken) {
        if (uiState.hasOAuthToken && uiState.authorizedRepos.isEmpty() && !uiState.reposLoading) {
            onRefreshRepos()
        }
    }

    LaunchedEffect(configured, cfg.repo, cfg.branch, uiState.lastSyncedTree) {
        if (configured) onRefreshStatus()
    }

    Column(modifier = modifier.verticalScroll(rememberScrollState())) {
        if (showTopBack) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, top = 8.dp, end = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.semantics { contentDescription = Strings.get(R.string.back_cd) },
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                }
                Text(stringResource(R.string.gh_sync_title), style = MaterialTheme.typography.titleLarge)
            }
        }

        FolioPage(modifier = Modifier.readableMeasureCentred()) {
            if (configured) {
                GitHubSyncStatusSection(
                    uiState = uiState,
                    onSyncNow = { onSyncNow(uiState.config) },
                    onRefreshStatus = onRefreshStatus,
                )
                val repoLabel = if (cfg.repo.isNotBlank()) {
                    cfg.repo
                } else {
                    stringResource(R.string.gh_sync_repo_heading)
                }
                FolioToggleHeading(
                    text = stringResource(R.string.gh_sync_config_heading),
                    count = stringResource(R.string.gh_sync_config_summary, repoLabel, cfg.branch),
                    expanded = configExpanded,
                    onToggle = { configExpanded = !configExpanded },
                )
            } else {
                Text(
                    stringResource(R.string.gh_sync_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Measure.tight),
                )
                uiState.progressText?.let {
                    StatusLine(it, modifier = Modifier.padding(horizontal = Measure.indent))
                }
                uiState.error?.let { err ->
                    Notice(NoticeTone.PROBLEM) {
                        Text(err, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                uiState.notice?.takeIf { uiState.error == null }?.let { msg ->
                    Notice(NoticeTone.QUIET) {
                        Text(msg, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (uiState.lastSyncedTree != null) {
                    val timeLabel = uiState.lastSyncedAtMs?.let { formatTimestamp(it) }.orEmpty()
                    val shortSha = uiState.lastSyncedTree.take(8)
                    FolioNote(stringResource(R.string.gh_sync_last_tree, shortSha, timeLabel))
                }
            }

            if (!configured || configExpanded) {
                FolioHeading(stringResource(R.string.gh_sync_account_heading))
                FolioGroup {
                    item {
                        FolioBody {
                            GitHubAccountSection(
                                uiState = uiState,
                                customClientId = customClientId,
                                selectedRepo = repo,
                                onStartSignIn = { onStartSignIn(customClientId) },
                                onCancelSignIn = onCancelSignIn,
                                onSignOut = onSignOut,
                                onRefreshRepos = onRefreshRepos,
                                onOpenInstallApp = { openExternalUrl(uiState.installAppUrl) },
                                onCopyAndOpenDevice = { code, uri -> copyAndOpenDeviceFlow(code, uri) },
                                onPickRepo = { picked ->
                                    repo = picked.fullName
                                    branch = picked.defaultBranch
                                },
                            )
                        }
                    }
                }

                FolioHeading(stringResource(R.string.gh_sync_repo_heading))
                FolioGroup {
                    item {
                        FolioBody {
                            OutlinedTextField(
                                value = repo,
                                onValueChange = { repo = it },
                                label = { Text(stringResource(R.string.gh_sync_repo_label)) },
                                placeholder = { Text("owner/ledger-repo") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = branch,
                                onValueChange = { branch = it },
                                label = { Text(stringResource(R.string.gh_sync_branch_label)) },
                                placeholder = { Text("main") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = projectId,
                                onValueChange = { projectId = it },
                                label = { Text(stringResource(R.string.gh_sync_project_id_label)) },
                                placeholder = { Text(GitHubSyncConfig.DEFAULT_PROJECT_ID) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = rootFile,
                                onValueChange = { rootFile = it },
                                label = { Text(stringResource(R.string.gh_sync_root_file_label)) },
                                placeholder = { Text(GitHubSyncConfig.DEFAULT_ROOT_FILE) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                val advancedSummary = when (uiState.authMode) {
                    io.github.pintofi.beanbook.app.github.GitHubAuthMode.PAT -> stringResource(R.string.gh_sync_auth_mode_pat)
                    io.github.pintofi.beanbook.app.github.GitHubAuthMode.OAUTH -> stringResource(R.string.gh_sync_auth_mode_oauth)
                    io.github.pintofi.beanbook.app.github.GitHubAuthMode.NONE -> stringResource(R.string.gh_sync_auth_mode_none)
                }
                FolioToggleHeading(
                    text = stringResource(R.string.gh_sync_advanced_heading),
                    count = advancedSummary,
                    expanded = advancedExpanded,
                    onToggle = { advancedExpanded = !advancedExpanded },
                )
                if (advancedExpanded) {
                    FolioGroup {
                        item {
                            FolioBody {
                                Text(
                                    stringResource(
                                        if (uiState.hasPatToken) R.string.gh_sync_token_saved else R.string.gh_sync_token_missing,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedTextField(
                                    value = tokenInput,
                                    onValueChange = { tokenInput = it },
                                    label = { Text(stringResource(R.string.gh_sync_pat_label)) },
                                    singleLine = true,
                                    visualTransformation = if (showToken) {
                                        VisualTransformation.None
                                    } else {
                                        PasswordVisualTransformation()
                                    },
                                    trailingIcon = {
                                        val toggleCd = stringResource(
                                            if (showToken) R.string.gh_sync_hide_token_cd else R.string.gh_sync_show_token_cd,
                                        )
                                        IconButton(onClick = { showToken = !showToken }) {
                                            Icon(
                                                if (showToken) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                                contentDescription = toggleCd,
                                            )
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            val chars = tokenInput.trim().toCharArray()
                                            tokenInput = ""
                                            onSaveToken(chars)
                                        },
                                        enabled = tokenInput.isNotBlank() && !uiState.running,
                                    ) { Text(stringResource(R.string.gh_sync_save_token)) }
                                    if (uiState.hasPatToken) {
                                        OutlinedButton(
                                            onClick = onClearToken,
                                            enabled = !uiState.running,
                                        ) { Text(stringResource(R.string.gh_sync_clear_token)) }
                                    }
                                }
                                OutlinedTextField(
                                    value = customClientId,
                                    onValueChange = { customClientId = it },
                                    label = { Text(stringResource(R.string.gh_sync_custom_client_id_label)) },
                                    placeholder = { Text(io.github.pintofi.beanbook.core.data.github.GitHubAuthClient.DEFAULT_GITHUB_APP_CLIENT_ID) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(
                                    stringResource(R.string.gh_sync_custom_client_id_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                FolioHeading(stringResource(R.string.gh_sync_filtering_heading))
                FolioGroup {
                    item {
                        FolioBody {
                            OutlinedTextField(
                                value = excludesText,
                                onValueChange = { excludesText = it },
                                label = { Text(stringResource(R.string.gh_sync_exclude_label)) },
                                placeholder = { Text("documents, archive, tests") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = skipIncludesText,
                                onValueChange = { skipIncludesText = it },
                                label = { Text(stringResource(R.string.gh_sync_skip_includes_label)) },
                                placeholder = { Text("documents/index.bean") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = skipPluginsText,
                                onValueChange = { skipPluginsText = it },
                                label = { Text(stringResource(R.string.gh_sync_skip_plugins_label)) },
                                placeholder = { Text("fava.plugins.link_documents") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = pythonDirsText,
                                onValueChange = { pythonDirsText = it },
                                label = { Text(stringResource(R.string.gh_sync_python_dirs_label)) },
                                placeholder = { Text("plugins/custom-ext") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = requiredPluginsText,
                                onValueChange = { requiredPluginsText = it },
                                label = { Text(stringResource(R.string.gh_sync_required_plugins_label)) },
                                placeholder = { Text("fava-dashboards") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
                FolioNote(stringResource(R.string.gh_sync_filtering_note))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { onSaveConfig(currentConfig()) },
                        enabled = !uiState.running,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp),
                    ) { Text(stringResource(R.string.gh_sync_save_settings)) }
                    if (!configured) {
                        Button(
                            onClick = {
                                if (tokenInput.isNotBlank()) {
                                    val chars = tokenInput.trim().toCharArray()
                                    tokenInput = ""
                                    onSaveToken(chars)
                                }
                                onSyncNow(currentConfig())
                            },
                            enabled = repo.isNotBlank() && !uiState.running,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 52.dp),
                        ) {
                            Text(
                                stringResource(
                                    if (uiState.running) R.string.gh_sync_syncing else R.string.gh_sync_now,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * The configured view: current sync state, the sync action, and what changed on the cloud.
 */
@Composable
private fun GitHubSyncStatusSection(
    uiState: GitHubSyncUiState,
    onSyncNow: () -> Unit,
    onRefreshStatus: () -> Unit,
) {
    val configKey = uiState.config.repo.trim() + "#" + uiState.config.branch.trim()
    var commitsExpanded by rememberSaveable(configKey) { mutableStateOf(false) }
    val commits = uiState.recentCommits
    val visibleCommits = if (commitsExpanded) commits else commits.take(CLOUD_COMMITS_PREVIEW)
    val syncedBoundary = remember(commits, uiState.lastSyncedTree) {
        syncedCommitBoundary(commits, uiState.lastSyncedTree)
    }
    val lastSyncDetail: String? = if (uiState.lastSyncedTree != null) {
        val timeLabel = uiState.lastSyncedAtMs?.let { formatTimestamp(it) }.orEmpty()
        stringResource(R.string.gh_sync_last_sync, timeLabel, uiState.lastSyncedTree.take(8))
    } else {
        null
    }
    val headline = when {
        uiState.running -> stringResource(R.string.gh_sync_syncing)
        uiState.lastSyncedTree == null -> stringResource(R.string.gh_sync_status_not_synced)
        uiState.cloudHeadTreeSha != null && uiState.cloudHeadTreeSha != uiState.lastSyncedTree ->
            stringResource(R.string.gh_sync_status_behind)
        uiState.cloudHeadTreeSha != null -> stringResource(R.string.gh_sync_status_synced)
        uiState.statusLoading -> stringResource(R.string.gh_sync_status_checking)
        else -> stringResource(R.string.gh_sync_status_unknown)
    }
    val isUpToDate = uiState.cloudHeadTreeSha != null &&
        uiState.cloudHeadTreeSha == uiState.lastSyncedTree
    val awaitingFirstStatus = uiState.statusLoading && uiState.cloudHeadTreeSha == null &&
        uiState.lastSyncedTree != null
    val showSyncAction = uiState.running || (!isUpToDate && !awaitingFirstStatus)

    FolioHeading(
        text = stringResource(R.string.gh_sync_status_heading),
        trailing = {
            IconButton(
                onClick = onRefreshStatus,
                enabled = !uiState.statusLoading && !uiState.running,
            ) {
                if (uiState.statusLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Icon(
                        Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.gh_sync_refresh_status_cd),
                    )
                }
            }
        },
    )
    FolioGroup {
        item {
            FolioBody {
                Column(verticalArrangement = Arrangement.spacedBy(Measure.tight)) {
                    Text(
                        headline,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    lastSyncDetail?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    uiState.error?.let { err ->
        Notice(NoticeTone.PROBLEM) {
            Text(err, style = MaterialTheme.typography.bodyMedium)
        }
    }
    uiState.notice?.takeIf { uiState.error == null }?.let { msg ->
        Notice(NoticeTone.QUIET) {
            Text(msg, style = MaterialTheme.typography.bodyMedium)
        }
    }

    if (showSyncAction) {
        Button(
            onClick = onSyncNow,
            enabled = !uiState.running,
            colors = ButtonDefaults.buttonColors(
                disabledContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
                disabledContentColor = MaterialTheme.colorScheme.onPrimary,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = if (uiState.running) 64.dp else 52.dp),
        ) {
            if (uiState.running) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = LocalContentColor.current,
                        )
                        Text(stringResource(R.string.gh_sync_syncing))
                    }
                    uiState.progressText?.let { progress ->
                        Text(
                            progress,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            } else {
                Text(stringResource(R.string.gh_sync_now))
            }
        }
        if (uiState.running) {
            val progress: (() -> Float)? = if (uiState.progressTotal > 0) {
                { (uiState.progressCompleted.toFloat() / uiState.progressTotal).coerceIn(0f, 1f) }
            } else {
                null
            }
            LedgerProgressRule(
                progress = progress,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }

    FolioHeading(stringResource(R.string.gh_sync_cloud_recent_heading))
    when {
        commits.isNotEmpty() -> {
            FolioNote(stringResource(R.string.gh_sync_cloud_recent_note))
            FolioGroup {
                visibleCommits.forEachIndexed { index, commit ->
                    item {
                        GitHubCommitRow(
                            commit = commit,
                            synced = index >= syncedBoundary,
                        )
                    }
                }
            }
            if (commits.size > CLOUD_COMMITS_PREVIEW) {
                TextButton(
                    onClick = { commitsExpanded = !commitsExpanded },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    if (commitsExpanded) {
                        Text(stringResource(R.string.gh_sync_collapse_commits))
                    } else {
                        Text(
                            stringResource(
                                R.string.gh_sync_expand_commits,
                                commits.size - CLOUD_COMMITS_PREVIEW,
                            ),
                        )
                    }
                }
            }
            uiState.statusError?.let { err ->
                FolioNote(stringResource(R.string.gh_sync_status_check_failed, err))
            }
        }
        uiState.statusLoading -> FolioNote(stringResource(R.string.gh_sync_cloud_loading))
        uiState.statusError != null -> {
            FolioNote(stringResource(R.string.gh_sync_status_check_failed, uiState.statusError))
        }
        else -> FolioNote(stringResource(R.string.gh_sync_cloud_empty))
    }
    if (uiState.statusError != null && !uiState.statusLoading && !uiState.running) {
        OutlinedButton(
            onClick = onRefreshStatus,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
        ) {
            Text(stringResource(R.string.gh_sync_retry_status))
        }
    }
}

@Composable
private fun GitHubCommitRow(commit: GitHubCommitSummary, synced: Boolean) {
    val shortSha = commit.sha.take(7)
    val timeLabel = commit.committedAtEpochMs.takeIf { it > 0 }?.let { formatTimestamp(it) }
    val meta = listOfNotNull(shortSha, commit.author.takeIf { it.isNotBlank() }, timeLabel)
        .joinToString(" · ")
    FolioBody {
        Text(commit.title, style = MaterialTheme.typography.bodyLarge)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Measure.snug),
        ) {
            Text(
                meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                stringResource(
                    if (synced) R.string.gh_sync_commit_synced else R.string.gh_sync_commit_pending,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (synced) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.primary
                },
            )
        }
    }
}

/**
 * Commits newer than [lastSyncedTree] sit before its index in GitHub's newest-first list.
 * Matching uses each commit's root tree, because the manifest records a tree sha and never a
 * commit sha; when it is absent from the fetched window, every fetched commit is treated as newer.
 */
private fun syncedCommitBoundary(commits: List<GitHubCommitSummary>, lastSyncedTree: String?): Int {
    if (lastSyncedTree.isNullOrBlank()) return commits.size
    val index = commits.indexOfFirst { it.treeSha == lastSyncedTree }
    return if (index >= 0) index else commits.size
}

private const val CLOUD_COMMITS_PREVIEW = 5

private fun formatTimestamp(epochMs: Long): String =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(epochMs))

@Composable
private fun GitHubAccountSection(
    uiState: GitHubSyncUiState,
    customClientId: String,
    selectedRepo: String,
    onStartSignIn: () -> Unit,
    onCancelSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onRefreshRepos: () -> Unit,
    onOpenInstallApp: () -> Unit,
    onCopyAndOpenDevice: (userCode: String, verificationUri: String) -> Unit,
    onPickRepo: (io.github.pintofi.beanbook.core.data.github.GitHubRepoSummary) -> Unit,
) {
    val deviceFlow = uiState.deviceFlow
    when {
        deviceFlow != null -> {
            if (deviceFlow.requesting) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(
                        stringResource(R.string.gh_sync_oauth_requesting),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else if (!deviceFlow.userCode.isNullOrBlank()) {
                Text(
                    stringResource(R.string.gh_sync_oauth_code_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    deviceFlow.userCode,
                    style = MaterialTheme.typography.headlineMedium,
                )
                Button(
                    onClick = { onCopyAndOpenDevice(deviceFlow.userCode, deviceFlow.verificationUri) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.gh_sync_oauth_copy_and_open))
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(
                        stringResource(R.string.gh_sync_oauth_waiting),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            OutlinedButton(
                onClick = onCancelSignIn,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.gh_sync_oauth_cancel))
            }
        }
        uiState.hasOAuthToken -> {
            val accountLabel = uiState.oauthLogin?.takeIf { it.isNotBlank() }?.let { "@$it" }
                ?: stringResource(R.string.gh_sync_oauth_connected_generic)
            Text(
                stringResource(R.string.gh_sync_oauth_signed_in_as, accountLabel),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (uiState.authMode == io.github.pintofi.beanbook.app.github.GitHubAuthMode.PAT) {
                Text(
                    stringResource(R.string.gh_sync_oauth_inactive_using_pat),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenInstallApp) {
                    Text(stringResource(R.string.gh_sync_oauth_manage_repos))
                }
                OutlinedButton(
                    onClick = onSignOut,
                    enabled = !uiState.running,
                ) {
                    Text(stringResource(R.string.gh_sync_oauth_sign_out))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.gh_sync_oauth_repos_heading),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(
                    onClick = onRefreshRepos,
                    enabled = !uiState.reposLoading,
                ) {
                    Text(
                        stringResource(
                            if (uiState.reposLoading) R.string.gh_sync_oauth_repos_loading else R.string.gh_sync_oauth_repos_refresh,
                        ),
                    )
                }
            }
            uiState.reposError?.let { err ->
                Text(
                    err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (uiState.authorizedRepos.isEmpty() && !uiState.reposLoading) {
                Text(
                    stringResource(R.string.gh_sync_oauth_repos_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                uiState.authorizedRepos.forEach { item ->
                    val isSelected = selectedRepo.trim().equals(item.fullName, ignoreCase = true)
                    val visibilityLabel = stringResource(
                        if (item.isPrivate) R.string.gh_sync_repo_private else R.string.gh_sync_repo_public,
                    )
                    OutlinedButton(
                        onClick = { onPickRepo(item) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (isSelected) "✓ ${item.fullName}" else item.fullName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "$visibilityLabel · ${item.defaultBranch}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        else -> {
            Text(
                stringResource(
                    if (uiState.hasPatToken) R.string.gh_sync_oauth_intro_with_pat else R.string.gh_sync_oauth_intro,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onStartSignIn,
                enabled = !uiState.running,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.gh_sync_oauth_sign_in))
            }
            if (customClientId.isNotBlank()) {
                Text(
                    stringResource(R.string.gh_sync_oauth_using_custom_app),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}