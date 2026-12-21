package io.github.pintofi.beanbook.core.data.github

import io.github.pintofi.beanbook.core.domain.CoreText

import io.github.pintofi.beanbook.core.data.Durable
import io.github.pintofi.beanbook.core.data.ProjectWorkspace
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Progress updates emitted during [GitHubSyncEngine.sync]. */
data class GitHubSyncProgress(
    val phase: String,
    val completed: Int = 0,
    val total: Int = 0,
)

/** Summary returned after a successful [GitHubSyncEngine.sync]. */
data class GitHubSyncResult(
    val projectId: String,
    val treeSha: String,
    val downloadedCount: Int,
    val skippedCount: Int,
    val deletedCount: Int,
    val totalFiles: Int,
    val rootPath: String,
    val effectiveConfig: GitHubSyncConfig = GitHubSyncConfig(repo = ""),
    val usedRepoConfig: Boolean = false,
)

/**
 * Incrementally synchronizes a GitHub repository into a [ProjectWorkspace] project directory.
 *
 * Only files not excluded by [GitHubSyncConfig.excludePrefixes] are fetched, and only blobs
 * whose Git SHA changed since the last [GitHubSyncManifest] are downloaded.
 */
class GitHubSyncEngine(
    private val client: GitHubApiClient,
) {
    suspend fun sync(
        config: GitHubSyncConfig,
        token: CharArray?,
        workspace: ProjectWorkspace,
        stateDir: File,
        onProgress: (GitHubSyncProgress) -> Unit = {},
    ): GitHubSyncResult {
        val (owner, repoName) = config.validatedOwnerAndRepo()

        onProgress(GitHubSyncProgress(CoreText.t("Fetching repository file index…", "正在获取仓库文件索引…")))
        val resolved = kotlinx.coroutines.withContext(Dispatchers.IO) {
            client.resolveTreeWithRepoConfig(
                owner = owner,
                repo = repoName,
                branch = config.branch.trim(),
                token = token,
                baseConfig = config,
            )
        }
        val effectiveConfig = resolved.effectiveConfig
        val treeSha = resolved.treeSha
        val remoteFiles = resolved.files
        val projectId = effectiveConfig.projectId.trim()
        val normalizedRoot = requireNotNull(ProjectWorkspace.validRoot(effectiveConfig.rootFile.trim()))
        require(normalizedRoot in remoteFiles) {
            CoreText.t(
                "Root file '%1\$s' was not found (or was excluded) in %2\$s/%3\$s",
                "在 %2\$s/%3\$s 中找不到根文件 '%1\$s'（或它被排除了）",
                normalizedRoot, owner, repoName,
            )
        }

        val manifestFile = GitHubSyncManifest.fileFor(stateDir, projectId)
        val previous = GitHubSyncManifest.read(manifestFile)
        val oldFiles = previous?.files.orEmpty()

        val projectDir = workspace.projectDir(projectId)
        kotlinx.coroutines.withContext(Dispatchers.IO) { projectDir.mkdirs() }
        val canonicalRoot = projectDir.canonicalFile

        val toDownload = remoteFiles.entries.filter { (path, sha) ->
            oldFiles[path] != sha || !resolveInside(canonicalRoot, path).isFile
        }
        val toDelete = oldFiles.keys.filter { it !in remoteFiles }
        val skippedCount = remoteFiles.size - toDownload.size
        val syncedFiles = ConcurrentHashMap<String, String>(oldFiles)
        val checkpointLock = Any()

        downloadAll(
            owner = owner,
            repoName = repoName,
            toDownload = toDownload,
            canonicalRoot = canonicalRoot,
            token = token,
            manifestFile = manifestFile,
            previousTreeSha = previous?.treeSha.orEmpty(),
            syncedFiles = syncedFiles,
            checkpointLock = checkpointLock,
            onProgress = onProgress,
        )

        kotlinx.coroutines.withContext(Dispatchers.IO) {
            toDelete.forEach { rel ->
                val target = resolveInside(canonicalRoot, rel)
                if (target.isFile) {
                    target.delete()
                    pruneEmptyParents(target.parentFile, canonicalRoot)
                }
            }
            val effectiveRoot = writeEffectiveRoot(
                canonicalRoot = canonicalRoot,
                normalizedRoot = normalizedRoot,
                skipIncludes = effectiveConfig.skipIncludes,
                skipPlugins = effectiveConfig.skipPlugins,
            )
            // Clear first so replacing an existing root record file works on both Linux and Windows.
            workspace.clearRoot(projectId)
            workspace.setRoot(projectId, effectiveRoot)

            GitHubSyncManifest.write(
                manifestFile,
                GitHubSyncManifest(
                    treeSha = treeSha,
                    syncedAtEpochMs = System.currentTimeMillis(),
                    files = remoteFiles,
                ),
            )
        }

        val effectiveRoot = if (
            effectiveConfig.skipIncludes.any { it.isNotBlank() } ||
            effectiveConfig.skipPlugins.any { it.isNotBlank() }
        ) {
            GitHubSyncConfig.FILTERED_ENTRY_FILE
        } else {
            normalizedRoot
        }
        return GitHubSyncResult(
            projectId = projectId,
            treeSha = treeSha,
            downloadedCount = toDownload.size,
            skippedCount = skippedCount,
            deletedCount = toDelete.size,
            totalFiles = remoteFiles.size,
            rootPath = effectiveRoot,
            effectiveConfig = effectiveConfig,
            usedRepoConfig = resolved.usedRepoConfig,
        )
    }

    private suspend fun downloadAll(
        owner: String,
        repoName: String,
        toDownload: List<Map.Entry<String, String>>,
        canonicalRoot: File,
        token: CharArray?,
        manifestFile: File,
        previousTreeSha: String,
        syncedFiles: ConcurrentHashMap<String, String>,
        checkpointLock: Any,
        onProgress: (GitHubSyncProgress) -> Unit,
    ) {
        if (toDownload.isEmpty()) return
        val total = toDownload.size
        val done = AtomicInteger(0)
        onProgress(GitHubSyncProgress(CoreText.t("Downloading %1\$s file(s)…", "正在下载 %1\$s 个文件…", total), completed = 0, total = total))
        val gate = Semaphore(MAX_CONCURRENT_BLOB_DOWNLOADS)
        try {
            coroutineScope {
                toDownload.map { (relPath, blobSha) ->
                    async(Dispatchers.IO) {
                        gate.withPermit {
                            val bytes = client.fetchBlob(owner, repoName, blobSha, token)
                            val target = resolveInside(canonicalRoot, relPath)
                            writeAtomically(target, bytes)
                            syncedFiles[relPath] = blobSha
                            val finished = done.incrementAndGet()
                            if (finished % CHECKPOINT_INTERVAL == 0) {
                                synchronized(checkpointLock) {
                                    writeCheckpointManifest(manifestFile, previousTreeSha, syncedFiles)
                                }
                            }
                            onProgress(GitHubSyncProgress(CoreText.t("Downloading files…", "正在下载文件…"), completed = finished, total = total))
                        }
                    }
                }.awaitAll()
            }
        } finally {
            val completed = done.get()
            if (completed in 1 until total) {
                withContext(NonCancellable) {
                    synchronized(checkpointLock) {
                        runCatching {
                            writeCheckpointManifest(manifestFile, previousTreeSha, syncedFiles)
                        }
                    }
                }
            }
        }
    }

    private fun writeCheckpointManifest(
        manifestFile: File,
        treeSha: String,
        syncedFiles: Map<String, String>,
    ) {
        GitHubSyncManifest.write(
            manifestFile,
            GitHubSyncManifest(
                treeSha = treeSha,
                syncedAtEpochMs = System.currentTimeMillis(),
                files = syncedFiles.toMap(),
            ),
        )
    }

    private fun writeEffectiveRoot(
        canonicalRoot: File,
        normalizedRoot: String,
        skipIncludes: List<String>,
        skipPlugins: List<String>,
    ): String {
        val cleanIncludes = skipIncludes.map { it.trim() }.filter { it.isNotEmpty() }
        val cleanPlugins = skipPlugins.map { it.trim() }.filter { it.isNotEmpty() }
        val filteredEntry = resolveInside(canonicalRoot, GitHubSyncConfig.FILTERED_ENTRY_FILE)
        if (cleanIncludes.isEmpty() && cleanPlugins.isEmpty()) {
            if (filteredEntry.isFile) filteredEntry.delete()
            return normalizedRoot
        }
        val original = resolveInside(canonicalRoot, normalizedRoot).readText(Charsets.UTF_8)
        val rewritten = GitHubSyncConfig.buildFilteredEntry(
            originalText = original,
            skipIncludes = cleanIncludes,
            skipPlugins = cleanPlugins,
        )
        writeAtomically(filteredEntry, rewritten.toByteArray(Charsets.UTF_8))
        return GitHubSyncConfig.FILTERED_ENTRY_FILE
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        Durable.writeBytes(tmp, bytes)
        if (!tmp.renameTo(target)) {
            Durable.copy(tmp, target)
            tmp.delete()
        }
    }

    private fun resolveInside(canonicalRoot: File, relativePath: String): File {
        require(GitHubSyncConfig.isSafeRelativePath(relativePath)) {
            CoreText.t("Unsafe relative path: %1\$s", "不安全的相对路径：%1\$s", relativePath)
        }
        val resolved = canonicalRoot.resolve(relativePath).canonicalFile
        val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar) + File.separatorChar
        require(resolved.path.startsWith(rootPrefix)) {
            CoreText.t("Path escapes project root: %1\$s", "路径超出了项目根目录：%1\$s", relativePath)
        }
        return resolved
    }

    private fun pruneEmptyParents(start: File?, canonicalRoot: File) {
        var current = start
        while (current != null && current != canonicalRoot) {
            val contents = current.list()
            if (contents != null && contents.isEmpty()) {
                current.delete()
                current = current.parentFile
            } else {
                break
            }
        }
    }

    companion object {
        private const val MAX_CONCURRENT_BLOB_DOWNLOADS = 4
        private const val CHECKPOINT_INTERVAL = 25
    }
}
