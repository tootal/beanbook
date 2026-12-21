package io.github.pintofi.beanbook.app.github

import io.github.pintofi.beanbook.app.remote.KeystoreSecret
import io.github.pintofi.beanbook.core.data.Json
import io.github.pintofi.beanbook.core.data.github.GitHubSyncConfig
import java.io.File
import java.io.FileOutputStream

/**
 * Persists non-secret GitHub sync configuration in `filesDir/state/github-sync-config.json`
 * and keeps the Personal Access Token encrypted inside Android Keystore via [KeystoreSecret].
 */
class GitHubSyncSettings(private val stateDir: File) {

    private val configFile: File get() = stateDir.resolve("github-sync-config.json")
    private val secret = KeystoreSecret(
        file = stateDir.resolve("github-sync-token"),
        alias = TOKEN_KEY_ALIAS,
    )

    fun loadConfig(): GitHubSyncConfig {
        if (!configFile.isFile) return GitHubSyncConfig(repo = "")
        val obj = runCatching { configFile.readText() }.getOrNull()
            ?.let { Json.parse(it) as? Json.Obj } ?: return GitHubSyncConfig(repo = "")
        return GitHubSyncConfig(
            repo = obj.string("repo").orEmpty(),
            branch = obj.string("branch")?.takeIf { it.isNotBlank() } ?: "main",
            projectId = obj.string("projectId")?.takeIf { it.isNotBlank() }
                ?: GitHubSyncConfig.DEFAULT_PROJECT_ID,
            rootFile = obj.string("rootFile")?.takeIf { it.isNotBlank() }
                ?: GitHubSyncConfig.DEFAULT_ROOT_FILE,
            excludePrefixes = obj.stringList("excludePrefixes"),
            skipIncludes = obj.stringList("skipIncludes"),
            skipPlugins = obj.stringList("skipPlugins"),
            pythonDirs = obj.stringList("pythonDirs"),
            requiredPlugins = obj.stringList("requiredPlugins"),
        )
    }

    fun saveConfig(config: GitHubSyncConfig) {
        stateDir.mkdirs()
        val json = Json.obj(
            "repo" to Json.of(config.repo.trim()),
            "branch" to Json.of(config.branch.trim()),
            "projectId" to Json.of(config.projectId.trim()),
            "rootFile" to Json.of(config.rootFile.trim()),
            "excludePrefixes" to Json.arr(config.excludePrefixes.map(Json.Companion::of)),
            "skipIncludes" to Json.arr(config.skipIncludes.map(Json.Companion::of)),
            "skipPlugins" to Json.arr(config.skipPlugins.map(Json.Companion::of)),
            "pythonDirs" to Json.arr(config.pythonDirs.map(Json.Companion::of)),
            "requiredPlugins" to Json.arr(config.requiredPlugins.map(Json.Companion::of)),
        ).write()
        val tmp = File(stateDir, "${configFile.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(json.toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        if (!tmp.renameTo(configFile)) {
            tmp.copyTo(configFile, overwrite = true)
            tmp.delete()
        }
    }

    fun hasToken(): Boolean = stateDir.resolve("github-sync-token").isFile

    fun storeToken(token: CharArray) {
        secret.store(token)
    }

    fun readToken(): CharArray? = secret.read()

    fun clearToken() {
        secret.clear()
    }

    private fun Json.Obj.stringList(name: String): List<String> =
        array(name).orEmpty().mapNotNull { (it as? Json.Str)?.value }.filter { it.isNotBlank() }

    private companion object {
        const val TOKEN_KEY_ALIAS = "io.github.pintofi.beanbook.github.sync.token"
    }
}
