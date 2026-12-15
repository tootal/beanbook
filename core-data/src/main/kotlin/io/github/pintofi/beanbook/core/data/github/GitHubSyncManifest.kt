package io.github.pintofi.beanbook.core.data.github

import io.github.pintofi.beanbook.core.data.Durable
import io.github.pintofi.beanbook.core.data.Json
import java.io.File

/** Recorded Git tree state for an incrementally synced project, kept outside the project folder. */
data class GitHubSyncManifest(
    val treeSha: String,
    val syncedAtEpochMs: Long,
    val files: Map<String, String>,
) {
    fun toJson(): String {
        val fileFields = files.entries.associate { (k, v) -> k to Json.of(v) }
        return Json.obj(
            "treeSha" to Json.of(treeSha),
            "syncedAtEpochMs" to Json.of(syncedAtEpochMs),
            "files" to Json.Obj(fileFields),
        ).write()
    }

    companion object {
        fun fileFor(stateDir: File, projectId: String): File =
            stateDir.resolve("github-sync/$projectId.json")

        fun read(file: File): GitHubSyncManifest? {
            if (!file.isFile) return null
            val root = runCatching { file.readText() }.getOrNull()
                ?.let { Json.parse(it) as? Json.Obj } ?: return null
            val treeSha = root.string("treeSha") ?: return null
            val syncedAt = root.long("syncedAtEpochMs") ?: 0L
            val filesObj = root.obj("files") ?: return null
            val files = buildMap {
                filesObj.fields.forEach { (path, node) ->
                    val sha = (node as? Json.Str)?.value
                    if (sha != null && GitHubSyncConfig.isSafeRelativePath(path)) {
                        put(path, sha)
                    }
                }
            }
            return GitHubSyncManifest(treeSha = treeSha, syncedAtEpochMs = syncedAt, files = files)
        }

        fun write(file: File, manifest: GitHubSyncManifest) {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            Durable.writeText(tmp, manifest.toJson())
            if (!tmp.renameTo(file)) {
                Durable.copy(tmp, file)
                tmp.delete()
            }
            Durable.syncDirectory(file.parentFile)
        }
    }
}
