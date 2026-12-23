package io.github.pintofi.beanbook.core.data.github

import io.github.pintofi.beanbook.core.domain.CoreText

import io.github.pintofi.beanbook.core.data.Json
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import javax.net.ssl.HttpsURLConnection

/** Thrown when GitHub rejects the provided credential with HTTP 401. */
class GitHubUnauthorizedException(message: String) : IOException(message)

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

/** One recent commit returned by GitHub's Commits API, newest first. */
data class GitHubCommitSummary(
    val sha: String,
    val title: String,
    val author: String,
    val committedAtEpochMs: Long,
    /**
     * The commit's root tree. This is the kind of sha the sync manifest records, so it -- not
     * [sha] -- is what says whether a commit is already on this device.
     */
    val treeSha: String,
)

/** Transport abstraction over GitHub's Git Data API so sync logic is testable on the JVM. */
interface GitHubTransport {
    fun getTree(owner: String, repo: String, ref: String, recursive: Boolean, token: CharArray?): GitTreeResponse
    fun getBlob(owner: String, repo: String, sha: String, token: CharArray?): ByteArray
    fun getCommits(
        owner: String,
        repo: String,
        ref: String,
        perPage: Int,
        token: CharArray?,
    ): List<GitHubCommitSummary>

    /**
     * The root tree of the branch's head commit -- the same sha [getTree] returns for the branch,
     * and the one the sync manifest records.
     */
    fun getBranchTreeSha(owner: String, repo: String, branch: String, token: CharArray?): String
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

    override fun getCommits(
        owner: String,
        repo: String,
        ref: String,
        perPage: Int,
        token: CharArray?,
    ): List<GitHubCommitSummary> {
        val encodedOwner = encodeSegment(owner)
        val encodedRepo = encodeSegment(repo)
        val encodedRef = encodeSegment(ref)
        val limit = perPage.coerceIn(1, MAX_COMMITS_PER_PAGE)
        val url = "$baseUrl/repos/$encodedOwner/$encodedRepo/commits?sha=$encodedRef&per_page=$limit"
        val body = requestBytes(
            url = url,
            accept = "application/vnd.github+json",
            token = token,
            maxAttempts = STATUS_MAX_ATTEMPTS,
            connectTimeoutMs = STATUS_CONNECT_TIMEOUT_MS,
            readTimeoutMs = STATUS_READ_TIMEOUT_MS,
        ).toString(Charsets.UTF_8)
        return parseCommitsJson(body)
    }

    override fun getBranchTreeSha(owner: String, repo: String, branch: String, token: CharArray?): String {
        val encodedOwner = encodeSegment(owner)
        val encodedRepo = encodeSegment(repo)
        val encodedBranch = encodePathSegments(branch)
        val url = "$baseUrl/repos/$encodedOwner/$encodedRepo/branches/$encodedBranch"
        val body = requestBytes(
            url = url,
            accept = "application/vnd.github+json",
            token = token,
            maxAttempts = STATUS_MAX_ATTEMPTS,
            connectTimeoutMs = STATUS_CONNECT_TIMEOUT_MS,
            readTimeoutMs = STATUS_READ_TIMEOUT_MS,
        ).toString(Charsets.UTF_8)
        return parseBranchTreeSha(body)
    }

