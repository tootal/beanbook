package io.github.pintofi.beanbook.app.plugins

import io.github.pintofi.beanbook.app.plainReason
import android.content.Context
import io.github.pintofi.beanbook.app.diagnostics.Diagnostics
import io.github.pintofi.beanbook.app.packages.ArchiveFetcher
import io.github.pintofi.beanbook.app.packages.FetchResult
import io.github.pintofi.beanbook.app.packages.Resolution
import io.github.pintofi.beanbook.app.packages.UpdateChecker
import io.github.pintofi.beanbook.app.packages.WheelFetcher
import io.github.pintofi.beanbook.core.data.CatalogueInstaller
import io.github.pintofi.beanbook.core.engine.EngineStatus
import io.github.pintofi.beanbook.core.data.PluginCatalogue
import io.github.pintofi.beanbook.core.data.UpstreamRelease
import io.github.pintofi.beanbook.core.data.UpstreamReleases
import io.github.pintofi.beanbook.engine.local.PluginLoader
import io.github.pintofi.beanbook.core.domain.PluginPolicy
import java.io.File
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.Strings

/**
 * The curated plugin catalogue on the Plugins screen: install one, remove one.
 *
 * Each plugin is installed with the Python packages it needs into a folder of its own
 * ([CatalogueInstaller]), so installing or removing one never touches another. [request]
 * installs at once and reports each stage on [status] until the engine has picked it up.
 *
 * The Play edition lists the catalogue and installs nothing from it: its [ArchiveFetcher] and
 * `WheelFetcher` both refuse, and the screen says to add a plugin from a file instead.
 */
