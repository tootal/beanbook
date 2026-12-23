package io.github.pintofi.beanbook.app.ui

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the bottom tabs for one ledger come from. */
enum class TabsMode(val key: String) {
    /** Read `bottomTabs` from `.beanbook-sync.json` in the ledger repository; default when absent. */
    LEDGER("ledger"),

    /** A layout saved on this device for this ledger, never written into the ledger. */
    CUSTOM("custom"),

    /** The built-in five tabs. */
    DEFAULT("default"),

    /** A layout saved on this device and shared by every ledger that selects this mode. */
    GLOBAL("global"),
    ;

    companion object {
        fun fromKey(key: String?): TabsMode = entries.firstOrNull { it.key == key } ?: LEDGER
    }
}

/**
 * Bottom tab layouts for each ledger, plus the app-wide shared layout.
 *
 * Each ledger picks a [TabsMode]: follow the configuration committed in its repository, use a
 * custom layout kept on this device, use the built-in default, or use the shared global layout.
 * The repository file is read-only here: the phone's GitHub sync pulls and cannot commit, so the
 * app never writes into the ledger folder. Local and global layouts live under app-private state.
 *
 * A ledger with no local file follows the ledger repository. Custom values written before this
 * mode existed (version 1 files from 1.0.35) are read as [TabsMode.CUSTOM] so existing layouts
 * keep working and are not mistaken for a repository configuration.
 */
class LedgerTabsStore(private val stateDir: File) {
    /** A tab layout and the Reports tab target. Empty report means "follow the ledger's default page". */
    data class Saved(
        val tabs: List<BottomTab> = BottomTabs.DEFAULT,
        val defaultReport: String = "",
    )

    /** Everything remembered locally for one ledger, including the repository copy last read. */
    data class State(
        val mode: TabsMode = TabsMode.LEDGER,
        val custom: Saved = Saved(),
        val ledger: Saved? = null,
        val ledgerError: String? = null,
    )

    private val tabsDir: File get() = File(stateDir, STATE_DIR_NAME)

    private val _states = MutableStateFlow<Map<String, State>>(emptyMap())
    val states: StateFlow<Map<String, State>> = _states.asStateFlow()

    private val _global = MutableStateFlow<Saved?>(null)
    val global: StateFlow<Saved?> = _global.asStateFlow()

    init {
        reloadAll()
    }

    fun stateOf(projectId: String?): State = projectId?.let { _states.value[it] } ?: State()

    fun customOf(projectId: String?): Saved = stateOf(projectId).custom

    fun globalOf(): Saved = _global.value ?: Saved()

    fun fileFor(projectId: String): File = File(tabsDir, projectId)

    private fun globalFile(): File = File(tabsDir, GLOBAL_FILE_NAME)

    /** The layout actually in effect for a ledger, after applying its source mode. */
    fun resolve(state: State, global: Saved?): Saved = when (state.mode) {
        TabsMode.LEDGER -> state.ledger ?: Saved()
        TabsMode.CUSTOM -> state.custom
        TabsMode.DEFAULT -> Saved()
        TabsMode.GLOBAL -> global ?: Saved()
    }

    fun resolve(projectId: String?): Saved = resolve(stateOf(projectId), _global.value)

    fun tabsOf(projectId: String?): List<BottomTab> = resolve(projectId).tabs

    fun defaultReportOf(projectId: String?): String = resolve(projectId).defaultReport

    @Synchronized
    fun reloadAll() {
        val previous = _states.value
        _global.value = readLocal(globalFile())?.saved?.takeIf { it != Saved() }
        val loaded = tabsDir.listFiles()
            ?.filter { it.isFile && it.name != GLOBAL_FILE_NAME && !it.name.endsWith(".tmp") }
            ?.mapNotNull { file ->
                readLocal(file)?.let { local ->
                    val before = previous[file.name]
                    file.name to State(
                        mode = local.mode,
                        custom = local.saved,
                        ledger = before?.ledger,
                        ledgerError = before?.ledgerError,
                    )
                }
            }
            ?.toMap()
            .orEmpty()
        _states.value = loaded
    }

