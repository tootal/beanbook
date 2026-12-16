package io.github.pintofi.beanbook.core.data.github

import io.github.pintofi.beanbook.core.data.Json
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/** One entry returned by GitHub's Git Trees API. */
data class GitTreeNode(
    val path: String,
    val type: String,
    val sha: String,
)

/** Parsed response from GitHub's Git Trees API. */
data class GitTreeResponse(
    val sha: String,
    val truncated: Boolean,
    val entries: List<GitTreeNode>,
)

/** Transport abstraction over GitHub's Git Data API so sync logic is testable on the JVM. */
interface GitHubTransport {
    fun getTree(owner: String, repo: String, ref: String, recursive: Boolean, token: CharArray?): GitTreeResponse
    fun getBlob(owner: String, repo: String, sha: String, token: CharArray?): ByteArray
}

/**
 * HTTPS-only client talking exclusively to `https://api.github.com` using the platform's
 * default TLS stack (no custom TrustManager, no hostname bypass).
 */
class HttpsGitHubTransport(
    private val baseUrl: String = GITHUB_API_BASE,
) : GitHubTransport {

    init {
        require(baseUrl.startsWith("https://")) { "GitHub transport requires HTTPS" }
    }

    override fun getTree(
        owner: String,
        repo: String,
        ref: String,
        recursive: Boolean,
        token: CharArray?,
    ): GitTreeResponse {
        val encodedOwner = encodeSegment(owner)
        val encodedRepo = encodeSegment(repo)
        val encodedRef = encodePathSegments(ref)
        val suffix = if (recursive) "?recursive=1" else ""
        val url = "$baseUrl/repos/$encodedOwner/$encodedRepo/git/trees/$encodedRef$suffix"
        val body = requestBytes(url, accept = "application/vnd.github+json", token = token)
            .toString(Charsets.UTF_8)
        return parseTreeJson(body)
    }

    override fun getBlob(owner: String, repo: String, sha: String, token: CharArray?): ByteArray {
        val encodedOwner = encodeSegment(owner)
        val encodedRepo = encodeSegment(repo)
        val encodedSha = encodeSegment(sha)
        val url = "$baseUrl/repos/$encodedOwner/$encodedRepo/git/blobs/$encodedSha"
        return requestBytes(url, accept = "application/vnd.github.raw+json", token = token)
    }

    private fun requestBytes(url: String, accept: String, token: CharArray?): ByteArray {
        var lastError: IOException? = null
        for (attempt in 0 until MAX_ATTEMPTS) {
            try {
                return requestBytesOnce(url, accept, token, forceClose = attempt > 0)
            } catch (e: HttpStatusException) {
                if (e.code != HTTP_TOO_MANY_REQUESTS && e.code !in HTTP_SERVER_ERROR_START..HTTP_SERVER_ERROR_END) {
                    throw e
                }
                lastError = e
            } catch (e: IOException) {
                lastError = e
            }
            if (attempt < MAX_ATTEMPTS - 1) {
                try {
                    Thread.sleep(RETRY_DELAYS_MS[attempt])
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("GitHub request interrupted", interrupted)
                }
            }
        }
        throw lastError ?: IOException("GitHub request failed")
    }

    private fun requestBytesOnce(
        url: String,
        accept: String,
        token: CharArray?,
        forceClose: Boolean,
    ): ByteArray {
        val connection = URI.create(url).toURL().openConnection() as? HttpsURLConnection
            ?: throw IOException("Expected HTTPS connection for $url")
        connection.requestMethod = "GET"
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Accept", accept)
        connection.setRequestProperty("X-GitHub-Api-Version", API_VERSION)
        connection.setRequestProperty("User-Agent", USER_AGENT)
        if (forceClose) {
            connection.setRequestProperty("Connection", "close")
        }
        if (token != null && token.isNotEmpty()) {
            connection.setRequestProperty("Authorization", "Bearer ${String(token)}")
        }
        return try {
            val code = connection.responseCode
            val stream = if (code in HTTP_OK_START until HTTP_OK_END) {
                connection.inputStream
            } else {
                connection.errorStream
            }
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            if (code !in HTTP_OK_START until HTTP_OK_END) {
                throw HttpStatusException(code, formatHttpError(code, bytes))
            }
            bytes
        } finally {
            connection.disconnect()
        }
    }

    private class HttpStatusException(
        val code: Int,
        message: String,
    ) : IOException(message)

    private fun formatHttpError(code: Int, body: ByteArray): String {
        val message = runCatching {
            (Json.parse(body.toString(Charsets.UTF_8)) as? Json.Obj)?.string("message")
        }.getOrNull()
        return when (code) {
            HTTP_UNAUTHORIZED -> "GitHub rejected the token (401 Unauthorized)"
            HTTP_FORBIDDEN -> "GitHub access denied or rate-limited (403): ${message ?: "check token permissions"}"
            HTTP_NOT_FOUND -> "Repository, branch, or file not found on GitHub (404)"
            else -> "GitHub API returned HTTP $code${message?.let { ": $it" }.orEmpty()}"
        }
    }

    private fun encodeSegment(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun encodePathSegments(ref: String): String =
        ref.split('/').joinToString("/") { encodeSegment(it) }

    companion object {
        const val GITHUB_API_BASE = "https://api.github.com"
        private const val API_VERSION = "2022-11-28"
        private const val USER_AGENT = "Beanbook-GitHubSync/1.0"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val HTTP_OK_START = 200
        private const val HTTP_OK_END = 300
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_SERVER_ERROR_START = 500
        private const val HTTP_SERVER_ERROR_END = 599
        private const val MAX_ATTEMPTS = 4
        private val RETRY_DELAYS_MS = longArrayOf(500L, 1_500L, 3_000L)

        fun parseTreeJson(jsonText: String): GitTreeResponse {
            val obj = Json.parse(jsonText) as? Json.Obj
                ?: throw IOException("Invalid tree response from GitHub")
            val sha = obj.string("sha") ?: throw IOException("Missing tree sha in GitHub response")
            val truncated = (obj["truncated"] as? Json.Bool)?.value ?: false
            val items = obj.array("tree") ?: throw IOException("Missing tree entries in GitHub response")
            val nodes = items.mapNotNull { item ->
                val nodeObj = item as? Json.Obj ?: return@mapNotNull null
                val path = nodeObj.string("path") ?: return@mapNotNull null
                val type = nodeObj.string("type") ?: return@mapNotNull null
                val nodeSha = nodeObj.string("sha") ?: return@mapNotNull null
                GitTreeNode(path = path, type = type, sha = nodeSha)
            }
            return GitTreeResponse(sha = sha, truncated = truncated, entries = nodes)
        }
    }
}

/** Result of resolving the remote tree together with optional repo-root `.beanbook-sync.json`. */
data class ResolvedTree(
    val treeSha: String,
    val files: Map<String, String>,
    val effectiveConfig: GitHubSyncConfig,
    val usedRepoConfig: Boolean,
)

/** Walks GitHub trees, falling back to non-recursive pruning when recursive responses truncate. */
class GitHubApiClient(private val transport: GitHubTransport) {

    fun collectFilteredBlobs(
        owner: String,
        repo: String,
        branch: String,
        excludePrefixes: List<String>,
        token: CharArray?,
    ): Pair<String, Map<String, String>> {
        val resolved = resolveTreeWithRepoConfig(
            owner = owner,
            repo = repo,
            branch = branch,
            token = token,
            baseConfig = GitHubSyncConfig(
                repo = "$owner/$repo",
                branch = branch,
                excludePrefixes = excludePrefixes,
            ),
            readRepoConfig = false,
        )
        return resolved.treeSha to resolved.files
    }

    /**
     * Fetches the branch tree and, if [GitHubSyncConfig.REPO_CONFIG_FILE] exists at the root,
     * applies its overrides before filtering blobs so excluded folders come from the repo itself.
     */
    fun resolveTreeWithRepoConfig(
        owner: String,
        repo: String,
        branch: String,
        token: CharArray?,
        baseConfig: GitHubSyncConfig,
        readRepoConfig: Boolean = true,
    ): ResolvedTree {
        val recursive = transport.getTree(owner, repo, branch, recursive = true, token = token)
        if (!recursive.truncated) {
            val repoCfgNode = if (readRepoConfig) {
                recursive.entries.firstOrNull {
                    it.type == "blob" && it.path == GitHubSyncConfig.REPO_CONFIG_FILE
                }
            } else {
                null
            }
            val effective = if (repoCfgNode != null) {
                val parsed = GitHubSyncConfig.parseRepoConfig(
                    transport.getBlob(owner, repo, repoCfgNode.sha, token).toString(Charsets.UTF_8),
                )
                baseConfig.applyRepoConfig(parsed).also { it.validatedOwnerAndRepo() }
            } else {
                baseConfig
            }
            val files = buildMap {
                recursive.entries.forEach { node ->
                    if (node.type == "blob" &&
                        GitHubSyncConfig.shouldIncludePath(node.path, effective.excludePrefixes)
                    ) {
                        put(node.path, node.sha)
                    }
                }
            }
            return ResolvedTree(
                treeSha = recursive.sha,
                files = files,
                effectiveConfig = effective,
                usedRepoConfig = repoCfgNode != null,
            )
        }
        val rootTree = transport.getTree(owner, repo, recursive.sha, recursive = false, token = token)
        val repoCfgNode = if (readRepoConfig) {
            rootTree.entries.firstOrNull {
                it.type == "blob" && it.path == GitHubSyncConfig.REPO_CONFIG_FILE
            }
        } else {
            null
        }
        val effective = if (repoCfgNode != null) {
            val parsed = GitHubSyncConfig.parseRepoConfig(
                transport.getBlob(owner, repo, repoCfgNode.sha, token).toString(Charsets.UTF_8),
            )
            baseConfig.applyRepoConfig(parsed).also { it.validatedOwnerAndRepo() }
        } else {
            baseConfig
        }
        val files = linkedMapOf<String, String>()
        walkTreeEntries(
            owner = owner,
            repo = repo,
            tree = rootTree,
            prefix = "",
            excludePrefixes = effective.excludePrefixes,
            token = token,
            out = files,
        )
        return ResolvedTree(
            treeSha = recursive.sha,
            files = files,
            effectiveConfig = effective,
            usedRepoConfig = repoCfgNode != null,
        )
    }

    private fun walkNonRecursive(
        owner: String,
        repo: String,
        treeRef: String,
        prefix: String,
        excludePrefixes: List<String>,
        token: CharArray?,
        out: MutableMap<String, String>,
    ) {
        val tree = transport.getTree(owner, repo, treeRef, recursive = false, token = token)
        walkTreeEntries(owner, repo, tree, prefix, excludePrefixes, token, out)
    }

    private fun walkTreeEntries(
        owner: String,
        repo: String,
        tree: GitTreeResponse,
        prefix: String,
        excludePrefixes: List<String>,
        token: CharArray?,
        out: MutableMap<String, String>,
    ) {
        for (node in tree.entries) {
            val fullPath = if (prefix.isEmpty()) node.path else "$prefix/${node.path}"
            when (node.type) {
                "blob" -> if (GitHubSyncConfig.shouldIncludePath(fullPath, excludePrefixes)) {
                    out[fullPath] = node.sha
                }
                "tree" -> if (GitHubSyncConfig.shouldTraverseDirectory(fullPath, excludePrefixes)) {
                    walkNonRecursive(owner, repo, node.sha, fullPath, excludePrefixes, token, out)
                }
            }
        }
    }

    fun fetchBlob(owner: String, repo: String, sha: String, token: CharArray?): ByteArray =
        transport.getBlob(owner, repo, sha, token)
}
