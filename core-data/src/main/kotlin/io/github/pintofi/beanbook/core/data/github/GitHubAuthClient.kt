package io.github.pintofi.beanbook.core.data.github

import io.github.pintofi.beanbook.core.data.Json
import io.github.pintofi.beanbook.core.domain.CoreText
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/** Response returned by `POST https://github.com/login/device/code`. */
data class DeviceCodeResponse(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val expiresInSeconds: Int,
    val intervalSeconds: Int,
)

/** User-to-server OAuth token issued by GitHub App Device Flow or refresh. */
data class GitHubOAuthToken(
    val accessToken: CharArray,
    val expiresInSeconds: Long?,
    val refreshToken: CharArray?,
    val refreshTokenExpiresInSeconds: Long?,
    val tokenType: String = "bearer",
    val scope: String = "",
) {
    /** Overwrites sensitive token buffers in memory once no longer needed. */
    fun wipe() {
        accessToken.fill('\u0000')
        refreshToken?.fill('\u0000')
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GitHubOAuthToken) return false
        return accessToken.contentEquals(other.accessToken) &&
            expiresInSeconds == other.expiresInSeconds &&
            ((refreshToken == null && other.refreshToken == null) ||
                (refreshToken != null && other.refreshToken != null && refreshToken.contentEquals(other.refreshToken))) &&
            refreshTokenExpiresInSeconds == other.refreshTokenExpiresInSeconds &&
            tokenType == other.tokenType &&
            scope == other.scope
    }

    override fun hashCode(): Int {
        var result = accessToken.contentHashCode()
        result = 31 * result + (expiresInSeconds?.hashCode() ?: 0)
        result = 31 * result + (refreshToken?.contentHashCode() ?: 0)
        result = 31 * result + (refreshTokenExpiresInSeconds?.hashCode() ?: 0)
        result = 31 * result + tokenType.hashCode()
        result = 31 * result + scope.hashCode()
        return result
    }
}

/** Result of polling `POST https://github.com/login/oauth/access_token` during Device Flow. */
sealed interface DevicePollResult {
    data object Pending : DevicePollResult
    data class SlowDown(val intervalSeconds: Int?) : DevicePollResult
    data class Authorized(val token: GitHubOAuthToken) : DevicePollResult
    data object Expired : DevicePollResult
    data object Denied : DevicePollResult
    data class Error(val code: String, val message: String) : DevicePollResult
}

/** Minimal profile returned by `GET /user`. */
data class GitHubUserSummary(
    val login: String,
    val name: String? = null,
)

/** Repository accessible via the signed-in user's GitHub App installation(s). */
data class GitHubRepoSummary(
    val fullName: String,
    val defaultBranch: String,
    val isPrivate: Boolean,
)

/** Transport abstraction over GitHub Device Flow & installation APIs for JVM unit tests. */
interface GitHubAuthTransport {
    fun requestDeviceCode(clientId: String): DeviceCodeResponse
    fun pollDeviceToken(clientId: String, deviceCode: String): DevicePollResult
    fun refreshAccessToken(clientId: String, refreshToken: CharArray): GitHubOAuthToken
    fun fetchAuthenticatedUser(token: CharArray): GitHubUserSummary
    fun fetchAuthorizedRepositories(token: CharArray): List<GitHubRepoSummary>
}

/**
 * HTTPS-only Device Flow and GitHub App installation client.
 *
 * Uses GitHub App Device Flow with NO `client_secret`: GitHub explicitly makes `client_secret`
 * optional when issuing and refreshing user-to-server tokens obtained via Device Flow.
 */