    /** Re-reads one ledger's local choice and repository file after it was opened or synced. */
    @Synchronized
    fun refresh(projectId: String, ledgerDir: File? = null) {
        val before = _states.value[projectId]
        val local = readLocal(fileFor(projectId))
        val mode = local?.mode ?: TabsMode.LEDGER
        val custom = local?.saved ?: Saved()
        val (ledger, ledgerError) = if (ledgerDir != null) {
            readLedgerConfig(ledgerDir)
        } else {
            before?.ledger to before?.ledgerError
        }
        val next = State(mode = mode, custom = custom, ledger = ledger, ledgerError = ledgerError)
        _states.value = _states.value + (projectId to next)
    }

    @Synchronized
    fun setMode(projectId: String, mode: TabsMode) {
        updateState(projectId) { it.copy(mode = mode) }
    }

    /**
     * Switches source mode and gives `custom`/`global` a useful starting point when they have no
     * layout of their own yet, so choosing one does not silently jump back to the defaults.
     */
    @Synchronized
    fun switchMode(projectId: String, mode: TabsMode, seedFrom: Saved) {
        val current = stateOf(projectId)
        var custom = current.custom
        if (mode == TabsMode.CUSTOM && custom == Saved() && seedFrom != Saved()) {
            custom = seedFrom
        }
        if (mode == TabsMode.GLOBAL && _global.value == null && seedFrom != Saved()) {
            persistGlobal(seedFrom)
        }
        updateState(projectId) { it.copy(mode = mode, custom = custom) }
    }

    @Synchronized
    fun setTabs(projectId: String, tabs: List<BottomTab>) {
        updateState(projectId) {
            it.copy(mode = TabsMode.CUSTOM, custom = it.custom.copy(tabs = BottomTabs.sanitize(tabs)))
        }
    }

    @Synchronized
    fun setDefaultReport(projectId: String, report: String) {
        updateState(projectId) {
            it.copy(mode = TabsMode.CUSTOM, custom = it.custom.copy(defaultReport = report))
        }
    }

    @Synchronized
    fun setGlobalTabs(tabs: List<BottomTab>) {
        persistGlobal(globalOf().copy(tabs = BottomTabs.sanitize(tabs)))
    }

    @Synchronized
    fun setGlobalDefaultReport(report: String) {
        persistGlobal(globalOf().copy(defaultReport = report))
    }

    /**
     * Moves a layout left by a previous version into this ledger's custom local state, once. A
     * ledger that already has a local file wins, so a stale file or app setting cannot overwrite it.
     * The ledger file written by 1.0.34 is preferred over the old app-wide appearance setting.
     */
    @Synchronized
    fun adoptLegacy(
        projectId: String,
        legacyLedgerFile: File?,
        legacyTabs: List<BottomTab>?,
        legacyReport: String,
    ) {
        if (fileFor(projectId).isFile) return
        val frozen = legacyLedgerFile?.takeIf { it.isFile }?.let { readLocal(it)?.saved }
        val saved = frozen ?: Saved(
            tabs = legacyTabs ?: BottomTabs.DEFAULT,
            defaultReport = reportKey(legacyReport),
        )
        if (saved == Saved()) return
        updateState(projectId) { it.copy(mode = TabsMode.CUSTOM, custom = saved) }
    }

    private fun updateState(projectId: String, transform: (State) -> State) {
        val current = stateOf(projectId)
        val next = cleanState(transform(current))
        writeLocal(fileFor(projectId), next.mode, next.custom)
        _states.value = _states.value + (projectId to next)
    }

