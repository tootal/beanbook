package io.github.pintofi.beanbook.app.github

import io.github.pintofi.beanbook.app.diagnostics.Diagnostics
import io.github.pintofi.beanbook.core.data.ProjectWorkspace
import io.github.pintofi.beanbook.core.data.github.GitHubApiClient
import io.github.pintofi.beanbook.core.data.github.GitHubCommitSummary
import io.github.pintofi.beanbook.core.data.github.GitHubSyncConfig
import io.github.pintofi.beanbook.core.data.github.GitHubSyncEngine
import io.github.pintofi.beanbook.core.data.github.GitHubSyncManifest
import io.github.pintofi.beanbook.core.data.github.GitHubSyncResult
import io.github.pintofi.beanbook.core.data.github.HttpsGitHubTransport
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.Strings

/** Snapshot of GitHub sync settings and active operation state for the UI. */
data class GitHubSyncUiState(
    val config: GitHubSyncConfig = GitHubSyncConfig(repo = ""),
    val hasToken: Boolean = false,
    val running: Boolean = false,
    val progressText: String? = null,
    val lastSyncedTree: String? = null,
    val lastSyncedAtMs: Long? = null,
    val lastResultSummary: String? = null,
    val error: String? = null,
    val notice: String? = null,
    val recentCommits: List<GitHubCommitSummary> = emptyList(),
    /** Root tree of the cloud branch head -- comparable with [lastSyncedTree]. */
    val cloudHeadTreeSha: String? = null,
    val statusLoading: Boolean = false,
    val statusError: String? = null,
    val progressCompleted: Int = 0,
    val progressTotal: Int = 0,
) {
    /** Both a repository and a token are stored, so the status card and top sync button apply. */
    val isConfigured: Boolean
        get() = hasToken && config.repo.isNotBlank() &&
            runCatching { config.validatedOwnerAndRepo() }.isSuccess
}

/**
 * Coordinates configuration persistence, Keystore PAT management, and incremental sync
 * into [ProjectWorkspace] app-private storage.
 */
