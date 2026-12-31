package io.github.pintofi.beanbook.app.engine

import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import io.github.pintofi.beanbook.core.engine.EngineClient
import io.github.pintofi.beanbook.core.engine.EngineStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import io.github.pintofi.beanbook.app.diagnostics.Diagnostics
import kotlinx.coroutines.launch

/**
 * Owns the engine's lifetime.
 *
 * Two rules drive this class:
 *
 *  1. **The engine must be stoppable.** cheroot's worker threads are not daemon threads,
 *     so an engine that is never stopped keeps the process alive.
 *  2. **The engine must not run when the app is not in front of the user.** It serves a
 *     local HTTP port; leaving it listening in the background is both a battery cost and
 *     an unnecessary attack surface (docs/threat-model.md §3.3). Widgets never start it.
 *
 * A short grace period avoids restarting the engine across a rotation or a quick app
 * switch, which would otherwise cost a full re-parse.
 */
class EngineManager(
    private val engine: EngineClient,
    private val scope: CoroutineScope,
    private val gracePeriodMillis: Long = DEFAULT_GRACE_MILLIS,
    private val logInfo: (String, String) -> Unit = { tag, message -> Diagnostics.i(tag, message) },
    private val logWarn: (String, String) -> Unit = { tag, message -> Diagnostics.w(tag, message) },
) : DefaultLifecycleObserver {

    val status: StateFlow<EngineStatus> = engine.status

    private val stateLock = Any()
    private var shutdownJob: Job? = null
    private var currentProject: String? = null

    /**
     * Directories Fava should be able to import from while serving — the enabled plugins.
     *
     * Asked for at start time rather than captured once, for the same reason the parse path
     * asks: which plugins are enabled changes between loads.
     */
    var pluginDirectories: () -> List<String> = { emptyList() }

    /** Whether the app is on screen, so an engine that is lost can be brought back at once. */
    @Volatile
    private var inForeground = false

    /**
     * True from deciding to stop until [EngineClient.stop] has finished.
     *
     * A stop cannot be cancelled once it has begun: the port may already be closing, and
     * cancelling the caller before it publishes Stopped leaves the app pointing the Reports
     * WebView at a dead server while still believing it is Serving. Coming back during that
     * window waits for the stop to finish and then starts a fresh engine.
     */
    @Volatile
    private var stopping = false

    /**
     * Whether something needs Reports running while the app is out of sight: sharing
     * on Wi-Fi, which other devices are reading from. While it holds, leaving the app does
     * not stop the engine, and an engine Android ends is started again.
     */
    var heldInBackground: () -> Boolean = { false }

    init {
        // Android ends the engine process when it wants the memory, most often while the app is
        // in the background. Coming back used to find the Reports tab pointing at a port nobody
        // was listening on ("Web page not available ... ERR_CONNECTION_REFUSED"). In front of
        // the user, a lost engine is started again; behind them, onStart does it on return.
        (engine as? io.github.pintofi.beanbook.engine.local.LocalEngineClient)?.onProcessLost = {
            logWarn(TAG, "the engine process ended on its own")
            if (inForeground || heldInBackground()) currentProject?.let { start(it) }
        }
    }

    /** Starts the engine for [projectPath], or returns the running one. */
    fun start(projectPath: String) {
        shutdownJob?.cancel()
        shutdownJob = null
        currentProject = projectPath
        scope.launch {
            // Fava resolves an extension by module name when it loads the ledger, so this has
            // to be set before start rather than after.
            (engine as? io.github.pintofi.beanbook.engine.local.LocalEngineClient)?.pluginDirs =
                pluginDirectories()
            // Fava loads the ledger itself, so the documents folder has to be there before it
            // does, not only before the app's own read.
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                io.github.pintofi.beanbook.core.data.DocumentRoots.ensure(java.io.File(projectPath))
            }
            val result = engine.start(projectPath)
            if (result is EngineStatus.Failed) {
                logWarn(TAG, "engine failed to start: ${result.message}")
            } else {
                val startup = (result as? EngineStatus.Serving)?.startupMillis
                logInfo(TAG, "engine started" + (startup?.let { " startup_ms=$it" } ?: ""))
            }
        }
    }

    /**
     * Ends the engine process and starts it again on the same project.
     *
     * What a "restart" has to mean here: not a new Fava server in the same interpreter, but
     * a new interpreter. A package fetched or a plugin installed after Python started is
     * invisible to it, because the module cache has already answered the question.
     *
     * With [refreshCaches], the persisted Beancount load cache is deleted after the old
     * process has stopped and before the new one starts. A GitHub sync used to overlap
     * Fava's reload, and the mixed read could be cached under a hash of the final files;
     * clearing it once per synced change costs one full parse but guarantees the reload
     * describes the files that are actually on disk.
     */
    fun restart(refreshCaches: Boolean = false) {
        shutdownJob?.cancel()
        shutdownJob = null
        val project = currentProject ?: return
        scope.launch {
            val local = engine as? io.github.pintofi.beanbook.engine.local.LocalEngineClient
            local?.restartProcess() ?: engine.stop()
            if (refreshCaches && local != null) {
                local.discardLoaderCaches(project)
                    .onSuccess { logInfo(TAG, "loader cache cleared: $it") }
                    .onFailure { logWarn(TAG, "loader cache was not cleared: ${it.message}") }
            }
            local?.pluginDirs = pluginDirectories()
            val result = engine.start(project)
            if (result is EngineStatus.Failed) {
                logWarn(TAG, "engine failed to restart: ${result.message}")
            } else {
                logInfo(TAG, "engine restarted in a new process")
            }
        }
    }

    /** Starts the current project again, after a failure the user asked to retry. */
    fun retry() {
        currentProject?.let { start(it) }
    }

    fun stopNow() {
        shutdownJob?.cancel()
        shutdownJob = null
        scope.launch { engine.stop() }
    }

    override fun onStart(owner: LifecycleOwner) {
        val restart: Boolean
        synchronized(stateLock) {
            inForeground = true
            // Coming back to the foreground: cancel a pending shutdown, or restart if the
            // grace period already elapsed. A stop that has already begun is left alone;
            // its finally block starts a new engine after it finishes.
            val pending = shutdownJob
            shutdownJob = null
            pending?.cancel()
            // A failure is retried too: the engine may have failed only because it was being
            // reclaimed when it was asked for something.
            restart = !stopping && needsStart()
        }
        if (restart) currentProject?.let { start(it) }
    }

    override fun onStop(owner: LifecycleOwner) {
        val held = synchronized(stateLock) {
            inForeground = false
            shutdownJob?.cancel()
            shutdownJob = null
            heldInBackground()
        }
        if (held) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            delay(gracePeriodMillis)
            val shouldStop = synchronized(stateLock) {
                if (inForeground) {
                    false
                } else {
                    // From here on this is the engine's actual shutdown, not a deferral: do
                    // not let onStart cancel it and strand the engine between states.
                    shutdownJob = null
                    stopping = true
                    true
                }
            }
            if (!shouldStop) return@launch
            logInfo(TAG, "grace period elapsed in the background; stopping the engine")
            try {
                engine.stop()
            } finally {
                val restart = synchronized(stateLock) {
                    stopping = false
                    // onStart may have read Serving while this stop was closing the port.
                    // Now that Stopped is published, bring the engine back without waiting
                    // for the person to switch away and back again.
                    inForeground && needsStart()
                }
                if (restart) {
                    logInfo(TAG, "foreground returned while stopping the engine; starting it again")
                    currentProject?.let { start(it) }
                }
            }
        }
        synchronized(stateLock) { shutdownJob = job }
        job.start()
    }

    /** Stopped and Failed are the states a foreground app can start again from. */
    private fun needsStart(): Boolean =
        when (status.value) {
            is EngineStatus.Stopped, is EngineStatus.Failed -> true
            else -> false
        }

    companion object {
        private const val TAG = "EngineManager"

        /**
         * Five minutes: long enough to survive a rotation, app switch, or brief screen-off
         * without forcing a full re-parse of a large ledger on return.
         */
        const val DEFAULT_GRACE_MILLIS = 300_000L
    }
}
