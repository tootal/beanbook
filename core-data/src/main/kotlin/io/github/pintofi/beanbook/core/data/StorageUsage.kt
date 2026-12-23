package io.github.pintofi.beanbook.core.data

import java.io.File
import java.util.Locale

private const val KIB = 1024.0
private const val MIB = KIB * 1024
private const val GIB = MIB * 1024

/** Human-readable size in binary units (1024), two decimals, as the rest of Beanbook reports sizes. */
fun formatStorageBytes(bytes: Long): String {
    val value = bytes.coerceAtLeast(0L)
    return when {
        value >= GIB.toLong() -> String.format(Locale.US, "%.2f GB", value / GIB)
        value >= MIB.toLong() -> String.format(Locale.US, "%.2f MB", value / MIB)
        value >= KIB.toLong() -> String.format(Locale.US, "%.2f KB", value / KIB)
        else -> "$value B"
    }
}

/** One ledger's share of app storage, split between ledger files and filed documents. */
data class LedgerStorage(
    val id: String,
    val title: String,
    val fileCount: Int,
    val totalBytes: Long,
    val documentBytes: Long,
    val active: Boolean,
) {
    val ledgerBytes: Long get() = (totalBytes - documentBytes).coerceAtLeast(0L)
}

/**
 * Where Beanbook's private storage is going, measured from the filesystem rather than from an
 * estimate (docs/storage-and-backup.md §1).
 *
 * Categories add up to [dataBytes]: [ledgersBytes] + [cacheBytes] + [deletedDocumentBytes] +
 * [otherBytes]. [cacheBytes] is the part the Storage screen may clear: regenerable caches and
 * scratch files, not capture pages or a script that may still be running.
 */
data class StorageUsage(
    val dataBytes: Long,
    val ledgersBytes: Long,
    val cacheBytes: Long,
    val deletedDocumentBytes: Long,
    val otherBytes: Long,
    val ledgers: List<LedgerStorage>,
    val deviceTotalBytes: Long,
    val deviceFreeBytes: Long,
) {
    val deviceUsedBytes: Long get() = (deviceTotalBytes - deviceFreeBytes).coerceAtLeast(0L)
}

/**
 * Measures and trims the app's own storage. No engine is started: sizes are a filesystem question.
 */
object StorageUsageReader {

    /** Cache entries this screen owns: regenerable, and never an unfinished capture or running script. */
    private const val LEDGER_SNAPSHOT_CACHE = "ledger-snapshots"
    private const val DIAGNOSTICS_CACHE = "diagnostics"
    private val SAFE_CACHE_FILES = setOf("restore.bcaz", "retention-check.bcaz")

    fun measure(
        workspace: ProjectWorkspace,
        cacheDir: File,
        registry: ProjectRegistry,
        activeProjectId: String?,
        deviceTotalBytes: Long,
        deviceFreeBytes: Long,
    ): StorageUsage {
        val filesDir = workspace.projectsDir.parentFile
        val ledgers = workspace.listProjects().map { id ->
            measureLedger(workspace, registry, id, id == activeProjectId)
        }.sortedWith(compareByDescending<LedgerStorage> { it.active }.thenByDescending { it.totalBytes }.thenBy { it.title })
        val ledgersBytes = ledgers.sumOf { it.totalBytes }
        val cacheBytes = clearableCacheBytes(workspace, cacheDir)
        val deletedDocumentBytes = treeBytes(workspace.documentTrashDir)
        val dataBytes = treeBytes(filesDir) + treeBytes(cacheDir)
        val otherBytes = (dataBytes - ledgersBytes - cacheBytes - deletedDocumentBytes).coerceAtLeast(0L)
        return StorageUsage(
            dataBytes = dataBytes,
            ledgersBytes = ledgersBytes,
            cacheBytes = cacheBytes,
            deletedDocumentBytes = deletedDocumentBytes,
            otherBytes = otherBytes,
            ledgers = ledgers,
            deviceTotalBytes = deviceTotalBytes,
            deviceFreeBytes = deviceFreeBytes,
        )
    }

    /** Deletes regenerable caches and returns how many bytes were actually freed. */
    fun clearCaches(workspace: ProjectWorkspace, cacheDir: File): Long {
        val before = clearableCacheBytes(workspace, cacheDir)
        if (before == 0L) return 0L
        workspace.cacheDir.listFiles().orEmpty().forEach { it.deleteRecursively() }
        cacheDir.listFiles().orEmpty().filter { isClearableCacheEntry(it.name) }.forEach { it.deleteRecursively() }
        return (before - clearableCacheBytes(workspace, cacheDir)).coerceAtLeast(0L)
    }

    /** Permanently empties the deleted-document trash and returns how many bytes were freed. */
    fun clearDeletedDocuments(workspace: ProjectWorkspace): Long {
        val before = treeBytes(workspace.documentTrashDir)
        if (before == 0L) return 0L
        workspace.documentTrashDir.listFiles().orEmpty().forEach { it.deleteRecursively() }
        return (before - treeBytes(workspace.documentTrashDir)).coerceAtLeast(0L)
    }

    private fun measureLedger(
        workspace: ProjectWorkspace,
        registry: ProjectRegistry,
        id: String,
        active: Boolean,
    ): LedgerStorage {
        val dir = workspace.projectDir(id)
        var files = 0
        var total = 0L
        var documents = 0L
        dir.walkTopDown().filter { it.isFile }.forEach { file ->
            files += 1
            val size = file.length()
            total += size
            if (isDocument(dir, file)) documents += size
        }
        return LedgerStorage(
            id = id,
            title = registry.titleOf(id),
            fileCount = files,
            totalBytes = total,
            documentBytes = documents,
            active = active,
        )
    }

    private fun isDocument(projectDir: File, file: File): Boolean =
        file.relativeTo(projectDir).invariantSeparatorsPath.startsWith("documents/")

    private fun clearableCacheBytes(workspace: ProjectWorkspace, cacheDir: File): Long =
        treeBytes(workspace.cacheDir) +
            cacheDir.listFiles().orEmpty().filter { isClearableCacheEntry(it.name) }.sumOf { treeBytes(it) }

    private fun isClearableCacheEntry(name: String): Boolean =
        name == LEDGER_SNAPSHOT_CACHE ||
            name == DIAGNOSTICS_CACHE ||
            name in SAFE_CACHE_FILES ||
            (name.startsWith("import-") && name.endsWith(".zip"))

    private fun treeBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}