class CatalogueState(
    private val context: Context,
    private val policy: PluginPolicy,
    private val scope: CoroutineScope,
    val root: File = rootOf(context),
    private val onEngineStale: () -> Unit = {},
    /**
     * The engine's status and whether the ledger is being read, so an install can say when the
     * restart and re-read it set off have finished. Null in tests: the install then ends as soon
     * as its files are in place.
     */
    private val engineStatus: StateFlow<EngineStatus>? = null,
    private val ledgerLoading: StateFlow<Boolean>? = null,
) {
    private val installer = CatalogueInstaller(root)
    private val overlay = CatalogueOverlay(context.assets)

    /** The catalogue shipped in the APK, less what cannot work on a phone; empty if the asset cannot be read. */
    val catalogue: PluginCatalogue by lazy {
        runCatching {
            context.assets.open("catalog/plugins.json").bufferedReader()
                .use { PluginCatalogue.parse(it.readText()).offered() }
        }.onFailure { Diagnostics.w(TAG, "the plugin catalogue could not be read", it) }
            .getOrDefault(PluginCatalogue(emptyList()))
    }

    /** Whether this edition can install from the catalogue at all. */
    val canInstall: Boolean get() = ArchiveFetcher.AVAILABLE && policy.allowsPackageDownload

    private val _installed = MutableStateFlow(installer.installed())
    val installed: StateFlow<Map<String, String>> = _installed.asStateFlow()

    /** For each installed plugin whose last update left an earlier version to go back to, that version. */
    private val _previous = MutableStateFlow(previousVersions())
    val previous: StateFlow<Map<String, String>> = _previous.asStateFlow()

    private fun previousVersions(): Map<String, String> =
        installer.installed().keys.mapNotNull { id -> installer.previousVersion(id)?.let { id to it } }.toMap()

    private val checker = UpdateChecker()
    private val loader by lazy { PluginLoader(context) }

    /** Newer versions found upstream by the last check, by plugin id. Empty until the person checks. */
    private val _updates = MutableStateFlow<Map<String, UpstreamRelease>>(emptyMap())
    val updates: StateFlow<Map<String, UpstreamRelease>> = _updates.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    private val lastCheckedFile = File(root, ".last-checked")
    private val _lastChecked = MutableStateFlow(
        lastCheckedFile.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull(),
    )

    /** When the person last checked and got an answer, in epoch milliseconds. */
    val lastChecked: StateFlow<Long?> = _lastChecked.asStateFlow()

    private val _status = MutableStateFlow<CatalogueStatus>(CatalogueStatus.Idle)
    val status: StateFlow<CatalogueStatus> = _status.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    init {
        reapplyOverlays()
    }

    /**
     * Applies the shipped overlays to plugins installed before they existed.
     *
     * An overlay was only applied at install time, so `fava-portfolio-returns` installed
     * earlier kept the SciPy import SciPy-free code now replaces, and kept failing with "No
     * module named 'scipy'" until it was removed and installed again. Applying is a copy of
     * files the APK carries, version-matched, and idempotent: running it for an install that
     * already has them changes nothing.
     */
    private fun reapplyOverlays() {
        runCatching {
            installer.installed().forEach { (id, version) ->
                val entry = catalogue.entries.firstOrNull { it.id == id } ?: return@forEach
                if (entry.install?.version != version && version.isNotEmpty()) return@forEach
                val replaced = overlay.apply(entry, installer.siteFor(id))
                if (replaced.isNotEmpty()) {
                    Diagnostics.i(TAG, "overlay re-applied to $id")
                    // The ledger snapshot carries which extensions import, and it is cached
                    // against the ledger's files, not the plugin's: a repaired plugin kept
                    // showing the failure it had been repaired for.
                    File(context.cacheDir, "ledger-snapshots").deleteRecursively()
                }
            }
        }.onFailure { Diagnostics.w(TAG, "overlays could not be re-applied", it) }
    }

    /** The folders to put on `sys.path`: one per installed plugin. */
    fun directories(): List<String> =
        installer.installed().keys.map { installer.siteFor(it).absolutePath }

    private fun fetcher(id: String) = WheelFetcher(
        installer.siteFor(id),
        allowed = policy.allowsPackageDownload,
        allowNative = policy.allowsNativeCode,
        assets = context.assets,
    )

    /**
     * Replaces the installed [id] with the newer version the last check found upstream, or else with
     * the version this app carries, keeping the installed one to go back to.
     */
    fun update(id: String) = request(id, upgrade = true)

    /**
     * Asks each installed plugin's source whether a newer version exists. Only when the person taps:
     * nothing checks in the background, and a plugin whose source the app does not know is left out
     * and said so. The answer is kept until the next check; an update uses the version it found.
     */
    fun checkForUpdates() {
        if (!canInstall || !UpdateChecker.AVAILABLE) return
        if (_checking.value || _status.value is CatalogueStatus.Installing) return
        _message.value = null
        scope.launch { checkNow(background = false) }
    }

    /**
     * The check itself, for a tap and for the scheduled run. Returns what is newer as `id@version` keys, or a
     * failure when nothing could be asked at all. A scheduled run [background] says nothing on screen: the
     * answer is the notice, and the list on the Plugins screen.
     */
    suspend fun checkNow(background: Boolean): Result<Set<String>> {
        if (!canInstall || !UpdateChecker.AVAILABLE) return Result.success(emptySet())
        if (!_checking.compareAndSet(expect = false, update = true)) return Result.success(emptySet())
        try {
            val answer = withContext(Dispatchers.IO) { runChecks() }
            _updates.value = answer.found
            if (answer.asked > 0) {
                val now = System.currentTimeMillis()
                runCatching { lastCheckedFile.writeText(now.toString()) }
                _lastChecked.value = now
            }
            if (!background) _message.value = answer.summary()
            Diagnostics.i(TAG, "update check: ${answer.found.size} newer, ${answer.failed.size} failed")
            return if (answer.asked == 0 && answer.failed.isNotEmpty()) {
                Result.failure(IllegalStateException(answer.failed.first()))
            } else {
                Result.success(answer.found.map { (id, release) -> "$id@${release.version}" }.toSet())
            }
        } finally {
            _checking.value = false
        }
    }

    private class CheckAnswer(
        val found: Map<String, UpstreamRelease>,
        val names: Map<String, String>,
        val failed: List<String>,
        val unchecked: Int,
        val asked: Int,
    ) {
        fun summary(): String {
            val parts = mutableListOf<String>()
            if (found.isNotEmpty()) {
                parts += Strings.get(R.string.catalogue_updates_available, found.keys.joinToString { names[it] ?: it })
            } else if (failed.isEmpty()) {
                parts += Strings.get(R.string.catalogue_all_up_to_date)
            }
            if (failed.isNotEmpty()) parts += Strings.get(R.string.catalogue_could_not_check, failed.joinToString())
            if (unchecked > 0) {
                parts += if (unchecked == 1) Strings.get(R.string.catalogue_unchecked_one)
                else Strings.get(R.string.catalogue_unchecked_many, unchecked)
            }
            return parts.joinToString(" ")
        }
    }

    private fun runChecks(): CheckAnswer {
        val found = LinkedHashMap<String, UpstreamRelease>()
        val names = HashMap<String, String>()
        val failed = mutableListOf<String>()
        var unchecked = 0
        var asked = 0
        installer.installed().forEach { (id, version) ->
            val entry = catalogue.entries.firstOrNull { it.id == id }
            val record = installer.record(id, entry)
            if (entry == null || record?.upstream == null) {
                unchecked++
                return@forEach
            }
            names[id] = entry.name
            checker.check(record, version)
                .onSuccess { release -> asked++; release?.let { found[id] = it } }
                .onFailure { failed += Strings.get(R.string.catalogue_check_failed_entry, entry.name, it.message ?: Strings.get(R.string.no_answer)) }
        }
        return CheckAnswer(found, names, failed, unchecked, asked)
    }

    /** Works out what installing [id] needs, and shows it. Downloads no plugin code. */
    fun request(id: String) = request(id, upgrade = false)

    /** Installs [ids] one after another, leaving out any that are installed already, and says which did not install. */
    fun requestAll(ids: List<String>) {
        scope.launch {
            val notInstalled = mutableListOf<String>()
            for (id in ids) {
                if (id in installer.installed()) continue
                // An install started from the Plugins screen may be running: wait for it, then start this one.
                status.first { it !is CatalogueStatus.Installing }
                if (catalogue.entries.none { it.id == id }) {
                    notInstalled += id
                    continue
                }
                request(id)
                // request() marks the install as running before it returns, or does not start one at all.
                if (_status.value is CatalogueStatus.Installing) {
                    status.first { it !is CatalogueStatus.Installing }
                }
                if (id !in installer.installed()) notInstalled += id
            }
            if (notInstalled.isNotEmpty() && _message.value == null) {
                _message.value = Strings.get(R.string.catalogue_install_failed, notInstalled.joinToString(", "))
            }
        }
    }

    private fun request(id: String, upgrade: Boolean) {
        val entry = catalogue.entries.firstOrNull { it.id == id } ?: return
        if (!canInstall) {
            _message.value = Strings.get(R.string.catalogue_no_download, entry.name)
            return
        }
        if (entry.install == null) {
            _message.value = Strings.get(R.string.catalogue_no_source, entry.name)
            return
        }
        // Straight to installing: a confirmation listing download sources and package
        // names asked people to judge detail they had no way to judge. What they see is the
        // progress and, if it fails, why.
        // One install at a time: a second tap while the first runs would race it in the same
        // folder, and the failure path of either one removes the plugin.
        if (_status.value is CatalogueStatus.Installing) return
        if (upgrade && id !in installer.installed()) return
        if (!CodeChanges.tryStart()) {
            _message.value = CodeChanges.BUSY
            return
        }
        _status.value = CatalogueStatus.Installing(id, CatalogueInstallProgress(InstallStage.PREPARING))
        _message.value = null
        scope.launch {
            try {
                // Resolving and installing both use the network and take a while; both are held
                // until they end, even if the user leaves the app or the screen goes off.
                io.github.pintofi.beanbook.app.work.KeepWorking.around(
                    context,
                    if (upgrade) Strings.get(R.string.catalogue_updating, entry.name) else Strings.get(R.string.catalogue_installing, entry.name),
                    page = io.github.pintofi.beanbook.app.OpenPage.PLUGINS,
                    onUnprotected = {
                        _message.value = io.github.pintofi.beanbook.app.work.KeepWorking.KEEP_OPEN
                    },
                ) {
                    val release = if (upgrade) _updates.value[id] else null
                    if (release == null) {
                        val resolution = withContext(Dispatchers.IO) { resolve(entry) }
                        install(entry, resolution, upgrade)
                    } else {
                        updateFromUpstream(entry, release)
                    }
                }
            } finally {
                // However it ended, even by cancellation, the screen must not stay on "Installing".
                _status.value = CatalogueStatus.Idle
                CodeChanges.finish()
            }
        }
    }

    /**
     * Each requirement resolved on its own, so one with no Android build is recorded as
     * unavailable rather than failing the others -- the same partial answer the packages
     * section gives (docs/on-demand-packages.md).
     */
    private fun resolve(entry: PluginCatalogue.Entry): Resolution {
        val wheels = LinkedHashMap<String, io.github.pintofi.beanbook.app.packages.Wheel>()
        val unavailable = mutableListOf<String>()
        // What the overlay has already removed from the code is not fetched and not reported
        // as missing: the file that imported it is replaced during this same install.
        val removed = overlay.removes(entry)
        val requirements = entry.install?.requires.orEmpty()
            .filterNot { it.lowercase().replace('_', '-') in removed }
        val started = android.os.SystemClock.elapsedRealtime()
        requirements.forEachIndexed { position, requirement ->
            report(CatalogueInstallProgress(InstallStage.RESOLVING, requirement, position + 1, requirements.size))
            fetcher(entry.id).resolve(listOf(requirement)) { name, done, total ->
                // The Chaquopy index serves a wheel to read its metadata: the wait is a download.
                report(
                    CatalogueInstallProgress(
                        InstallStage.INSTALLING_PACKAGES, name, position + 1, requirements.size, done, total,
                    ),
                )
            }
                .onSuccess { result ->
                    result.wheels.forEach { wheels.putIfAbsent(it.name, it) }
                    unavailable += result.unavailable
                }
                .onFailure { unavailable += requirement }
        }
        Diagnostics.i(
            TAG,
            "resolved ${entry.id}: ${wheels.size} package(s) in ${android.os.SystemClock.elapsedRealtime() - started} ms",
        )
        return Resolution(wheels.values.toList(), unavailable.distinct().sorted())
    }

    /**
     * Fetches what upstream published for [entry], checks it is the file the source named, and
     * installs it as an update that is only kept if it loads.
     */
    private suspend fun updateFromUpstream(entry: PluginCatalogue.Entry, release: UpstreamRelease) {
        val prepared = withContext(Dispatchers.IO) {
            runCatching {
                report(CatalogueInstallProgress(InstallStage.DOWNLOADING_PLUGIN, entry.name, 1, 1))
                val bytes = ArchiveFetcher().fetch(release.archive) { done, total ->
                    report(CatalogueInstallProgress(InstallStage.DOWNLOADING_PLUGIN, entry.name, 1, 1, done, total))
                }.getOrThrow()
                UpstreamReleases.entryFor(entry, release, bytes) to bytes
            }
        }
        prepared
            .onSuccess { (updated, bytes) ->
                val resolution = withContext(Dispatchers.IO) { resolve(updated) }
                install(updated, resolution, upgrade = true, prefetched = bytes, trial = true)
            }
            .onFailure {
                _message.value = Strings.get(R.string.catalogue_update_failed, entry.name, it.message ?: Strings.get(R.string.download_failed))
            }
    }

    /** The update did not load, so it is not kept. */
    private class TrialFailed(val reason: String) : IllegalStateException(reason)

    /**
     * Imports the updated plugin's modules as a fresh copy in the engine. An update that does not
     * import is not kept: the version it replaced goes back, and the person is told why.
     */
    private suspend fun proveItLoads(entry: PluginCatalogue.Entry) {
        val modules = entry.install?.modules.orEmpty()
        if (modules.isEmpty()) return
        val answer = loader.probe(
            installer.siteFor(entry.id).absolutePath, modules.joinToString(","), policy.allowsAndroidBridge,
        ).getOrNull()
        probeFailure(answer)?.let { throw TrialFailed(it) }
    }

    /** Downloads, verifies and installs [entry] and what it needs. */
    private suspend fun install(
        entry: PluginCatalogue.Entry,
        resolution: Resolution,
        upgrade: Boolean,
        prefetched: ByteArray? = null,
        trial: Boolean = false,
    ) {
        val was = installer.installed()[entry.id].orEmpty()
        // The installed version is only touched once the new one has passed its checks, and only then is
        // there anything to go back to: a failure before that must leave the installed plugin alone.
        var swapped = false
        val started = android.os.SystemClock.elapsedRealtime()
        val outcome = withContext(Dispatchers.IO) {
            runCatching {
                val install = checkNotNull(entry.install)
                if (prefetched == null) report(CatalogueInstallProgress(InstallStage.DOWNLOADING_PLUGIN, entry.name, 1, 1))
                val archive = prefetched ?: ArchiveFetcher().fetch(install.archive) { done, total ->
                    report(CatalogueInstallProgress(InstallStage.DOWNLOADING_PLUGIN, entry.name, 1, 1, done, total))
                }.getOrThrow()
                val site = if (upgrade) {
                    installer.upgradeCode(entry, archive).getOrThrow().also { swapped = true }
                } else {
                    installer.installCode(entry, archive).getOrThrow()
                }
                overlay.apply(entry, site)
                if (resolution.wheels.isNotEmpty()) {
                    val count = resolution.wheels.size
                    report(CatalogueInstallProgress(InstallStage.INSTALLING_PACKAGES, resolution.wheels.first().name, 1, count))
                    when (
                        val result = fetcher(entry.id).install(resolution.wheels) { index, total, name, done, bytes ->
                            report(
                                CatalogueInstallProgress(
                                    InstallStage.INSTALLING_PACKAGES, name, index, total, done, bytes,
                                ),
                            )
                        }
                    ) {
                        is FetchResult.Installed -> Unit
                        is FetchResult.Refused -> error(result.reason)
                        is FetchResult.Failed -> error(result.reason)
                    }
                }
                installer.markInstalled(entry)
                if (trial) proveItLoads(entry)
                if (upgrade) installer.proven(entry.id)
            }.onFailure {
                when {
                    !upgrade -> installer.remove(entry.id)
                    swapped -> installer.rollback(entry.id)
                }
            }
        }
        Diagnostics.i(
            TAG,
            "catalogue install ${entry.id} -> ${outcome.isSuccess} in ${android.os.SystemClock.elapsedRealtime() - started} ms",
        )
        outcome
            .onSuccess {
                _installed.value = installer.installed()
                _previous.value = previousVersions()
                _updates.value = _updates.value - entry.id
                val done = if (upgrade) Strings.get(R.string.catalogue_updated) else Strings.get(R.string.catalogue_installed)
                _message.value = if (resolution.unavailable.isEmpty()) {
                    Strings.get(R.string.catalogue_done_name, done, entry.name)
                } else {
                    Strings.get(R.string.catalogue_parts_unavailable, done, entry.name, resolution.unavailable.joinToString())
                }
                // Held open while the engine restarts and the ledger is read again, so the screen
                // that was waiting for the plugin keeps saying so instead of showing the old notice.
                awaitActivation(entry)
            }
            .onFailure { failure ->
                if (failure is TrialFailed) {
                    _message.value = Strings.get(
                        R.string.catalogue_did_not_load,
                        entry.name,
                        entry.install?.version.orEmpty(),
                        failure.reason,
                        was.ifEmpty { Strings.get(R.string.catalogue_earlier_version) },
                    )
                    return@onFailure
                }
                val what = if (upgrade) Strings.get(R.string.catalogue_what_update) else Strings.get(R.string.catalogue_what_install)
                _message.value = Strings.get(
                    R.string.catalogue_could_not_what,
                    what,
                    entry.name,
                    failure.message ?: Strings.get(R.string.download_failed),
                    if (upgrade) Strings.get(R.string.catalogue_as_it_was_check) else Strings.get(R.string.catalogue_check_connection),
                )
            }
        _installed.value = installer.installed()
        _previous.value = previousVersions()
    }

    /** Points the running install at [progress]; ignored once nothing is installing. */
    private fun report(progress: CatalogueInstallProgress) {
        val running = _status.value as? CatalogueStatus.Installing ?: return
        _status.value = running.copy(progress = progress)
    }

    /**
     * Marks the engine stale and, when one is serving, holds the status on [InstallStage.ACTIVATING]
     * until it serves again and the ledger has been read again. Without that wait the screen shows
     * "installed but not loaded" between the install finishing and the reload landing, and a second
     * tap looks possible. Returns at once when no engine is serving (nothing to reload) or when no
     * restart begins: the Activity that reacts to [onEngineStale] is not there to do it.
     */
    private suspend fun awaitActivation(entry: PluginCatalogue.Entry) {
        val status = engineStatus
        val loading = ledgerLoading
        if (status == null || loading == null || status.value !is EngineStatus.Serving) {
            onEngineStale()
            return
        }
        report(CatalogueInstallProgress(InstallStage.ACTIVATING, entry.name, 1, 1))
        onEngineStale()
        val began = android.os.SystemClock.elapsedRealtime()
        val left = withTimeoutOrNull(ACTIVATION_START_TIMEOUT_MILLIS) {
            status.first { it !is EngineStatus.Serving }
        }
        if (left == null) {
            Diagnostics.w(TAG, "catalogue install ${entry.id}: no engine restart began within $ACTIVATION_START_TIMEOUT_MILLIS ms")
            return
        }
        val finished = withTimeoutOrNull(ACTIVATION_TIMEOUT_MILLIS) {
            val back = status.first { it is EngineStatus.Serving || it is EngineStatus.Failed }
            if (back is EngineStatus.Serving) loading.first { !it }
            true
        }
        if (finished == null) {
            Diagnostics.w(TAG, "catalogue install ${entry.id}: engine did not come back within $ACTIVATION_TIMEOUT_MILLIS ms")
        } else {
            Diagnostics.i(
                TAG,
                "catalogue install ${entry.id}: activation took ${android.os.SystemClock.elapsedRealtime() - began} ms",
            )
        }
    }

    fun clearMessage() {
        _message.value = null
    }

    /** Goes back to the version an update replaced. */
    fun rollback(id: String) {
        val entry = catalogue.entries.firstOrNull { it.id == id }
        if (_status.value is CatalogueStatus.Installing) return
        if (!CodeChanges.tryStart()) {
            _message.value = CodeChanges.BUSY
            return
        }
        scope.launch {
            try {
                val back = withContext(Dispatchers.IO) {
                    val version = installer.previousVersion(id)
                    installer.rollback(id).map { version }
                }
                back
                    .onSuccess {
                        onEngineStale()
                        _message.value = Strings.get(R.string.catalogue_went_back, entry?.name ?: id, it.orEmpty()).replace("  ", " ")
                    }
                    .onFailure { _message.value = Strings.get(R.string.catalogue_could_not_go_back, it.plainReason()) }
                _installed.value = installer.installed()
                _previous.value = previousVersions()
            } finally {
                CodeChanges.finish()
            }
        }
    }

    /** Removes [id] and every package it brought, and nothing else. */
    fun remove(id: String) {
        val entry = catalogue.entries.firstOrNull { it.id == id }
        if (_status.value is CatalogueStatus.Installing) return
        if (!CodeChanges.tryStart()) {
            _message.value = CodeChanges.BUSY
            return
        }
        scope.launch {
            try {
                val freed = withContext(Dispatchers.IO) { installer.remove(id) }
                onEngineStale()
                _message.value = Strings.get(R.string.catalogue_removed, entry?.name ?: id)
                Diagnostics.i(TAG, "catalogue remove $id freed ${freed / 1_000} kB")
                _installed.value = installer.installed()
                _previous.value = previousVersions()
            } finally {
                CodeChanges.finish()
            }
        }
    }

    fun ui(
        installed: Map<String, String>,
        status: CatalogueStatus,
        message: String?,
        previous: Map<String, String> = emptyMap(),
        updates: Map<String, String> = emptyMap(),
        checking: Boolean = false,
        lastChecked: Long? = null,
    ) = CatalogueUi(
        updates = updates,
        checking = checking,
        lastChecked = lastChecked,
        canCheck = canInstall && UpdateChecker.AVAILABLE,
        onCheck = ::checkForUpdates,
        entries = catalogue.entries,
        installed = installed,
        previous = previous,
        status = status,
        message = message,
        canInstall = canInstall,
        onInstall = ::request,
        onRemove = ::remove,
        onUpdate = ::update,
        onRollback = ::rollback,
    )

    companion object {
        private const val TAG = "CatalogueState"

        /** How long the engine may take to leave Serving once marked stale before we stop waiting. */
        private const val ACTIVATION_START_TIMEOUT_MILLIS = 5_000L

        /** How long the restarted engine may take to serve and read the ledger before we stop waiting. */
        private const val ACTIVATION_TIMEOUT_MILLIS = 60_000L

        /** Where catalogue plugins live: app-private, outside every project, never backed up. */
        fun rootOf(context: Context): File = File(context.filesDir, "catalogue")
    }
}