    private fun persistGlobal(saved: Saved) {
        val clean = cleanSaved(saved)
        if (clean == Saved()) {
            val file = globalFile()
            if (file.exists()) file.delete()
            _global.value = null
        } else {
            writeLocal(globalFile(), null, clean)
            _global.value = clean
        }
    }

    private fun cleanState(state: State): State =
        state.copy(custom = cleanSaved(state.custom))

    private fun cleanSaved(saved: Saved): Saved = Saved(
        tabs = BottomTabs.sanitize(saved.tabs),
        defaultReport = reportKey(saved.defaultReport),
    )


    private fun readLedgerConfig(ledgerDir: File): Pair<Saved?, String?> {
        val syncFile = File(ledgerDir, LedgerTabsConfig.SYNC_FILE_NAME)
        if (syncFile.isFile) {
            val text = runCatching { syncFile.readText(Charsets.UTF_8) }.getOrElse { error ->
                return null to (error.message ?: "cannot read file")
            }
            val parsed = LedgerTabsConfig.parseSyncConfig(text)
            parsed.getOrNull()?.let { return it to null }
            parsed.exceptionOrNull()?.let { error ->
                return null to (error.message ?: "invalid configuration")
            }
        }
        val file = File(ledgerDir, LedgerTabsConfig.LEGACY_FILE_NAME)
        if (!file.isFile) return null to null
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrElse { error ->
            return null to (error.message ?: "cannot read file")
        }
        return LedgerTabsConfig.parse(text).fold(
            onSuccess = { it to null },
            onFailure = { null to (it.message ?: "invalid configuration") },
        )
    }

    private data class LocalFile(val mode: TabsMode, val saved: Saved)

    private fun readLocal(file: File): LocalFile? {
        if (!file.isFile) return null
        val values = runCatching {
            file.readLines(Charsets.UTF_8).mapNotNull { line ->
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) return@mapNotNull null
                val separator = trimmed.indexOf('=')
                if (separator <= 0) return@mapNotNull null
                trimmed.substring(0, separator).trim() to trimmed.substring(separator + 1).trim()
            }.toMap()
        }.getOrNull() ?: return null
        if (values.isEmpty()) return null
        val saved = Saved(
            tabs = values["tabs"]?.let { BottomTabs.decode(it) } ?: BottomTabs.DEFAULT,
            defaultReport = reportKey(values["report"].orEmpty()),
        )
        // Files from before modes existed held a locally chosen layout, so they stay custom.
        val mode = values["mode"]?.let(TabsMode::fromKey) ?: TabsMode.CUSTOM
        return LocalFile(mode, saved)
    }

    /** Follow-ledger is the absence of a report key, so choosing it clears the stored value. */
    private fun reportKey(key: String): String =
        DefaultReport.fromKey(key).takeIf { it != DefaultReport.LEDGER_DEFAULT }?.name.orEmpty()

    private fun writeLocal(file: File, mode: TabsMode?, saved: Saved) {
        val text = buildString {
            appendLine("# Beanbook bottom tabs, saved on this device.")
            appendLine("version=2")
            if (mode != null) appendLine("mode=${mode.key}")
            appendLine("tabs=${BottomTabs.encode(saved.tabs)}")
            appendLine("report=${saved.defaultReport}")
        }
        writeAtomically(file, text)
    }

    private fun writeAtomically(file: File, text: String) {
        val parent = file.parentFile ?: return
        parent.mkdirs()
        val temp = File(parent, "${file.name}.tmp")
        FileOutputStream(temp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        try {
            Files.move(
                temp.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        runCatching {
            java.nio.channels.FileChannel.open(parent.toPath(), StandardOpenOption.READ).use { it.force(true) }
        }
    }

    companion object {
        private const val STATE_DIR_NAME = "ledger-tabs"
        private const val GLOBAL_FILE_NAME = "_global"

        /** The old in-ledger file from version 1.0.34, read once for migration only. */
        const val LEGACY_FILE_NAME = ".beanbook-tabs"
    }
}
