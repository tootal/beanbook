package io.github.pintofi.beanbook.app.github

import io.github.pintofi.beanbook.app.remote.KeystoreSecret
import io.github.pintofi.beanbook.core.data.Json
import io.github.pintofi.beanbook.core.data.github.GitHubSyncConfig
import java.io.File
import java.io.FileOutputStream

/** Which authentication credential is currently active for GitHub sync. */
enum class GitHubAuthMode {
    NONE,
    OAUTH,
    PAT,
}

/** Non-secret metadata for a Device Flow OAuth session. */
data class GitHubOAuthMetadata(
    val login: String? = null,
    val clientId: String = "",
    val accessTokenExpiresAtMs: Long? = null,
    val refreshTokenExpiresAtMs: Long? = null,
)

/**
 * Persists non-secret GitHub sync configuration in `filesDir/state/github-sync-config.json`,
 * auth mode / OAuth metadata in `filesDir/state/github-sync-auth.json`, and keeps both the
 * legacy Personal Access Token (`github-sync-token`) and Device Flow OAuth tokens encrypted
 * inside Android Keystore via [KeystoreSecret].
 */
class GitHubSyncSettings(private val stateDir: File) {

    private val configFile: File get() = stateDir.resolve("github-sync-config.json")
    private val authMetaFile: File get() = stateDir.resolve("github-sync-auth.json")
    private val patFile: File get() = stateDir.resolve("github-sync-token")
    private val oauthAccessFile: File get() = stateDir.resolve("github-sync-oauth-access")
    private val oauthRefreshFile: File get() = stateDir.resolve("github-sync-oauth-refresh")

