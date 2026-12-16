package io.github.pintofi.beanbook.app.github

import io.github.pintofi.beanbook.app.diagnostics.Diagnostics
import io.github.pintofi.beanbook.core.data.ProjectWorkspace
import io.github.pintofi.beanbook.core.data.github.GitHubApiClient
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
)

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
    private val engine = GitHubSyncEngine(GitHubApiClient(HttpsGitHubTransport()))

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<GitHubSyncUiState> = _state.asStateFlow()

    private val _syncedEvent = MutableStateFlow<Pair<String, Long>?>(null)
    val syncedEvent: StateFlow<Pair<String, Long>?> = _syncedEvent.asStateFlow()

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
            _state.value = _state.value.copy(
                config = settings.loadConfig(),
                error = null,
                notice = "Settings saved.",
            )
            true
        } catch (invalid: IllegalArgumentException) {
            _state.value = _state.value.copy(
                error = invalid.message ?: "Invalid GitHub sync settings.",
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
                _state.value = _state.value.copy(error = "Token cannot be empty.", notice = null)
                return
            }
            settings.storeToken(copy)
            _state.value = _state.value.copy(
                hasToken = true,
                error = null,
                notice = "Token saved in Android Keystore.",
            )
        } finally {
            copy.fill('\u0000')
        }
    }

    fun clearToken() {
        settings.clearToken()
        _state.value = _state.value.copy(
            hasToken = false,
            error = null,
            notice = "Token removed from this device.",
        )
    }

    fun syncNow(configOverride: GitHubSyncConfig? = null) {
        if (_state.value.running) return
        val targetConfig = configOverride ?: _state.value.config
        if (!saveConfig(targetConfig)) return

        _state.value = _state.value.copy(
            running = true,
            progressText = "Starting sync…",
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
                            "${progress.phase} (${progress.completed}/${progress.total})"
                        } else {
                            progress.phase
                        }
                        _state.value = _state.value.copy(progressText = msg)
                    },
                )
                if (result.usedRepoConfig) {
                    withContext(Dispatchers.IO) { settings.saveConfig(result.effectiveConfig) }
                }
                val suffix = if (result.usedRepoConfig) " (using .beanbook-sync.json)" else ""
                val summary = "Synced ${result.totalFiles} file(s): " +
                    "${result.downloadedCount} updated, ${result.skippedCount} unchanged, " +
                    "${result.deletedCount} removed.$suffix"
                Diagnostics.i(TAG, summary)
                _state.value = _state.value.copy(
                    config = if (result.usedRepoConfig) result.effectiveConfig else _state.value.config,
                    running = false,
                    progressText = null,
                    lastSyncedTree = result.treeSha,
                    lastSyncedAtMs = System.currentTimeMillis(),
                    lastResultSummary = summary,
                    error = null,
                    notice = summary,
                )
                onSynced(result.projectId)
                _syncedEvent.value = result.projectId to System.currentTimeMillis()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (io: IOException) {
                Diagnostics.w(TAG, "GitHub sync network/IO failure", io)
                _state.value = _state.value.copy(
                    running = false,
                    progressText = null,
                    error = io.message ?: "Network or storage error during sync.",
                )
            } catch (invalid: IllegalArgumentException) {
                Diagnostics.w(TAG, "GitHub sync validation failure", invalid)
                _state.value = _state.value.copy(
                    running = false,
                    progressText = null,
                    error = invalid.message ?: "Invalid repository configuration.",
                )
            } catch (state: IllegalStateException) {
                Diagnostics.w(TAG, "GitHub sync state failure", state)
                _state.value = _state.value.copy(
                    running = false,
                    progressText = null,
                    error = state.message ?: "Sync failed.",
                )
            } finally {
                token?.fill('\u0000')
            }
        }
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
    }
}