class HttpsGitHubAuthTransport(
    private val oauthBaseUrl: String = GITHUB_OAUTH_BASE,
    private val apiBaseUrl: String = HttpsGitHubTransport.GITHUB_API_BASE,
) : GitHubAuthTransport {

    init {
        require(oauthBaseUrl.startsWith("https://")) { "GitHub auth transport requires HTTPS" }
        require(apiBaseUrl.startsWith("https://")) { "GitHub API transport requires HTTPS" }
    }

    override fun requestDeviceCode(clientId: String): DeviceCodeResponse {
        val cleanId = clientId.trim()
        require(cleanId.isNotEmpty()) {
            CoreText.t("GitHub App Client ID cannot be empty", "GitHub App Client ID 不能为空")
        }
        val body = formEncode("client_id" to cleanId)
        val response = postForm("$oauthBaseUrl/login/device/code", body)
        return parseDeviceCodeResponse(response)
    }

    override fun pollDeviceToken(clientId: String, deviceCode: String): DevicePollResult {
        val cleanId = clientId.trim()
        require(cleanId.isNotEmpty()) {
            CoreText.t("GitHub App Client ID cannot be empty", "GitHub App Client ID 不能为空")
        }
        val body = formEncode(
            "client_id" to cleanId,
            "device_code" to deviceCode,
            "grant_type" to DEVICE_GRANT_TYPE,
        )
        val response = postForm("$oauthBaseUrl/login/oauth/access_token", body)
        return parseDevicePollResponse(response)
    }

    override fun refreshAccessToken(clientId: String, refreshToken: CharArray): GitHubOAuthToken {
        val cleanId = clientId.trim()
        require(cleanId.isNotEmpty()) {
            CoreText.t("GitHub App Client ID cannot be empty", "GitHub App Client ID 不能为空")
        }
        require(refreshToken.isNotEmpty()) {
            CoreText.t("GitHub refresh token is missing", "缺少 GitHub 刷新令牌")
        }
        val refreshString = String(refreshToken)
        val body = formEncode(
            "client_id" to cleanId,
            "grant_type" to "refresh_token",
            "refresh_token" to refreshString,
        )
        val response = postForm("$oauthBaseUrl/login/oauth/access_token", body)
        return parseRefreshTokenResponse(response)
    }

    override fun fetchAuthenticatedUser(token: CharArray): GitHubUserSummary {
        val body = getApiJson("$apiBaseUrl/user", token)
        return parseUserResponse(body)
    }

    override fun fetchAuthorizedRepositories(token: CharArray): List<GitHubRepoSummary> {
        val installationsBody = getApiJson("$apiBaseUrl/user/installations?per_page=100", token)
        val installationIds = parseInstallationIds(installationsBody)
        if (installationIds.isEmpty()) return emptyList()
        val collected = ArrayList<GitHubRepoSummary>()
        for (installationId in installationIds) {
            val reposBody = getApiJson(
                "$apiBaseUrl/user/installations/$installationId/repositories?per_page=100",
                token,
            )
            collected.addAll(parseInstallationRepositories(reposBody))
        }
        return mergeAndSortRepositories(collected)
    }

    private fun postForm(url: String, formBody: String): String {
        val connection = URI.create(url).toURL().openConnection() as? HttpsURLConnection
            ?: throw IOException("Expected HTTPS connection for $url")
        connection.requestMethod = "POST"
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = false
        connection.doOutput = true
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        connection.setRequestProperty("User-Agent", USER_AGENT)
        return try {
            val bytes = formBody.toByteArray(Charsets.UTF_8)
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.use { it.readBytes() }?.toString(Charsets.UTF_8).orEmpty()
            if (code !in 200..299) {
                throw IOException(formatAuthHttpError(code, body))
            }
            body
        } finally {
            connection.disconnect()
        }
    }

    private fun getApiJson(url: String, token: CharArray): String {
        val connection = URI.create(url).toURL().openConnection() as? HttpsURLConnection
            ?: throw IOException("Expected HTTPS connection for $url")
        connection.requestMethod = "GET"
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("X-GitHub-Api-Version", API_VERSION)
        connection.setRequestProperty("User-Agent", USER_AGENT)
        connection.setRequestProperty("Authorization", "Bearer ${String(token)}")
        return try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.use { it.readBytes() }?.toString(Charsets.UTF_8).orEmpty()
            if (code == HTTP_UNAUTHORIZED) {
                throw GitHubUnauthorizedException(
                    CoreText.t(
                        "GitHub rejected the session (401 Unauthorized)",
                        "GitHub 拒绝了当前登录状态（401 Unauthorized）",
                    ),
                )
            }
            if (code !in 200..299) {
                throw IOException(formatAuthHttpError(code, body))
            }
            body
        } finally {
            connection.disconnect()
        }
    }

    private fun formatAuthHttpError(code: Int, body: String): String {
        val obj = runCatching { Json.parse(body) as? Json.Obj }.getOrNull()
        val detail = obj?.string("error_description")
            ?: obj?.string("message")
            ?: obj?.string("error")
        return CoreText.t(
            "GitHub authorization returned HTTP %1\$s%2\$s",
            "GitHub 授权返回了 HTTP %1\$s%2\$s",
            code,
            detail?.let { ": $it" }.orEmpty(),
        )
    }

    private fun formEncode(vararg pairs: Pair<String, String>): String =
        pairs.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }

    companion object {
        const val GITHUB_OAUTH_BASE = "https://github.com"
        const val DEVICE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"
        private const val API_VERSION = "2022-11-28"
        private const val USER_AGENT = "Beanbook-GitHubSync/1.0"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val HTTP_UNAUTHORIZED = 401
        private const val DEFAULT_INTERVAL_SECONDS = 5
        private const val DEFAULT_EXPIRES_IN_SECONDS = 900

        fun parseDeviceCodeResponse(jsonText: String): DeviceCodeResponse {
            val obj = Json.parse(jsonText) as? Json.Obj
                ?: throw IOException(CoreText.t("Invalid device code response from GitHub", "GitHub 返回的设备码响应无效"))
            val error = obj.string("error")
            if (!error.isNullOrBlank()) {
                val desc = obj.string("error_description") ?: error
                throw IOException(CoreText.t("GitHub device login failed: %1\$s", "GitHub 设备登录失败：%1\$s", desc))
            }
            val deviceCode = obj.string("device_code")
                ?: throw IOException(CoreText.t("Missing device_code in GitHub response", "GitHub 响应里缺少 device_code"))
            val userCode = obj.string("user_code")
                ?: throw IOException(CoreText.t("Missing user_code in GitHub response", "GitHub 响应里缺少 user_code"))
            val verificationUri = obj.string("verification_uri")
                ?: "https://github.com/login/device"
            val expiresIn = obj.long("expires_in")?.toInt()?.coerceAtLeast(1) ?: DEFAULT_EXPIRES_IN_SECONDS
            val interval = obj.long("interval")?.toInt()?.coerceAtLeast(1) ?: DEFAULT_INTERVAL_SECONDS
            return DeviceCodeResponse(
                deviceCode = deviceCode,
                userCode = userCode,
                verificationUri = verificationUri,
                expiresInSeconds = expiresIn,
                intervalSeconds = interval,
            )
        }

        fun parseDevicePollResponse(jsonText: String): DevicePollResult {
            val obj = Json.parse(jsonText) as? Json.Obj
                ?: return DevicePollResult.Error(
                    "invalid_response",
                    CoreText.t("Invalid authorization response from GitHub", "GitHub 返回的授权响应无效"),
                )
            val accessToken = obj.string("access_token")
            if (!accessToken.isNullOrBlank()) {
                return DevicePollResult.Authorized(parseTokenObject(obj, accessToken))
            }
            val error = obj.string("error").orEmpty()
            val description = obj.string("error_description").orEmpty().ifBlank { error }
            return when (error) {
                "authorization_pending" -> DevicePollResult.Pending
                "slow_down" -> DevicePollResult.SlowDown(obj.long("interval")?.toInt()?.takeIf { it > 0 })
                "expired_token" -> DevicePollResult.Expired
                "access_denied" -> DevicePollResult.Denied
                else -> DevicePollResult.Error(
                    code = error.ifBlank { "unknown_error" },
                    message = description.ifBlank {
                        CoreText.t("GitHub authorization failed", "GitHub 授权失败")
                    },
                )
            }
        }

        fun parseRefreshTokenResponse(jsonText: String): GitHubOAuthToken {
            val obj = Json.parse(jsonText) as? Json.Obj
                ?: throw IOException(CoreText.t("Invalid token refresh response from GitHub", "GitHub 返回的令牌刷新响应无效"))
            val accessToken = obj.string("access_token")
            if (!accessToken.isNullOrBlank()) {
                return parseTokenObject(obj, accessToken)
            }
            val error = obj.string("error").orEmpty()
            val description = obj.string("error_description").orEmpty().ifBlank { error }
            if (error == "bad_refresh_token" || error == "invalid_grant" || error == "expired_token") {
                throw GitHubUnauthorizedException(
                    CoreText.t(
                        "GitHub session expired, please sign in again (%1\$s)",
                        "GitHub 登录已过期，请重新登录（%1\$s）",
                        description,
                    ),
                )
            }
            throw IOException(
                CoreText.t(
                    "Failed to refresh GitHub session: %1\$s",
                    "刷新 GitHub 登录状态失败：%1\$s",
                    description.ifBlank { "unknown error" },
                ),
            )
        }

        private fun parseTokenObject(obj: Json.Obj, accessToken: String): GitHubOAuthToken {
            val refreshToken = obj.string("refresh_token")?.takeIf { it.isNotBlank() }
            return GitHubOAuthToken(
                accessToken = accessToken.toCharArray(),
                expiresInSeconds = obj.long("expires_in")?.takeIf { it > 0 },
                refreshToken = refreshToken?.toCharArray(),
                refreshTokenExpiresInSeconds = obj.long("refresh_token_expires_in")?.takeIf { it > 0 },
                tokenType = obj.string("token_type").orEmpty().ifBlank { "bearer" },
                scope = obj.string("scope").orEmpty(),
            )
        }

        fun parseUserResponse(jsonText: String): GitHubUserSummary {
            val obj = Json.parse(jsonText) as? Json.Obj
                ?: throw IOException(CoreText.t("Invalid user response from GitHub", "GitHub 返回的用户响应无效"))
            val login = obj.string("login")?.takeIf { it.isNotBlank() }
                ?: throw IOException(CoreText.t("Missing login in GitHub user response", "GitHub 用户响应里缺少 login"))
            val name = obj.string("name")?.takeIf { it.isNotBlank() }
            return GitHubUserSummary(login = login, name = name)
        }

        fun parseInstallationIds(jsonText: String): List<Long> {
            val obj = Json.parse(jsonText) as? Json.Obj
                ?: throw IOException(CoreText.t("Invalid installations response from GitHub", "GitHub 返回的 installations 响应无效"))
            val items = obj.array("installations")
                ?: throw IOException(CoreText.t("Missing installations in GitHub response", "GitHub 响应里缺少 installations"))
            return items.mapNotNull { (it as? Json.Obj)?.long("id") }.distinct()
        }

        fun parseInstallationRepositories(jsonText: String): List<GitHubRepoSummary> {
            val obj = Json.parse(jsonText) as? Json.Obj
                ?: throw IOException(CoreText.t("Invalid repositories response from GitHub", "GitHub 返回的 repositories 响应无效"))
            val items = obj.array("repositories")
                ?: throw IOException(CoreText.t("Missing repositories in GitHub response", "GitHub 响应里缺少 repositories"))
            return items.mapNotNull { item ->
                val repoObj = item as? Json.Obj ?: return@mapNotNull null
                val fullName = repoObj.string("full_name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val defaultBranch = repoObj.string("default_branch")?.takeIf { it.isNotBlank() } ?: "main"
                val isPrivate = (repoObj["private"] as? Json.Bool)?.value ?: false
                GitHubRepoSummary(
                    fullName = fullName,
                    defaultBranch = defaultBranch,
                    isPrivate = isPrivate,
                )
            }
        }

        fun mergeAndSortRepositories(repos: List<GitHubRepoSummary>): List<GitHubRepoSummary> =
            repos.distinctBy { it.fullName.lowercase() }
                .sortedBy { it.fullName.lowercase() }
    }
}