class GitHubSyncController(
    private val workspace: ProjectWorkspace,
    private val stateDir: File,
    private val scope: CoroutineScope,
    private val onSynced: (projectId: String) -> Unit,
) {
    private val settings = GitHubSyncSettings(stateDir)
    private val client = GitHubApiClient(HttpsGitHubTransport())
    private val engine = GitHubSyncEngine(client)

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<GitHubSyncUiState> = _state.asStateFlow()

    private val _syncedEvent = MutableStateFlow<Pair<String, Long>?>(null)
    val syncedEvent: StateFlow<Pair<String, Long>?> = _syncedEvent.asStateFlow()

    private var statusRequestSeq = 0

    private fun initialState(): GitHubSyncUiState {
        val config = settings.loadConfig()
        val manifest = config.projectId.takeIf { it.isNotBlank() }?.let { id ->
            GitHubSyncManifest.read(GitHubSyncManifest.fileFor(stateDir, id))
        }
        return GitHubSyncUiState(
            config = config,
            hasToken = settings.hasToken(),
            lastSyncedTree = manifest?.treeSha,
            lastSyncedAtMs = manifest?.syncedAtEpochMs,
        )
    }

    fun saveConfig(config: GitHubSyncConfig): Boolean {
        return try {
            config.validatedOwnerAndRepo()
            settings.saveConfig(config)
            val saved = settings.loadConfig()
            val previous = _state.value.config
            val targetChanged = saved.repo.trim() != previous.repo.trim() ||
                saved.branch.trim() != previous.branch.trim()
            _state.value = _state.value.copy(
                config = saved,
                error = null,
                notice = Strings.get(R.string.github_settings_saved),
                recentCommits = if (targetChanged) emptyList() else _state.value.recentCommits,
                cloudHeadTreeSha = if (targetChanged) null else _state.value.cloudHeadTreeSha,
                statusLoading = if (targetChanged) false else _state.value.statusLoading,
                statusError = if (targetChanged) null else _state.value.statusError,
            )
            true
        } catch (invalid: IllegalArgumentException) {
            _state.value = _state.value.copy(
                error = invalid.message ?: Strings.get(R.string.github_invalid_settings),
                notice = null,
            )
            false
        }
    }

    fun saveToken(token: CharArray) {
        val copy = token.copyOf()
        token.fill('\u0000')
        try {
            if (copy.isEmpty()) {
                _state.value = _state.value.copy(error = Strings.get(R.string.github_token_empty), notice = null)
                return
            }
            settings.storeToken(copy)
            _state.value = _state.value.copy(
                hasToken = true,
                error = null,
                notice = Strings.get(R.string.github_token_saved),
            )
        } finally {
            copy.fill('\u0000')
        }
    }

    fun clearToken() {
        statusRequestSeq++
        settings.clearToken()
        _state.value = _state.value.copy(
            hasToken = false,
            error = null,
            notice = Strings.get(R.string.github_token_removed),
            recentCommits = emptyList(),
            cloudHeadTreeSha = null,
            statusLoading = false,
            statusError = null,
        )
    }

    fun syncNow(configOverride: GitHubSyncConfig? = null) {
        if (_state.value.running) return
        val targetConfig = configOverride ?: _state.value.config
        if (!saveConfig(targetConfig)) return

        statusRequestSeq++
        _state.value = _state.value.copy(
            running = true,
            progressText = Strings.get(R.string.github_starting_sync),
            progressCompleted = 0,
            progressTotal = 0,
            statusLoading = false,
            statusError = null,
            error = null,
            notice = null,
        )

        scope.launch {
            val token = withContext(Dispatchers.IO) { settings.readToken() }
            try {
                val result: GitHubSyncResult = engine.sync(
                    config = targetConfig,
                    token = token,
                    workspace = workspace,
                    stateDir = stateDir,
                    onProgress = { progress ->
                        val msg = if (progress.total > 0) {
                            Strings.get(R.string.github_progress, progress.phase, progress.completed, progress.total)
                        } else {
                            progress.phase
                        }
                        _state.value = _state.value.copy(
                            progressText = msg,
                            progressCompleted = progress.completed,
                            progressTotal = progress.total,
                        )
                    },
                )
                if (result.usedRepoConfig) {
                    withContext(Dispatchers.IO) { settings.saveConfig(result.effectiveConfig) }
                }
                val suffix = if (result.usedRepoConfig) " " + Strings.get(R.string.github_using_repo_config) else ""
                val summary = Strings.get(R.string.github_synced_summary, result.totalFiles, result.downloadedCount, result.skippedCount, result.deletedCount) + suffix
                Diagnostics.i(TAG, summary)
                statusRequestSeq++
                _state.value = _state.value.copy(
                    config = if (result.usedRepoConfig) result.effectiveConfig else _state.value.config,
                    running = false,
                    progressText = null,
                    progressCompleted = 0,
                    progressTotal = 0,
                    lastSyncedTree = result.treeSha,
                    lastSyncedAtMs = System.currentTimeMillis(),
                    lastResultSummary = summary,
                    cloudHeadTreeSha = result.treeSha,
                    statusLoading = false,
                    statusError = null,
                    error = null,
                    notice = summary,
                )
                refreshCloudStatus()
                onSynced(result.projectId)
                _syncedEvent.value = result.projectId to System.currentTimeMillis()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (io: IOException) {
                Diagnostics.w(TAG, "GitHub sync network/IO failure", io)
                _state.value = _state.value.copy(
                    running = false,
                    progressText = null,
                    progressCompleted = 0,
                    progressTotal = 0,
                    error = io.message ?: Strings.get(R.string.github_network_error),
                )
            } catch (invalid: IllegalArgumentException) {
                Diagnostics.w(TAG, "GitHub sync validation failure", invalid)
                _state.value = _state.value.copy(
                    running = false,
                    progressText = null,
                    progressCompleted = 0,
                    progressTotal = 0,
                    error = invalid.message ?: Strings.get(R.string.github_invalid_repo),
                )
            } catch (state: IllegalStateException) {
                Diagnostics.w(TAG, "GitHub sync state failure", state)
                _state.value = _state.value.copy(
                    running = false,
                    progressText = null,
                    progressCompleted = 0,
                    progressTotal = 0,
                    error = state.message ?: Strings.get(R.string.github_sync_failed),
                )
            } finally {
                token?.fill('\u0000')
            }
        }
    }

    /**
     * Fetches the branch's latest commits and head tree so the status card can say whether this
     * device is current. Only runs once a repository and token are configured.
     */
    fun refreshCloudStatus() {
        val snapshot = _state.value
        if (!snapshot.isConfigured || snapshot.statusLoading || snapshot.running) return
        val config = snapshot.config
        val (owner, repo) = runCatching { config.validatedOwnerAndRepo() }.getOrNull() ?: return
        val targetRepo = config.repo.trim()
        val branch = config.branch.trim()
        val requestId = ++statusRequestSeq
        _state.value = snapshot.copy(statusLoading = true, statusError = null)
        Diagnostics.i(TAG, "Cloud status check started: $owner/$repo@$branch")

        scope.launch {
            var token: CharArray? = null
            try {
                token = withContext(Dispatchers.IO) { settings.readToken() }
                val (commits, cloudTreeSha) = withContext(Dispatchers.IO) {
                    val remoteCommits = client.fetchRecentCommits(
                        owner = owner,
                        repo = repo,
                        branch = branch,
                        token = token,
                        limit = RECENT_COMMITS_FETCH_LIMIT,
                    )
                    Diagnostics.i(TAG, "Recent commits fetched: ${remoteCommits.size}")
                    val treeSha = client.fetchBranchTreeSha(owner, repo, branch, token)
                    Diagnostics.i(TAG, "Cloud branch tree fetched: ${treeSha.take(8)}")
                    remoteCommits to treeSha
                }
                if (!isCurrentStatusRequest(requestId, targetRepo, branch)) {
                    Diagnostics.i(TAG, "Discarded stale cloud status result")
                    return@launch
                }
                _state.value = _state.value.copy(
                    recentCommits = commits,
                    cloudHeadTreeSha = cloudTreeSha,
                    statusLoading = false,
                    statusError = null,
                )
                Diagnostics.i(TAG, "Cloud status check finished: ${commits.size} commit(s)")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Diagnostics.w(TAG, "GitHub cloud status refresh failed", failure)
                if (!isCurrentStatusRequest(requestId, targetRepo, branch)) return@launch
                _state.value = _state.value.copy(
                    statusLoading = false,
                    statusError = failure.message ?: Strings.get(R.string.github_could_not_check_cloud),
                )
            } finally {
                token?.fill('\u0000')
            }
        }
    }

    private fun isCurrentStatusRequest(requestId: Int, repoConfig: String, branch: String): Boolean {
        val current = _state.value
        return requestId == statusRequestSeq &&
            current.isConfigured &&
            current.config.repo.trim() == repoConfig &&
            current.config.branch.trim() == branch
    }

    /**
     * Resolves configured project-relative Python extension directories inside [projectRoot]
     * so synced pure-Python Fava extensions load automatically in `:engine`.
     */
    fun extraPythonDirsFor(projectRoot: File): List<String> {
        val config = _state.value.config
        if (config.projectId.trim() != projectRoot.name || config.pythonDirs.isEmpty()) {
            return emptyList()
        }
        val canonicalRoot = runCatching { projectRoot.canonicalFile }.getOrNull() ?: return emptyList()
        val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar) + File.separatorChar
        return config.pythonDirs.mapNotNull { rel ->
            val valid = ProjectWorkspace.validRoot(rel.trim()) ?: return@mapNotNull null
            val candidate = runCatching { canonicalRoot.resolve(valid).canonicalFile }.getOrNull()
                ?: return@mapNotNull null
            val inside = candidate.path == canonicalRoot.path || candidate.path.startsWith(rootPrefix)
            candidate.absolutePath.takeIf { inside && candidate.isDirectory }
        }
    }

    private companion object {
        const val TAG = "GitHubSyncController"
        const val RECENT_COMMITS_FETCH_LIMIT = 20
    }
}