/** The catalogue as the screen takes it, collected from this state's flows. */
@androidx.compose.runtime.Composable
fun CatalogueState.collectUi(): CatalogueUi {
    val installedNow by installed.collectAsStateWithLifecycle()
    val statusNow by status.collectAsStateWithLifecycle()
    val messageNow by message.collectAsStateWithLifecycle()
    val previousNow by previous.collectAsStateWithLifecycle()
    val updatesNow by updates.collectAsStateWithLifecycle()
    val checkingNow by checking.collectAsStateWithLifecycle()
    val lastCheckedNow by lastChecked.collectAsStateWithLifecycle()
    return ui(
        installedNow, statusNow, messageNow, previousNow,
        updatesNow.mapValues { it.value.version }, checkingNow, lastCheckedNow,
    )
}

sealed interface CatalogueStatus {
    data object Idle : CatalogueStatus

    /** One catalogue entry is being installed, at [progress]; ends when the work has finished. */
    data class Installing(
        val id: String,
        val progress: CatalogueInstallProgress = CatalogueInstallProgress(),
    ) : CatalogueStatus
}

/** Everything the catalogue section of the Plugins screen takes. */
data class CatalogueUi(
    val entries: List<PluginCatalogue.Entry>,
    val installed: Map<String, String>,
    val previous: Map<String, String>,
    val status: CatalogueStatus,
    val message: String?,
    val canInstall: Boolean,
    val onInstall: (String) -> Unit,
    val onRemove: (String) -> Unit,
    val onUpdate: (String) -> Unit,
    val onRollback: (String) -> Unit,
    /** The newer version the last check found upstream, by plugin id. */
    val updates: Map<String, String> = emptyMap(),
    val checking: Boolean = false,
    val lastChecked: Long? = null,
    val canCheck: Boolean = false,
    val onCheck: () -> Unit = {},
) {
    companion object {
        val EMPTY = CatalogueUi(
            emptyList(), emptyMap(), emptyMap(), CatalogueStatus.Idle, null, false, {}, {}, {}, {},
        )
    }
}