    // Keep legacy PAT file name and Keystore alias untouched for zero-migration compatibility.
    private val secret = KeystoreSecret(
        file = patFile,
        alias = TOKEN_KEY_ALIAS,
    )
    private val oauthAccessSecret = KeystoreSecret(
        file = oauthAccessFile,
        alias = OAUTH_ACCESS_KEY_ALIAS,
    )
    private val oauthRefreshSecret = KeystoreSecret(
        file = oauthRefreshFile,
        alias = OAUTH_REFRESH_KEY_ALIAS,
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
            customClientId = obj.string("customClientId").orEmpty(),
        )
    }

    fun saveConfig(config: GitHubSyncConfig) {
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
            "customClientId" to Json.of(config.customClientId.trim()),
        ).write()
        writeAtomically(configFile, json)
    }

    fun hasToken(): Boolean = hasActiveCredential()

    fun hasPatToken(): Boolean = patFile.isFile

    fun hasOAuthToken(): Boolean = oauthAccessFile.isFile

    fun hasActiveCredential(): Boolean = when (loadAuthMode()) {
        GitHubAuthMode.OAUTH -> hasOAuthToken() || hasPatToken()
        GitHubAuthMode.PAT -> hasPatToken() || hasOAuthToken()
        GitHubAuthMode.NONE -> hasOAuthToken() || hasPatToken()
    }

    fun loadAuthMode(): GitHubAuthMode {
        val obj = readAuthMetaObj()
        val rawMode = obj?.string("authMode")
        val parsed = rawMode?.let { runCatching { GitHubAuthMode.valueOf(it) }.getOrNull() }
        if (parsed != null) {
            return when (parsed) {
                GitHubAuthMode.OAUTH -> if (hasOAuthToken()) GitHubAuthMode.OAUTH else if (hasPatToken()) GitHubAuthMode.PAT else GitHubAuthMode.NONE
                GitHubAuthMode.PAT -> if (hasPatToken()) GitHubAuthMode.PAT else if (hasOAuthToken()) GitHubAuthMode.OAUTH else GitHubAuthMode.NONE
                GitHubAuthMode.NONE -> if (hasOAuthToken()) GitHubAuthMode.OAUTH else if (hasPatToken()) GitHubAuthMode.PAT else GitHubAuthMode.NONE
            }
        }
        // Fallback when github-sync-auth.json does not exist yet (upgrading from legacy PAT).
        return when {
            hasOAuthToken() -> GitHubAuthMode.OAUTH
            hasPatToken() -> GitHubAuthMode.PAT
            else -> GitHubAuthMode.NONE
        }
    }

    fun loadOAuthMetadata(): GitHubOAuthMetadata? {
        val obj = readAuthMetaObj() ?: return null
        val login = obj.string("login")
        val clientId = obj.string("clientId").orEmpty()
        val accessExp = obj.long("accessTokenExpiresAtMs")
        val refreshExp = obj.long("refreshTokenExpiresAtMs")
        if (login == null && clientId.isEmpty() && accessExp == null && refreshExp == null) {
            return null
        }
        return GitHubOAuthMetadata(
            login = login,
            clientId = clientId,
            accessTokenExpiresAtMs = accessExp,
            refreshTokenExpiresAtMs = refreshExp,
        )
    }

    fun saveOAuthSession(
        accessToken: CharArray,
        refreshToken: CharArray?,
        metadata: GitHubOAuthMetadata,
        setAsActiveMode: Boolean = true,
    ) {
        oauthAccessSecret.store(accessToken)
        if (refreshToken != null && refreshToken.isNotEmpty()) {
            oauthRefreshSecret.store(refreshToken)
        } else {
            oauthRefreshSecret.clear()
        }
        val mode = if (setAsActiveMode) GitHubAuthMode.OAUTH else loadAuthMode()
        saveAuthMeta(mode, metadata)
    }

    fun updateOAuthLogin(login: String?) {
        val current = loadOAuthMetadata() ?: GitHubOAuthMetadata()
        saveAuthMeta(loadAuthMode(), current.copy(login = login))
    }

    fun readOAuthAccessToken(): CharArray? = oauthAccessSecret.read()

    fun readOAuthRefreshToken(): CharArray? = oauthRefreshSecret.read()

    fun clearOAuthSession() {
        oauthAccessSecret.clear()
        oauthRefreshSecret.clear()
        val nextMode = if (hasPatToken()) GitHubAuthMode.PAT else GitHubAuthMode.NONE
        saveAuthMeta(nextMode, metadata = null)
    }

    fun storeToken(token: CharArray) {
        secret.store(token)
        saveAuthMeta(GitHubAuthMode.PAT, loadOAuthMetadata())
    }

    fun readToken(): CharArray? = secret.read()

    fun clearToken() {
        secret.clear()
        val nextMode = if (hasOAuthToken()) GitHubAuthMode.OAUTH else GitHubAuthMode.NONE
        saveAuthMeta(nextMode, if (hasOAuthToken()) loadOAuthMetadata() else null)
    }

    private fun readAuthMetaObj(): Json.Obj? {
        if (!authMetaFile.isFile) return null
        return runCatching { authMetaFile.readText() }.getOrNull()
            ?.let { Json.parse(it) as? Json.Obj }
    }

    private fun saveAuthMeta(mode: GitHubAuthMode, metadata: GitHubOAuthMetadata?) {
        val fields = linkedMapOf<String, Json>(
            "authMode" to Json.of(mode.name),
        )
        if (metadata != null) {
            metadata.login?.let { fields["login"] = Json.of(it) }
            if (metadata.clientId.isNotBlank()) fields["clientId"] = Json.of(metadata.clientId)
            metadata.accessTokenExpiresAtMs?.let { fields["accessTokenExpiresAtMs"] = Json.of(it) }
            metadata.refreshTokenExpiresAtMs?.let { fields["refreshTokenExpiresAtMs"] = Json.of(it) }
        }
        writeAtomically(authMetaFile, Json.Obj(fields).write())
    }

    private fun writeAtomically(target: File, content: String) {
        stateDir.mkdirs()
        val tmp = File(stateDir, "${target.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun Json.Obj.stringList(name: String): List<String> =
        array(name).orEmpty().mapNotNull { (it as? Json.Str)?.value }.filter { it.isNotBlank() }

    private companion object {
        const val TOKEN_KEY_ALIAS = "io.github.pintofi.beanbook.github.sync.token"
        const val OAUTH_ACCESS_KEY_ALIAS = "io.github.pintofi.beanbook.github.sync.oauth.access"
        const val OAUTH_REFRESH_KEY_ALIAS = "io.github.pintofi.beanbook.github.sync.oauth.refresh"
    }
}
