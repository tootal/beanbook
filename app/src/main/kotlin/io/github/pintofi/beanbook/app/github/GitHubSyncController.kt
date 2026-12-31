package io.github.pintofi.beanbook.app.github

import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.Strings
import io.github.pintofi.beanbook.app.diagnostics.Diagnostics
import io.github.pintofi.beanbook.core.data.ProjectWorkspace
import io.github.pintofi.beanbook.core.data.github.DevicePollResult
import io.github.pintofi.beanbook.core.data.github.GitHubApiClient
import io.github.pintofi.beanbook.core.data.github.GitHubAuthClient
import io.github.pintofi.beanbook.core.data.github.GitHubCommitSummary
import io.github.pintofi.beanbook.core.data.github.GitHubRepoSummary
import io.github.pintofi.beanbook.core.data.github.GitHubSyncConfig
import io.github.pintofi.beanbook.core.data.github.GitHubSyncEngine
import io.github.pintofi.beanbook.core.data.github.GitHubSyncManifest
import io.github.pintofi.beanbook.core.data.github.GitHubSyncResult
import io.github.pintofi.beanbook.core.data.github.GitHubUnauthorizedException
import io.github.pintofi.beanbook.core.data.github.HttpsGitHubAuthTransport
import io.github.pintofi.beanbook.core.data.github.HttpsGitHubTransport
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Snapshot of an in-progress GitHub Device Flow authorization. */
data class GitHubDeviceFlowUiState(
    val requesting: Boolean = false,
    val userCode: String? = null,
    val verificationUri: String = "https://github.com/login/device",
    val expiresAtMs: Long? = null,
    val polling: Boolean = false,
)

/** Snapshot of GitHub sync settings and active operation state for the UI. */
data class GitHubSyncUiState(
    val config: GitHubSyncConfig = GitHubSyncConfig(repo = ""),
    val hasToken: Boolean = false,
    val authMode: GitHubAuthMode = GitHubAuthMode.NONE,
    val hasPatToken: Boolean = false,
    val hasOAuthToken: Boolean = false,
    val oauthLogin: String? = null,
    val deviceFlow: GitHubDeviceFlowUiState? = null,
    val authorizedRepos: List<GitHubRepoSummary> = emptyList(),
    val reposLoading: Boolean = false,
    val reposError: String? = null,
    val installAppUrl: String = GitHubAuthClient.installAppUrl(),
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
    /** Both a repository and a credential (OAuth or PAT) are stored, so the status card and top sync button apply. */
    val isConfigured: Boolean
        get() = hasToken && config.repo.isNotBlank() &&
            runCatching { config.validatedOwnerAndRepo() }.isSuccess
}

/** Emitted after a sync run; [filesChanged] is false when every project file was already current. */
data class GitHubSyncedEvent(
    val projectId: String,
    val atMillis: Long,
    val filesChanged: Boolean,
)

/**
 * Coordinates configuration persistence, Keystore OAuth/PAT management, automatic Device Flow
 * token refresh, and incremental sync into [ProjectWorkspace] app-private storage.
 */
