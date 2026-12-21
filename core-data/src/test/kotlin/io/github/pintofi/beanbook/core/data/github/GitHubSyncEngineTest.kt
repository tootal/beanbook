package io.github.pintofi.beanbook.core.data.github

import io.github.pintofi.beanbook.core.data.ProjectWorkspace
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class GitHubSyncEngineTest {

    private class FakeTransport(
        var trees: Map<String, GitTreeResponse>,
        var blobs: Map<String, ByteArray>,
        var onGetBlob: (String) -> Unit = {},
    ) : GitHubTransport {
        val fetchedBlobs: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val treeRefs: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun getTree(
            owner: String,
            repo: String,
            ref: String,
            recursive: Boolean,
            token: CharArray?,
        ): GitTreeResponse {
            treeRefs.add(ref)
            return trees[ref] ?: trees.values.firstOrNull { it.sha == ref } ?: error("missing tree for ref=$ref")
        }

        override fun getBlob(owner: String, repo: String, sha: String, token: CharArray?): ByteArray {
            fetchedBlobs.add(sha)
            onGetBlob(sha)
            return blobs[sha] ?: error("missing blob sha=$sha")
        }

        override fun getCommits(
            owner: String,
            repo: String,
            ref: String,
            perPage: Int,
            token: CharArray?,
        ): List<GitHubCommitSummary> = emptyList()

        override fun getBranchTreeSha(owner: String, repo: String, branch: String, token: CharArray?): String =
            trees[branch]?.sha ?: error("missing branch=$branch")
    }

    @Test fun `shouldIncludePath filters unsafe paths, git internals, and excluded prefixes`() {
        val excludes = listOf("documents/", "archive", "tests", "scripts", "!scripts/prices.bean")
        assertTrue(GitHubSyncConfig.shouldIncludePath("index.bean", excludes))
        assertTrue(GitHubSyncConfig.shouldIncludePath("accounts/cash.bean", excludes))
        assertTrue(GitHubSyncConfig.shouldIncludePath("documents_meta.txt", excludes))
        assertTrue(GitHubSyncConfig.shouldIncludePath("scripts/prices.bean", excludes))
        assertTrue(GitHubSyncConfig.shouldTraverseDirectory("scripts", excludes))
        assertFalse(GitHubSyncConfig.shouldIncludePath("scripts/helper.py", excludes))
        assertFalse(GitHubSyncConfig.shouldIncludePath("documents/bank/statement.pdf", excludes))
        assertFalse(GitHubSyncConfig.shouldTraverseDirectory("documents", excludes))
        assertFalse(GitHubSyncConfig.shouldIncludePath("archive/old.bean", excludes))
        assertFalse(GitHubSyncConfig.shouldIncludePath(".git/config", excludes))
        assertFalse(GitHubSyncConfig.shouldIncludePath("../secret.txt", excludes))
        assertFalse(GitHubSyncConfig.shouldIncludePath("/etc/passwd", excludes))
    }

    @Test fun `buildFilteredEntry comments out matching include and plugin directives`() {
        val source = """
            option "title" "Example"
            plugin "fava.plugins.link_documents"
            plugin "beancount.plugins.auto_accounts" "config"
            include "./accounts/index.bean"
            include "./documents/index.bean"
            include "./years/index.bean"
        """.trimIndent() + "\n"

        val rewritten = GitHubSyncConfig.buildFilteredEntry(
            originalText = source,
            skipIncludes = listOf("documents/index.bean"),
            skipPlugins = listOf("fava.plugins.link_documents"),
        )
        assertTrue(rewritten.contains("""; [github-sync skipped] plugin "fava.plugins.link_documents""""))
        assertTrue(rewritten.contains("""plugin "beancount.plugins.auto_accounts" "config""""))
        assertTrue(rewritten.contains("""include "./accounts/index.bean""""))
        assertTrue(rewritten.contains("""; [github-sync skipped] include "./documents/index.bean""""))
        assertTrue(rewritten.contains("""include "./years/index.bean""""))
    }

    @Test fun `incremental sync downloads only changed blobs, deletes removed files, and writes filtered entry`() =
        runBlocking {
            val root = Files.createTempDirectory("gh-sync-test").toFile()
            try {
                val workspace = ProjectWorkspace(root.resolve("app-files"))
                val stateDir = root.resolve("state")

                val indexV1 = """
                    option "title" "Test"
                    include "./accounts/cash.bean"
                    include "./documents/index.bean"
                """.trimIndent() + "\n"

                val transport = FakeTransport(
                    trees = mapOf(
                        "main" to GitTreeResponse(
                            sha = "tree-v1",
                            truncated = false,
                            entries = listOf(
                                GitTreeNode("index.bean", "blob", "sha-index-1"),
                                GitTreeNode("accounts/cash.bean", "blob", "sha-cash-1"),
                                GitTreeNode("years/2026.bean", "blob", "sha-2026-1"),
                                GitTreeNode("documents/big.pdf", "blob", "sha-big-pdf"),
                            ),
                        ),
                    ),
                    blobs = mapOf(
                        "sha-index-1" to indexV1.toByteArray(),
                        "sha-cash-1" to "2026-01-01 open Assets:Cash CNY\n".toByteArray(),
                        "sha-2026-1" to "2026-01-02 * \"Coffee\" \"\"\n".toByteArray(),
                        "sha-big-pdf" to byteArrayOf(1, 2, 3),
                    ),
                )

                val engine = GitHubSyncEngine(GitHubApiClient(transport))
                val config = GitHubSyncConfig(
                    repo = "example/private-ledger",
                    branch = "main",
                    projectId = "github-ledger",
                    rootFile = "index.bean",
                    excludePrefixes = listOf("documents"),
                    skipIncludes = listOf("documents/index.bean"),
                )

                val first = engine.sync(config, "tok".toCharArray(), workspace, stateDir)
                assertEquals("tree-v1", first.treeSha)
                assertEquals(listOf("tree-v1"), transport.treeRefs)
                assertEquals(3, first.downloadedCount)
                assertEquals(0, first.skippedCount)
                assertEquals(0, first.deletedCount)
                assertFalse("sha-big-pdf" in transport.fetchedBlobs)

                val projectDir = workspace.projectDir("github-ledger")
                assertFalse(projectDir.resolve("documents/big.pdf").exists())
                assertTrue(projectDir.resolve("years/2026.bean").isFile)
                assertEquals(".beanbook-entry.bean", workspace.rootPath("github-ledger"))
                assertTrue(workspace.mainFile("github-ledger").readText().contains("; [github-sync skipped]"))

                // Second sync: only accounts/cash.bean changed; years/2026.bean was removed.
                transport.fetchedBlobs.clear()
                transport.trees = mapOf(
                    "main" to GitTreeResponse(
                        sha = "tree-v2",
                        truncated = false,
                        entries = listOf(
                            GitTreeNode("index.bean", "blob", "sha-index-1"),
                            GitTreeNode("accounts/cash.bean", "blob", "sha-cash-2"),
                        ),
                    ),
                )
                transport.blobs = transport.blobs + ("sha-cash-2" to "2026-01-01 open Assets:Cash USD\n".toByteArray())

                val second = engine.sync(config, "tok".toCharArray(), workspace, stateDir)
                assertEquals("tree-v2", second.treeSha)
                assertEquals(listOf("tree-v1", "tree-v2"), transport.treeRefs)
                assertEquals(1, second.downloadedCount)
                assertEquals(1, second.skippedCount)
                assertEquals(1, second.deletedCount)
                assertEquals(listOf("sha-cash-2"), transport.fetchedBlobs)
                assertFalse(projectDir.resolve("years/2026.bean").exists())
                assertFalse(projectDir.resolve("years").exists())
            } finally {
                root.deleteRecursively()
            }
        }

    @Test fun `mid-sync failure checkpoints completed blobs so retry resumes without re-downloading`() =
        runBlocking {
            val root = Files.createTempDirectory("gh-sync-resume").toFile()
            try {
                val workspace = ProjectWorkspace(root.resolve("app-files"))
                val stateDir = root.resolve("state")
                val twoWritten = CountDownLatch(2)

                val transport = FakeTransport(
                    trees = mapOf(
                        "main" to GitTreeResponse(
                            sha = "tree-v1",
                            truncated = false,
                            entries = listOf(
                                GitTreeNode("index.bean", "blob", "sha-index"),
                                GitTreeNode("accounts/cash.bean", "blob", "sha-cash"),
                                GitTreeNode("years/2026.bean", "blob", "sha-2026"),
                            ),
                        ),
                    ),
                    blobs = mapOf(
                        "sha-index" to "include \"./accounts/cash.bean\"\n".toByteArray(),
                        "sha-cash" to "2026-01-01 open Assets:Cash CNY\n".toByteArray(),
                        "sha-2026" to "2026-01-02 * \"Lunch\" \"\"\n".toByteArray(),
                    ),
                    onGetBlob = { sha ->
                        if (sha == "sha-2026") {
                            assertTrue(twoWritten.await(5, TimeUnit.SECONDS))
                            throw IOException("unexpected end of stream")
                        }
                    },
                )

                val engine = GitHubSyncEngine(GitHubApiClient(transport))
                val config = GitHubSyncConfig(
                    repo = "example/private-ledger",
                    branch = "main",
                    projectId = "github-ledger",
                    rootFile = "index.bean",
                )

                assertFailsWith<IOException> {
                    engine.sync(config, "tok".toCharArray(), workspace, stateDir) { progress ->
                        if (progress.completed > 0) {
                            twoWritten.countDown()
                        }
                    }
                }

                val checkpoint = assertNotNull(
                    GitHubSyncManifest.read(GitHubSyncManifest.fileFor(stateDir, "github-ledger")),
                )
                assertEquals(
                    mapOf(
                        "index.bean" to "sha-index",
                        "accounts/cash.bean" to "sha-cash",
                    ),
                    checkpoint.files,
                )

                transport.fetchedBlobs.clear()
                transport.onGetBlob = {}
                val resumed = engine.sync(config, "tok".toCharArray(), workspace, stateDir)
                assertEquals("tree-v1", resumed.treeSha)
                assertEquals(1, resumed.downloadedCount)
                assertEquals(2, resumed.skippedCount)
                assertEquals(listOf("sha-2026"), transport.fetchedBlobs)
            } finally {
                root.deleteRecursively()
            }
        }

    @Test fun `repo root config overrides local filters, allowlists, plugins, and python dirs`() =
        runBlocking {
            val root = Files.createTempDirectory("gh-sync-repocfg").toFile()
            try {
                val workspace = ProjectWorkspace(root.resolve("app-files"))
                val stateDir = root.resolve("state")

                val repoConfigJson = """
                    {
                      "rootFile": "main.bean",
                      "excludePrefixes": ["documents", "scripts", "!scripts/prices.bean"],
                      "skipIncludes": ["documents/index.bean"],
                      "skipPlugins": ["fava.plugins.link_documents"],
                      "pythonDirs": ["vendor/custom-ext"]
                    }
                """.trimIndent()
                val mainBean = """
                    plugin "fava.plugins.link_documents"
                    include "./documents/index.bean"
                    include "./scripts/prices.bean"
                """.trimIndent() + "\n"

                val transport = FakeTransport(
                    trees = mapOf(
                        "main" to GitTreeResponse(
                            sha = "tree-cfg",
                            truncated = false,
                            entries = listOf(
                                GitTreeNode(".beanbook-sync.json", "blob", "sha-cfg"),
                                GitTreeNode("main.bean", "blob", "sha-main"),
                                GitTreeNode("scripts/prices.bean", "blob", "sha-prices"),
                                GitTreeNode("scripts/helper.py", "blob", "sha-helper"),
                                GitTreeNode("documents/big.pdf", "blob", "sha-pdf"),
                                GitTreeNode("vendor/custom-ext/ext.py", "blob", "sha-ext"),
                            ),
                        ),
                    ),
                    blobs = mapOf(
                        "sha-cfg" to repoConfigJson.toByteArray(),
                        "sha-main" to mainBean.toByteArray(),
                        "sha-prices" to "2026-01-01 price ABC 1 USD\n".toByteArray(),
                        "sha-helper" to "print('ignore')\n".toByteArray(),
                        "sha-pdf" to byteArrayOf(1, 2, 3),
                        "sha-ext" to "# extension\n".toByteArray(),
                    ),
                )

                val engine = GitHubSyncEngine(GitHubApiClient(transport))
                val minimalLocal = GitHubSyncConfig(
                    repo = "example/private-ledger",
                    branch = "main",
                    projectId = "github-ledger",
                )

                val result = engine.sync(minimalLocal, "tok".toCharArray(), workspace, stateDir)
                assertTrue(result.usedRepoConfig)
                assertEquals("main.bean", result.effectiveConfig.rootFile)
                assertEquals(listOf("vendor/custom-ext"), result.effectiveConfig.pythonDirs)
                assertFalse("sha-pdf" in transport.fetchedBlobs)
                assertFalse("sha-helper" in transport.fetchedBlobs)

                val projectDir = workspace.projectDir("github-ledger")
                assertTrue(projectDir.resolve("scripts/prices.bean").isFile)
                assertTrue(projectDir.resolve("vendor/custom-ext/ext.py").isFile)
                assertFalse(projectDir.resolve("scripts/helper.py").exists())
                val entryText = workspace.mainFile("github-ledger").readText()
                assertTrue(entryText.contains("""; [github-sync skipped] plugin "fava.plugins.link_documents""""))
                assertTrue(entryText.contains("""; [github-sync skipped] include "./documents/index.bean""""))
            } finally {
                root.deleteRecursively()
            }
        }
}
