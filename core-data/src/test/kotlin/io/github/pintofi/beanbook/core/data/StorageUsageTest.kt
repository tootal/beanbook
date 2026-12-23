package io.github.pintofi.beanbook.core.data

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StorageUsageTest {

    private val root: File = Files.createTempDirectory("storage-usage").toFile()
    private val filesDir = root.resolve("files")
    private val cacheDir = root.resolve("cache")
    private val workspace = ProjectWorkspace(filesDir)
    private val registry = ProjectRegistry(workspace, filesDir.resolve("state"))

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun write(file: File, bytes: Int) {
        file.parentFile?.mkdirs()
        file.writeBytes(ByteArray(bytes))
    }

    @Test
    fun `measures ledgers, documents, cache and trash separately`() {
        workspace.createProject("household", title = "Household")
        workspace.createProject("travel", title = "Travel")
        registry.setActive("household")
        write(filesDir.resolve("projects/household/documents/receipt.pdf"), 1000)
        write(filesDir.resolve("projects/household/files/extra.beancount"), 200)
        write(filesDir.resolve("projects/travel/documents/ticket.pdf"), 300)
        write(workspace.cacheDir.resolve("household/parse.bin"), 400)
        write(cacheDir.resolve("ledger-snapshots/one.bin"), 300)
        write(cacheDir.resolve("restore.bcaz"), 100)
        write(cacheDir.resolve("captures/page-1.jpg"), 200)
        write(cacheDir.resolve("scripts/tmp.py"), 50)
        write(cacheDir.resolve("beanbook-script-1.live"), 25)
        write(workspace.documentTrashDir.resolve("household/1/receipt.pdf"), 150)

        val usage = StorageUsageReader.measure(
            workspace = workspace,
            cacheDir = cacheDir,
            registry = registry,
            activeProjectId = "household",
            deviceTotalBytes = 10_000,
            deviceFreeBytes = 4_000,
        )

        assertEquals("household", usage.ledgers.first().id)
        assertTrue(usage.ledgers.first().active)
        val household = usage.ledgers.first { it.id == "household" }
        assertEquals(1000L, household.documentBytes)
        assertEquals(household.totalBytes - 1000L, household.ledgerBytes)
        assertEquals(300L, usage.ledgers.first { it.id == "travel" }.documentBytes)
        assertEquals(usage.ledgers.sumOf { it.totalBytes }, usage.ledgersBytes)
        // The engine cache, parse snapshots and a leftover archive; not pending captures or scripts.
        assertEquals(800L, usage.cacheBytes)
        assertEquals(150L, usage.deletedDocumentBytes)
        assertEquals(usage.dataBytes, usage.ledgersBytes + usage.cacheBytes + usage.deletedDocumentBytes + usage.otherBytes)
        assertTrue(usage.otherBytes >= 275L)
        assertEquals(6_000L, usage.deviceUsedBytes)
    }

    @Test
    fun `clearing cache keeps pending captures and running scripts`() {
        write(workspace.cacheDir.resolve("household/widget.bin"), 400)
        write(cacheDir.resolve("ledger-snapshots/one.bin"), 300)
        write(cacheDir.resolve("captures/page-1.jpg"), 200)
        write(cacheDir.resolve("scripts/tmp.py"), 50)
        write(cacheDir.resolve("beanbook-script-1.live"), 25)
        write(cacheDir.resolve("plugin-install-running/scratch.zip"), 75)
        val before = StorageUsageReader.measure(workspace, cacheDir, registry, null, 0, 0).cacheBytes
        assertEquals(700L, before)

        val freed = StorageUsageReader.clearCaches(workspace, cacheDir)

        assertEquals(700L, freed)
        assertEquals(0L, StorageUsageReader.measure(workspace, cacheDir, registry, null, 0, 0).cacheBytes)
        assertFalse(cacheDir.resolve("ledger-snapshots").exists())
        assertTrue(cacheDir.resolve("captures/page-1.jpg").isFile)
        assertTrue(cacheDir.resolve("scripts/tmp.py").isFile)
        assertTrue(cacheDir.resolve("beanbook-script-1.live").isFile)
        assertTrue(cacheDir.resolve("plugin-install-running/scratch.zip").isFile)
    }

    @Test
    fun `clearing deleted documents empties only the document trash`() {
        write(workspace.documentTrashDir.resolve("household/1/receipt.pdf"), 150)
        write(filesDir.resolve("projects/keep/documents/kept.pdf"), 80)

        val freed = StorageUsageReader.clearDeletedDocuments(workspace)

        assertEquals(150L, freed)
        assertEquals(0L, StorageUsageReader.measure(workspace, cacheDir, registry, null, 0, 0).deletedDocumentBytes)
        assertTrue(filesDir.resolve("projects/keep/documents/kept.pdf").isFile)
    }

    @Test
    fun `sizes use binary units with two decimals`() {
        assertEquals("0 B", formatStorageBytes(0))
        assertEquals("512 B", formatStorageBytes(512))
        assertEquals("1.00 KB", formatStorageBytes(1024))
        assertEquals("1.50 KB", formatStorageBytes(1536))
        assertEquals("1.00 MB", formatStorageBytes(1024L * 1024))
        assertEquals("1.00 GB", formatStorageBytes(1024L * 1024 * 1024))
    }
}