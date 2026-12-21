package io.github.pintofi.beanbook.core.data.github

import java.io.IOException
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GitHubApiClientParsingTest {

    @Test
    fun `parses recent commits with subject, author, and timestamp`() {
        val json = """
            [
              {
                "sha": "760d0290abcdef1234567890",
                "commit": {
                  "author": { "name": "Da Congming", "date": "2026-12-20T12:02:00Z" },
                  "message": "更新 12 月账单\n\n补充报销明细",
                  "tree": { "sha": "tree-760d029" }
                }
              },
              {
                "sha": "1111111abcdef",
                "commit": {
                  "author": { "name": "Alice", "date": "2026-12-19T08:30:00Z" },
                  "message": "Add budget file",
                  "tree": { "sha": "tree-1111111" }
                }
              }
            ]
        """.trimIndent()

        val commits = HttpsGitHubTransport.parseCommitsJson(json)

        assertEquals(2, commits.size)
        assertEquals("760d0290abcdef1234567890", commits[0].sha)
        assertEquals("更新 12 月账单", commits[0].title)
        assertEquals("Da Congming", commits[0].author)
        assertEquals(Instant.parse("2026-12-20T12:02:00Z").toEpochMilli(), commits[0].committedAtEpochMs)
        assertEquals("tree-760d029", commits[0].treeSha)
        assertEquals("Add budget file", commits[1].title)
        assertEquals("Alice", commits[1].author)
        assertEquals("tree-1111111", commits[1].treeSha)
    }

    @Test
    fun `falls back to login and sha for missing author name or message`() {
        val json = """
            [
              {
                "sha": "abcdef1234567",
                "author": { "login": "octocat" },
                "commit": {
                  "committer": { "date": "2026-12-18T00:00:00Z" },
                  "message": ""
                }
              }
            ]
        """.trimIndent()

        val commits = HttpsGitHubTransport.parseCommitsJson(json)

        assertEquals(1, commits.size)
        assertEquals("octocat", commits[0].author)
        assertEquals("abcdef1", commits[0].title)
        assertTrue(commits[0].committedAtEpochMs > 0L)
        assertEquals("", commits[0].treeSha)
    }

    @Test
    fun `parses the branch head tree sha`() {
        val json = """
            {
              "name": "main",
              "commit": {
                "sha": "commitsha",
                "commit": {
                  "tree": { "sha": "treesha-123" }
                }
              }
            }
        """.trimIndent()

        assertEquals("treesha-123", HttpsGitHubTransport.parseBranchTreeSha(json))
    }

    @Test
    fun `rejects malformed commit and branch responses`() {
        assertFailsWith<IOException> { HttpsGitHubTransport.parseCommitsJson("{}") }
        assertFailsWith<IOException> { HttpsGitHubTransport.parseBranchTreeSha("[]") }
        assertFailsWith<IOException> { HttpsGitHubTransport.parseBranchTreeSha("{}") }
        assertFailsWith<IOException> {
            HttpsGitHubTransport.parseBranchTreeSha("""{"commit":{"sha":"commitsha"}}""")
        }
    }
}