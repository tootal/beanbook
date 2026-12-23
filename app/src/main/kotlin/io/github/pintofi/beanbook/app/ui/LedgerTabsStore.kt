package io.github.pintofi.beanbook.app.ui

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Bottom tab layout and the Reports tab target for each ledger, kept in this device's app state.
 *
 * The ledger itself is synced from GitHub read-only, so a file written inside the ledger could not
 * be committed from the phone and would be overwritten by the next sync. Keeping the layout in the
 * app's private state still scopes it to one ledger, without modifying ledger files.
 *
 * A ledger with nothing saved has no file and uses [BottomTabs.DEFAULT]. Writes are flushed and
 * renamed into place, so a process death never leaves a half-written config that would silently
 * reset the bar.
 */
class LedgerTabsStore(private val stateDir: File) {
    /** What a ledger's state can carry. Empty report means "follow the ledger's default page". */
    data class Saved(
        val tabs: List<BottomTab> = BottomTabs.DEFAULT,
        val defaultReport: String = "",
    )

    private val tabsDir: File get() = File(stateDir, STATE_DIR_NAME)

    private val _configs = MutableStateFlow<Map<String, Saved>>(emptyMap())
    val configs: StateFlow<Map<String, Saved>> = _configs.asStateFlow()

    init {
        reloadAll()
    }

    fun configOf(projectId: String?): Saved? = projectId?.let { _configs.value[it] }

    fun tabsOf(projectId: String?): List<BottomTab> = configOf(projectId)?.tabs ?: BottomTabs.DEFAULT

    fun defaultReportOf(projectId: String?): String = configOf(projectId)?.defaultReport.orEmpty()

    fun fileFor(projectId: String): File = File(tabsDir, projectId)

    @Synchronized
    fun reloadAll() {
        val loaded = tabsDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?.mapNotNull { file ->
                readFile(file)?.let { file.name to it }
            }
            ?.toMap()
            .orEmpty()
        _configs.value = loaded
    }

    /** Re-reads one ledger after it was opened, synced, or restored. */
    @Synchronized
    fun refresh(projectId: String) {
        val saved = readFile(fileFor(projectId))
        _configs.value = if (saved == null) {
            _configs.value - projectId
        } else {
            _configs.value + (projectId to saved)
        }
    }

    @Synchronized
    fun setTabs(projectId: String, tabs: List<BottomTab>) {
        val current = configOf(projectId) ?: Saved()
        save(projectId, current.copy(tabs = BottomTabs.sanitize(tabs)))
    }

    @Synchronized
    fun setDefaultReport(projectId: String, report: String) {
        val current = configOf(projectId) ?: Saved()
        save(projectId, current.copy(defaultReport = report))
    }

    /**
     * Moves a layout left by a previous version into this ledger's local state, once. A ledger
     * that already has local state wins, so a stale file or app setting cannot overwrite it.
     * The ledger file is preferred over the old app-wide appearance setting because it is what
     * version 1.0.34 wrote for this ledger.
     */
    @Synchronized
    fun adoptLegacy(
        projectId: String,
        legacyLedgerFile: File?,
        legacyTabs: List<BottomTab>?,
        legacyReport: String,
    ) {
        if (fileFor(projectId).isFile) return
        val frozen = legacyLedgerFile?.takeIf { it.isFile }?.let { readFile(it) }
        val saved = frozen ?: Saved(
            tabs = legacyTabs ?: BottomTabs.DEFAULT,
            defaultReport = legacyReport,
        )
        if (saved.tabs == BottomTabs.DEFAULT && saved.defaultReport.isBlank()) return
        save(projectId, saved)
    }

    private fun save(projectId: String, saved: Saved) {
        val clean = Saved(
            tabs = BottomTabs.sanitize(saved.tabs),
            defaultReport = reportKey(saved.defaultReport),
        )
        val file = fileFor(projectId)
        if (clean.tabs == BottomTabs.DEFAULT && clean.defaultReport.isEmpty()) {
            if (file.exists()) file.delete()
            _configs.value = _configs.value - projectId
            return
        }
        writeAtomically(file, encode(clean))
        _configs.value = _configs.value + (projectId to clean)
    }

    private fun readFile(file: File): Saved? {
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
        val tabs = values["tabs"]?.let { BottomTabs.decode(it) } ?: BottomTabs.DEFAULT
        val report = reportKey(values["report"].orEmpty())
        return Saved(tabs = tabs, defaultReport = report)
    }

    /** Follow-ledger is the absence of a report key, so choosing it clears the stored value. */
    private fun reportKey(key: String): String =
        DefaultReport.fromKey(key).takeIf { it != DefaultReport.LEDGER_DEFAULT }?.name.orEmpty()

    private fun encode(saved: Saved): String = buildString {
        appendLine("# Beanbook bottom tabs for one ledger, saved on this device.")
        appendLine("version=1")
        appendLine("tabs=${BottomTabs.encode(saved.tabs)}")
        appendLine("report=${saved.defaultReport}")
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

        /** The old in-ledger file from version 1.0.34, read once for migration. */
        const val LEGACY_FILE_NAME = ".beanbook-tabs"
    }
}