    private fun requestBytes(
        url: String,
        accept: String,
        token: CharArray?,
        maxAttempts: Int = MAX_ATTEMPTS,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
    ): ByteArray {
        var lastError: IOException? = null
        for (attempt in 0 until maxAttempts) {
            try {
                return requestBytesOnce(
                    url = url,
                    accept = accept,
                    token = token,
                    forceClose = attempt > 0,
                    connectTimeoutMs = connectTimeoutMs,
                    readTimeoutMs = readTimeoutMs,
                )
            } catch (e: HttpStatusException) {
                if (e.code != HTTP_TOO_MANY_REQUESTS && e.code !in HTTP_SERVER_ERROR_START..HTTP_SERVER_ERROR_END) {
                    throw e
                }
                lastError = e
            } catch (e: IOException) {
                lastError = e
            }
            if (attempt < maxAttempts - 1) {
                try {
                    Thread.sleep(RETRY_DELAYS_MS[attempt.coerceAtMost(RETRY_DELAYS_MS.lastIndex)])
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
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
    ): ByteArray {
        val connection = URI.create(url).toURL().openConnection() as? HttpsURLConnection
            ?: throw IOException("Expected HTTPS connection for $url")
        connection.requestMethod = "GET"
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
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
                val message = formatHttpError(code, bytes)
                if (code == HTTP_UNAUTHORIZED) {
                    throw GitHubUnauthorizedException(message)
                }
                throw HttpStatusException(code, message)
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
            HTTP_UNAUTHORIZED -> CoreText.t(
                "GitHub rejected the token (401 Unauthorized)",
                "GitHub 拒绝了这个令牌（401 Unauthorized）",
            )
            HTTP_FORBIDDEN -> CoreText.t(
                "GitHub access denied or rate-limited (403): %1\$s",
                "GitHub 拒绝访问或已限流（403）：%1\$s",
                message ?: CoreText.t("check token permissions", "请检查令牌权限"),
            )
            HTTP_NOT_FOUND -> CoreText.t(
                "Repository, branch, or file not found on GitHub (404)",
                "在 GitHub 上找不到仓库、分支或文件（404）",
            )
            else -> CoreText.t(
                "GitHub API returned HTTP %1\$s%2\$s",
                "GitHub API 返回了 HTTP %1\$s%2\$s",
                code, message?.let { ": $it" }.orEmpty(),
            )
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
        private const val MAX_COMMITS_PER_PAGE = 100
        private const val STATUS_MAX_ATTEMPTS = 2
        private const val STATUS_CONNECT_TIMEOUT_MS = 8_000
        private const val STATUS_READ_TIMEOUT_MS = 12_000
        private val RETRY_DELAYS_MS = longArrayOf(500L, 1_500L, 3_000L)

        fun parseTreeJson(jsonText: String): GitTreeResponse {
            val obj = Json.parse(jsonText) as? Json.Obj
                ?: throw IOException(CoreText.t("Invalid tree response from GitHub", "GitHub 返回的 tree 响应无效"))
            val sha = obj.string("sha") ?: throw IOException(CoreText.t("Missing tree sha in GitHub response", "GitHub 响应里缺少 tree sha"))
            val truncated = (obj["truncated"] as? Json.Bool)?.value ?: false
            val items = obj.array("tree") ?: throw IOException(CoreText.t("Missing tree entries in GitHub response", "GitHub 响应里缺少 tree 条目"))
            val nodes = items.mapNotNull { item ->
                val nodeObj = item as? Json.Obj ?: return@mapNotNull null
                val path = nodeObj.string("path") ?: return@mapNotNull null
                val type = nodeObj.string("type") ?: return@mapNotNull null
                val nodeSha = nodeObj.string("sha") ?: return@mapNotNull null
                GitTreeNode(path = path, type = type, sha = nodeSha)
            }
            return GitTreeResponse(sha = sha, truncated = truncated, entries = nodes)
        }

        fun parseCommitsJson(jsonText: String): List<GitHubCommitSummary> {
            val items = Json.parse(jsonText) as? Json.Arr
                ?: throw IOException(CoreText.t("Invalid commits response from GitHub", "GitHub 返回的 commits 响应无效"))
            return items.items.mapNotNull { item ->
                val obj = item as? Json.Obj ?: return@mapNotNull null
                val sha = obj.string("sha") ?: return@mapNotNull null
                val commit = obj.obj("commit") ?: return@mapNotNull null
                val message = commit.string("message").orEmpty()
                val title = message.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
                    ?: sha.take(7)
                val authorObj = commit.obj("author")
                val authorName = authorObj?.string("name")?.takeIf { it.isNotBlank() }
                    ?: obj.obj("author")?.string("login")?.takeIf { it.isNotBlank() }
                    ?: obj.obj("committer")?.string("login")?.takeIf { it.isNotBlank() }
                    ?: ""
                val date = authorObj?.string("date") ?: commit.obj("committer")?.string("date")
                val epochMs = date?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
                GitHubCommitSummary(
                    sha = sha,
                    title = title,
                    author = authorName,
                    committedAtEpochMs = epochMs,
                    treeSha = commit.obj("tree")?.string("sha").orEmpty(),
                )
            }
        }

        /**
         * The tree of the branch's head commit.
         *
         * The status card compares this with the tree the manifest recorded, so it has to be the
         * same kind of sha: a head *commit* sha never equals a tree sha, and comparing the two
         * made "up to date" unreachable.
         */
        fun parseBranchTreeSha(jsonText: String): String {
            val obj = Json.parse(jsonText) as? Json.Obj
                ?: throw IOException(CoreText.t("Invalid branch response from GitHub", "GitHub 返回的 branch 响应无效"))
            val treeSha = obj.obj("commit")
                ?.obj("commit")
                ?.obj("tree")
                ?.string("sha")
            return treeSha ?: throw IOException(CoreText.t("Missing tree sha in GitHub branch response", "GitHub 的 branch 响应里缺少 tree sha"))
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
        // Resolve the branch to its head *tree* sha first. When a branch name is passed
        // straight to /git/trees, GitHub echoes the head *commit* sha in the response's
        // top-level "sha" field; that commit sha then never matches the branch endpoint's
        // tree sha, leaving the status card stuck on "behind" and every commit "not synced".
        val branchTreeSha = transport.getBranchTreeSha(owner, repo, branch, token)
        val recursive = transport.getTree(owner, repo, branchTreeSha, recursive = true, token = token)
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
                treeSha = branchTreeSha,
                files = files,
                effectiveConfig = effective,
                usedRepoConfig = repoCfgNode != null,
            )
        }
        val rootTree = transport.getTree(owner, repo, branchTreeSha, recursive = false, token = token)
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
            treeSha = branchTreeSha,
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

    fun fetchRecentCommits(
        owner: String,
        repo: String,
        branch: String,
        token: CharArray?,
        limit: Int = 5,
    ): List<GitHubCommitSummary> = transport.getCommits(owner, repo, branch, limit, token)

    fun fetchBranchTreeSha(owner: String, repo: String, branch: String, token: CharArray?): String =
        transport.getBranchTreeSha(owner, repo, branch, token)
}