/** High-level wrapper around [GitHubAuthTransport] and built-in public GitHub App constants. */
class GitHubAuthClient(private val transport: GitHubAuthTransport) {
    fun requestDeviceCode(clientId: String = DEFAULT_GITHUB_APP_CLIENT_ID): DeviceCodeResponse =
        transport.requestDeviceCode(effectiveClientId(clientId))

    fun pollDeviceToken(deviceCode: String, clientId: String = DEFAULT_GITHUB_APP_CLIENT_ID): DevicePollResult =
        transport.pollDeviceToken(effectiveClientId(clientId), deviceCode)

    fun refreshAccessToken(refreshToken: CharArray, clientId: String = DEFAULT_GITHUB_APP_CLIENT_ID): GitHubOAuthToken =
        transport.refreshAccessToken(effectiveClientId(clientId), refreshToken)

    fun fetchAuthenticatedUser(token: CharArray): GitHubUserSummary =
        transport.fetchAuthenticatedUser(token)

    fun fetchAuthorizedRepositories(token: CharArray): List<GitHubRepoSummary> =
        transport.fetchAuthorizedRepositories(token)

    companion object {
        /** Public Client ID (not a secret) for the shared `beanbook-ledger-sync` GitHub App. */
        const val DEFAULT_GITHUB_APP_CLIENT_ID = "Iv23liyyRDKi0QUFBMeQ"
        const val DEFAULT_GITHUB_APP_SLUG = "beanbook-ledger-sync"

        fun effectiveClientId(customClientId: String?): String =
            customClientId?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_GITHUB_APP_CLIENT_ID

        fun installAppUrl(slug: String = DEFAULT_GITHUB_APP_SLUG): String =
            "https://github.com/apps/${slug.trim().ifEmpty { DEFAULT_GITHUB_APP_SLUG }}/installations/new"
    }
}