class GitHubSyncController(
    private val workspace: ProjectWorkspace,
    private val stateDir: File,
    private val scope: CoroutineScope,
    private val onSynced: (projectId: String) -> Unit,
) {
    private val settings = GitHubSyncSettings(stateDir)
    private val client = GitHubApiClient(HttpsGitHubTransport())
    private val authClient = GitHubAuthClient(HttpsGitHubAuthTransport())
    private val engine = GitHubSyncEngine(client)
    private val refreshMutex = Mutex()

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<GitHubSyncUiState> = _state.asStateFlow()

    private val _syncedEvent = MutableStateFlow<GitHubSyncedEvent?>(null)
    val syncedEvent: StateFlow<GitHubSyncedEvent?> = _syncedEvent.asStateFlow()

    private var statusRequestSeq = 0
    private var deviceFlowJob: Job? = null

    private fun initialState(): GitHubSyncUiState {
        val config = settings.loadConfig()
        val manifest = config.projectId.takeIf { it.isNotBlank() }?.let { id ->
            GitHubSyncManifest.read(GitHubSyncManifest.fileFor(stateDir, id))
        }
        val authMode = settings.loadAuthMode()
        val oauthMeta = settings.loadOAuthMetadata()
        return GitHubSyncUiState(
            config = config,
            hasToken = settings.hasActiveCredential(),
            authMode = authMode,
            hasPatToken = settings.hasPatToken(),
            hasOAuthToken = settings.hasOAuthToken(),
            oauthLogin = oauthMeta?.login,
            lastSyncedTree = manifest?.treeSha,
            lastSyncedAtMs = manifest?.syncedAtEpochMs,
        )
    }

    private fun syncAuthFields(state: GitHubSyncUiState): GitHubSyncUiState {
        val mode = settings.loadAuthMode()
        val hasOAuth = settings.hasOAuthToken()
        val hasPat = settings.hasPatToken()
        return state.copy(
            authMode = mode,
            hasOAuthToken = hasOAuth,
            hasPatToken = hasPat,
            hasToken = hasOAuth || hasPat,
            oauthLogin = if (hasOAuth) settings.loadOAuthMetadata()?.login else null,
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
            statusRequestSeq++
            _state.value = syncAuthFields(_state.value).copy(
                error = null,
                notice = Strings.get(R.string.github_token_saved),
                statusLoading = false,
                statusError = null,
            )
        } finally {
            copy.fill('\u0000')
        }
    }

    fun clearToken() {
        statusRequestSeq++
        settings.clearToken()
        val next = syncAuthFields(_state.value)
        _state.value = next.copy(
            error = null,
            notice = Strings.get(R.string.github_token_removed),
            recentCommits = if (next.hasToken) next.recentCommits else emptyList(),
            cloudHeadTreeSha = if (next.hasToken) next.cloudHeadTreeSha else null,
            statusLoading = false,
            statusError = null,
        )
    }

    fun startGitHubSignIn(customClientId: String = _state.value.config.customClientId) {
        if (deviceFlowJob?.isActive == true) return
        val effectiveClientId = GitHubAuthClient.effectiveClientId(customClientId)
        val trimmedCustom = customClientId.trim()
        if (trimmedCustom != _state.value.config.customClientId.trim()) {
            val updated = _state.value.config.copy(customClientId = trimmedCustom)
            settings.saveConfig(updated)
            _state.value = _state.value.copy(config = updated)
        }
        _state.value = _state.value.copy(
            deviceFlow = GitHubDeviceFlowUiState(requesting = true),
            error = null,
            notice = null,
        )
        deviceFlowJob = scope.launch {
            try {
                val device = withContext(Dispatchers.IO) {
                    authClient.requestDeviceCode(effectiveClientId)
                }
                val expiresAtMs = System.currentTimeMillis() + device.expiresInSeconds * 1_000L
                _state.value = _state.value.copy(
                    deviceFlow = GitHubDeviceFlowUiState(
                        requesting = false,
                        userCode = device.userCode,
                        verificationUri = device.verificationUri,
                        expiresAtMs = expiresAtMs,
                        polling = true,
                    ),
                )
                var intervalMs = device.intervalSeconds.coerceAtLeast(1) * 1_000L
                while (System.currentTimeMillis() < expiresAtMs) {
                    delay(intervalMs)
                    val poll = withContext(Dispatchers.IO) {
                        authClient.pollDeviceToken(device.deviceCode, effectiveClientId)
                    }
                    when (poll) {
                        DevicePollResult.Pending -> continue
                        is DevicePollResult.SlowDown -> {
                            intervalMs = (poll.intervalSeconds?.times(1_000L))
                                ?: (intervalMs + SLOW_DOWN_INCREMENT_MS)
                        }
                        is DevicePollResult.Authorized -> {
                            val token = poll.token
                            try {
                                val now = System.currentTimeMillis()
                                val meta = GitHubOAuthMetadata(
                                    login = null,
                                    clientId = effectiveClientId,
                                    accessTokenExpiresAtMs = token.expiresInSeconds?.let { now + it * 1_000L },
                                    refreshTokenExpiresAtMs = token.refreshTokenExpiresInSeconds?.let { now + it * 1_000L },
                                )
                                withContext(Dispatchers.IO) {
                                    settings.saveOAuthSession(
                                        accessToken = token.accessToken,
                                        refreshToken = token.refreshToken,
                                        metadata = meta,
                                        setAsActiveMode = true,
                                    )
                                }
                            } finally {
                                token.wipe()
                            }
                            statusRequestSeq++
                            _state.value = syncAuthFields(_state.value).copy(
                                deviceFlow = null,
                                error = null,
                                notice = Strings.get(R.string.github_oauth_signed_in),
                                statusLoading = false,
                                statusError = null,
                            )
                            fetchProfileAndReposAfterSignIn()
                            return@launch
                        }
                        DevicePollResult.Expired -> {
                            _state.value = _state.value.copy(
                                deviceFlow = null,
                                error = Strings.get(R.string.github_oauth_expired),
                            )
                            return@launch
                        }
                        DevicePollResult.Denied -> {
                            _state.value = _state.value.copy(
                                deviceFlow = null,
                                error = Strings.get(R.string.github_oauth_denied),
                            )
                            return@launch
                        }
                        is DevicePollResult.Error -> {
                            _state.value = _state.value.copy(
                                deviceFlow = null,
                                error = poll.message,
                            )
                            return@launch
                        }
                    }
                }
                _state.value = _state.value.copy(
                    deviceFlow = null,
                    error = Strings.get(R.string.github_oauth_expired),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Diagnostics.w(TAG, "GitHub Device Flow failed", failure)
                _state.value = _state.value.copy(
                    deviceFlow = null,
                    error = failure.message ?: Strings.get(R.string.github_oauth_failed),
                )
            }
        }
    }

    fun cancelGitHubSignIn() {
        deviceFlowJob?.cancel()
        deviceFlowJob = null
        _state.value = _state.value.copy(deviceFlow = null)
    }

    fun signOutGitHub() {
        cancelGitHubSignIn()
        statusRequestSeq++
        settings.clearOAuthSession()
        val next = syncAuthFields(_state.value)
        _state.value = next.copy(
            oauthLogin = null,
            authorizedRepos = emptyList(),
            reposLoading = false,
            reposError = null,
            recentCommits = if (next.hasToken) next.recentCommits else emptyList(),
            cloudHeadTreeSha = if (next.hasToken) next.cloudHeadTreeSha else null,
            statusLoading = false,
            statusError = null,
            error = null,
            notice = Strings.get(R.string.github_oauth_signed_out),
        )
    }

    fun refreshAuthorizedRepos() {
        if (!settings.hasOAuthToken() || _state.value.reposLoading) return
        _state.value = _state.value.copy(reposLoading = true, reposError = null)
        scope.launch {
            try {
                val (login, repos) = withOAuthToken { token ->
                    val userLogin = runCatching { authClient.fetchAuthenticatedUser(token).login }.getOrNull()
                    val list = authClient.fetchAuthorizedRepositories(token)
                    userLogin to list
                }
                if (!login.isNullOrBlank()) {
                    withContext(Dispatchers.IO) { settings.updateOAuthLogin(login) }
                }
                _state.value = _state.value.copy(
                    oauthLogin = login ?: _state.value.oauthLogin,
                    authorizedRepos = repos,
                    reposLoading = false,
                    reposError = null,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Diagnostics.w(TAG, "Failed to load authorized GitHub repositories", failure)
                _state.value = _state.value.copy(
                    reposLoading = false,
                    reposError = failure.message ?: Strings.get(R.string.github_oauth_repos_failed),
                )
            }
        }
    }

    private fun fetchProfileAndReposAfterSignIn() {
        refreshAuthorizedRepos()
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
            try {
                val result: GitHubSyncResult = withValidToken { token ->
                    engine.sync(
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
                }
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
                _syncedEvent.value = GitHubSyncedEvent(
                    projectId = result.projectId,
                    atMillis = System.currentTimeMillis(),
                    filesChanged = result.downloadedCount > 0 || result.deletedCount > 0,
                )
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
            }
        }
    }

    /**
     * Fetches the branch's latest commits and head tree so the status card can say whether this
     * device is current. Only runs once a repository and credential are configured.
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
            try {
                val (commits, cloudTreeSha) = withValidToken { token ->
                    withContext(Dispatchers.IO) {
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
            }
        }
    }

    /**
     * Executes [block] with the active credential. In PAT mode, reads the legacy Keystore token
     * directly. In OAuth mode, refreshes proactively when expiring soon and retries once on 401.
     */
    private suspend fun <T> withValidToken(block: suspend (CharArray?) -> T): T {
        val mode = withContext(Dispatchers.IO) { settings.loadAuthMode() }
        return when (mode) {
            GitHubAuthMode.PAT -> {
                val token = withContext(Dispatchers.IO) { settings.readToken() }
                try {
                    block(token)
                } finally {
                    token?.fill('\u0000')
                }
            }
            GitHubAuthMode.OAUTH -> withOAuthToken { oauthToken -> block(oauthToken) }
            GitHubAuthMode.NONE -> block(null)
        }
    }

    private suspend fun <T> withOAuthToken(block: suspend (CharArray) -> T): T {
        val initial = obtainOAuthAccessToken(forceRefresh = false)
        return try {
            block(initial)
        } catch (unauthorized: GitHubUnauthorizedException) {
            initial.fill('\u0000')
            val refreshed = obtainOAuthAccessToken(forceRefresh = true)
            try {
                block(refreshed)
            } finally {
                refreshed.fill('\u0000')
            }
        } finally {
            initial.fill('\u0000')
        }
    }

    private suspend fun obtainOAuthAccessToken(forceRefresh: Boolean): CharArray {
        return refreshMutex.withLock {
            val meta = withContext(Dispatchers.IO) { settings.loadOAuthMetadata() }
            val expiresAtMs = meta?.accessTokenExpiresAtMs
            val now = System.currentTimeMillis()
            val expiringSoon = expiresAtMs != null && expiresAtMs - now <= REFRESH_LEAD_TIME_MS
            if (!forceRefresh && !expiringSoon) {
                val current = withContext(Dispatchers.IO) { settings.readOAuthAccessToken() }
                if (current != null && current.isNotEmpty()) {
                    return@withLock current
                }
            }
            val refreshToken = withContext(Dispatchers.IO) { settings.readOAuthRefreshToken() }
                ?: if (!forceRefresh) {
                    return@withLock withContext(Dispatchers.IO) { settings.readOAuthAccessToken() }
                        ?: throw GitHubUnauthorizedException(Strings.get(R.string.github_oauth_expired))
                } else {
                    throw GitHubUnauthorizedException(Strings.get(R.string.github_oauth_expired))
                }
            val clientId = GitHubAuthClient.effectiveClientId(
                meta?.clientId?.takeIf { it.isNotBlank() } ?: _state.value.config.customClientId,
            )
            try {
                val refreshed = withContext(Dispatchers.IO) {
                    authClient.refreshAccessToken(refreshToken, clientId)
                }
                val newNow = System.currentTimeMillis()
                val nextMeta = GitHubOAuthMetadata(
                    login = meta?.login,
                    clientId = clientId,
                    accessTokenExpiresAtMs = refreshed.expiresInSeconds?.let { newNow + it * 1_000L },
                    refreshTokenExpiresAtMs = refreshed.refreshTokenExpiresInSeconds?.let { newNow + it * 1_000L }
                        ?: meta?.refreshTokenExpiresAtMs,
                )
                val accessCopy = refreshed.accessToken.copyOf()
                try {
                    withContext(Dispatchers.IO) {
                        settings.saveOAuthSession(
                            accessToken = refreshed.accessToken,
                            refreshToken = refreshed.refreshToken ?: refreshToken,
                            metadata = nextMeta,
                            setAsActiveMode = settings.loadAuthMode() == GitHubAuthMode.OAUTH,
                        )
                    }
                    Diagnostics.i(TAG, "GitHub OAuth token refreshed")
                    accessCopy
                } finally {
                    refreshed.wipe()
                }
            } finally {
                refreshToken.fill('\u0000')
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
        const val REFRESH_LEAD_TIME_MS = 5 * 60 * 1_000L
        const val SLOW_DOWN_INCREMENT_MS = 5_000L
    }
}
