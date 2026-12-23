package io.github.pintofi.beanbook.core.data.github

import io.github.pintofi.beanbook.core.domain.CoreText

import io.github.pintofi.beanbook.core.data.Json
import io.github.pintofi.beanbook.core.data.ProjectWorkspace

/** Optional filtering & extension overrides stored inside the ledger repository's `.beanbook-sync.json`. */
data class RepoSyncConfig(
    val rootFile: String? = null,
    val excludePrefixes: List<String>? = null,
    val skipIncludes: List<String>? = null,
    val skipPlugins: List<String>? = null,
    val pythonDirs: List<String>? = null,
    /** Catalogue ids or Python module names a synced ledger needs, such as `fava-dashboards`. */
    val requiredPlugins: List<String>? = null,
)

/** Configuration for incremental one-way sync from a GitHub repository into app-private storage. */
data class GitHubSyncConfig(
    val repo: String,
    val branch: String = "main",
    val projectId: String = DEFAULT_PROJECT_ID,
    val rootFile: String = DEFAULT_ROOT_FILE,
    val excludePrefixes: List<String> = emptyList(),
    val skipIncludes: List<String> = emptyList(),
    val skipPlugins: List<String> = emptyList(),
    val pythonDirs: List<String> = emptyList(),
    /**
     * Plugins the synced ledger depends on, declared in the repository's `.beanbook-sync.json`.
     * Each token is a catalogue id (`fava-dashboards`) or a Python module name (`fava_dashboards`).
     */
    val requiredPlugins: List<String> = emptyList(),
    /** Optional custom GitHub App Client ID for Device Flow sign-in; empty uses the built-in app. */
    val customClientId: String = "",
) {
    /** Validates fields and returns `(owner, repoName)` or throws [IllegalArgumentException]. */
    fun validatedOwnerAndRepo(): Pair<String, String> {
        val trimmed = repo.trim()
        require(REPO_REGEX.matches(trimmed)) {
            CoreText.t("Repository must be in owner/repo format", "仓库必须写成 owner/repo 的格式")
        }
        val parts = trimmed.split('/')
        require(parts.size == 2 && parts[0] !in RESERVED_SEGMENTS && parts[1] !in RESERVED_SEGMENTS) {
            CoreText.t("Invalid repository name", "仓库名称无效")
        }
        val cleanBranch = branch.trim()
        require(cleanBranch.isNotEmpty() && !cleanBranch.any { it.isWhitespace() } && ".." !in cleanBranch) {
            CoreText.t("Branch must not be empty or contain spaces or '..'", "分支不能为空，也不能包含空格或 '..'")
        }
        require(ProjectWorkspace.validRoot(rootFile.trim()) != null) {
            CoreText.t("Root file must be a relative path inside the project", "根文件必须是项目内的相对路径")
        }
        require(pythonDirs.all { ProjectWorkspace.validRoot(it.trim()) != null }) {
            CoreText.t("Python extension directories must be relative paths inside the project", "Python 扩展目录必须是项目内的相对路径")
        }
        val cleanId = projectId.trim()
        require(
            cleanId.isNotEmpty() &&
                cleanId.length <= MAX_PROJECT_ID_LENGTH &&
                cleanId !in RESERVED_SEGMENTS &&
                !cleanId.startsWith('.') &&
                '/' !in cleanId &&
                '\\' !in cleanId &&
                '\u0000' !in cleanId,
        ) {
            CoreText.t("Project ID must be a valid folder name", "项目 ID 必须是有效的文件夹名称")
        }
        return parts[0] to parts[1]
    }

    /** Returns a copy with any non-null fields from [repoConfig] overriding local device settings. */
    fun applyRepoConfig(repoConfig: RepoSyncConfig?): GitHubSyncConfig {
        if (repoConfig == null) return this
        return copy(
            rootFile = repoConfig.rootFile?.trim()?.takeIf { it.isNotEmpty() } ?: rootFile,
            excludePrefixes = repoConfig.excludePrefixes ?: excludePrefixes,
            skipIncludes = repoConfig.skipIncludes ?: skipIncludes,
            skipPlugins = repoConfig.skipPlugins ?: skipPlugins,
            pythonDirs = repoConfig.pythonDirs ?: pythonDirs,
            requiredPlugins = repoConfig.requiredPlugins ?: requiredPlugins,
        )
    }

    companion object {
        const val DEFAULT_PROJECT_ID = "github-ledger"
        const val DEFAULT_ROOT_FILE = "index.bean"
        const val FILTERED_ENTRY_FILE = ".beanbook-entry.bean"
        const val REPO_CONFIG_FILE = ".beanbook-sync.json"
        private const val MAX_PROJECT_ID_LENGTH = 64
        private val RESERVED_SEGMENTS = setOf(".", "..")
        private val REPO_REGEX = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")

        /** Parses [REPO_CONFIG_FILE] JSON, allowing any subset of optional keys to be omitted. */
        fun parseRepoConfig(jsonText: String): RepoSyncConfig {
            val obj = Json.parse(jsonText) as? Json.Obj
                ?: throw IllegalArgumentException(CoreText.t("Invalid %1\$s: expected a JSON object", "%1\$s 无效：应为一个 JSON 对象", REPO_CONFIG_FILE))

            fun optionalString(key: String): String? {
                val raw = obj[key]
                if (raw == null || raw is Json.Null) return null
                val str = raw as? Json.Str
                    ?: throw IllegalArgumentException(CoreText.t("Invalid %1\$s: '%2\$s' must be a string", "%1\$s 无效：'%2\$s' 必须是字符串", REPO_CONFIG_FILE, key))
                return str.value
            }

            fun optionalStringList(key: String): List<String>? {
                val raw = obj[key]
                if (raw == null || raw is Json.Null) return null
                val arr = raw as? Json.Arr
                    ?: throw IllegalArgumentException(CoreText.t("Invalid %1\$s: '%2\$s' must be an array of strings", "%1\$s 无效：'%2\$s' 必须是字符串数组", REPO_CONFIG_FILE, key))
                return arr.items.map { item ->
                    val str = item as? Json.Str
                        ?: throw IllegalArgumentException(CoreText.t("Invalid %1\$s: '%2\$s' must contain strings", "%1\$s 无效：'%2\$s' 必须只包含字符串", REPO_CONFIG_FILE, key))
                    str.value.trim()
                }.filter { it.isNotEmpty() }
            }

            return RepoSyncConfig(
                rootFile = optionalString("rootFile"),
                excludePrefixes = optionalStringList("excludePrefixes"),
                skipIncludes = optionalStringList("skipIncludes"),
                skipPlugins = optionalStringList("skipPlugins"),
                pythonDirs = optionalStringList("pythonDirs"),
                requiredPlugins = optionalStringList("requiredPlugins"),
            )
        }

        /** Splits comma- or newline-separated user input into trimmed non-empty tokens. */
        fun parseList(raw: String): List<String> =
            raw.split(',', '\n', '\r')
                .map { it.trim() }
                .filter { it.isNotEmpty() }

        /**
         * Checks whether a repository relative path is safe and not excluded by [excludePrefixes].
         *
         * Entries beginning with `!` act as allowlist overrides for paths inside an excluded prefix.
         */
        fun shouldIncludePath(path: String, excludePrefixes: List<String>): Boolean {
            if (!isSafeRelativePath(path)) return false
            if (path == ".git" || path.startsWith(".git/")) return false
            val (excludes, includes) = partitionPrefixes(excludePrefixes)
            if (includes.any { matchesPrefix(path, it) }) return true
            return excludes.none { matchesPrefix(path, it) }
        }

        /**
         * Checks whether a repository directory [path] should be descended into during tree walks.
         *
         * Unlike [shouldIncludePath], an excluded directory is still traversed when a `!` override
         * targets a file or subdirectory beneath it.
         */
        fun shouldTraverseDirectory(path: String, excludePrefixes: List<String>): Boolean {
            if (shouldIncludePath(path, excludePrefixes)) return true
            if (!isSafeRelativePath(path) || path == ".git" || path.startsWith(".git/")) return false
            val (_, includes) = partitionPrefixes(excludePrefixes)
            return includes.any { it.startsWith("$path/") }
        }

        private fun partitionPrefixes(rawPrefixes: List<String>): Pair<List<String>, List<String>> {
            val excludes = ArrayList<String>()
            val includes = ArrayList<String>()
            for (raw in rawPrefixes) {
                val trimmed = raw.trim()
                if (trimmed.startsWith('!')) {
                    val clean = trimmed.drop(1).trim().trim('/')
                    if (clean.isNotEmpty()) includes.add(clean)
                } else {
                    val clean = trimmed.trim('/')
                    if (clean.isNotEmpty()) excludes.add(clean)
                }
            }
            return excludes to includes
        }

        private fun matchesPrefix(path: String, prefix: String): Boolean =
            path == prefix || path.startsWith("$prefix/")

        /** Checks whether [path] is a normalized safe relative path without traversal or control chars. */
        fun isSafeRelativePath(path: String): Boolean {
            if (path.isEmpty() || path.startsWith('/') || '\\' in path || '\u0000' in path) return false
            val segments = path.split('/')
            return segments.none { it.isEmpty() || it == "." || it == ".." }
        }

        /**
         * Comments out `include "..."` lines whose target matches any entry in [skipIncludes]
         * and `plugin "..."` lines whose module name matches any entry in [skipPlugins],
         * preserving `\n` line endings for the generated mobile entry file.
         */
        fun buildFilteredEntry(
            originalText: String,
            skipIncludes: List<String>,
            skipPlugins: List<String> = emptyList(),
        ): String {
            val includePatterns = skipIncludes.map { it.trim() }.filter { it.isNotEmpty() }
            val pluginPatterns = skipPlugins.map { it.trim() }.filter { it.isNotEmpty() }
            if (includePatterns.isEmpty() && pluginPatterns.isEmpty()) return originalText
            val lines = originalText.replace("\r\n", "\n").split('\n')
            val out = lines.map { line ->
                val includeMatch = INCLUDE_LINE.matchEntire(line)
                val pluginMatch = if (includeMatch == null) PLUGIN_LINE.matchEntire(line) else null
                when {
                    includeMatch != null &&
                        includePatterns.any { pattern -> matchesInclude(includeMatch.groupValues[1], pattern) } ->
                        "; [github-sync skipped] $line"
                    pluginMatch != null &&
                        pluginPatterns.any { pattern -> pluginMatch.groupValues[1].trim() == pattern } ->
                        "; [github-sync skipped] $line"
                    else -> line
                }
            }
            return out.joinToString("\n")
        }

        private fun matchesInclude(target: String, pattern: String): Boolean {
            val cleanTarget = target.trim().removePrefix("./")
            val cleanPattern = pattern.trim().removePrefix("./")
            if (cleanTarget == cleanPattern) return true
            val prefix = cleanPattern.trimEnd('/')
            return cleanTarget.startsWith("$prefix/")
        }

        private val INCLUDE_LINE = Regex("""^\s*include\s+"([^"]+)"(?:\s*;.*)?\s*$""")
        private val PLUGIN_LINE = Regex("""^\s*plugin\s+"([^"]+)"(?:\s+"[^"]*")?(?:\s*;.*)?\s*$""")
    }
}
