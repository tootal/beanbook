package io.github.pintofi.beanbook.core.data.github

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GitHubAuthClientTest {

    @Test
    fun `parses device code response`() {
        val json = """
            {
              "device_code": "dev-123",
              "user_code": "WDJB-MJHT",
              "verification_uri": "https://github.com/login/device",
              "expires_in": 900,
              "interval": 5
            }
        """.trimIndent()

        val resp = HttpsGitHubAuthTransport.parseDeviceCodeResponse(json)

        assertEquals("dev-123", resp.deviceCode)
        assertEquals("WDJB-MJHT", resp.userCode)
        assertEquals("https://github.com/login/device", resp.verificationUri)
        assertEquals(900, resp.expiresInSeconds)
        assertEquals(5, resp.intervalSeconds)
    }

    @Test
    fun `rejects device code error response`() {
        val json = """{"error":"device_flow_disabled","error_description":"Device flow is disabled"}"""
        val err = assertFailsWith<IOException> {
            HttpsGitHubAuthTransport.parseDeviceCodeResponse(json)
        }
        assertTrue(err.message.orEmpty().contains("Device flow is disabled"))
    }

    @Test
    fun `parses device poll states`() {
        assertIs<DevicePollResult.Pending>(
            HttpsGitHubAuthTransport.parseDevicePollResponse("""{"error":"authorization_pending"}"""),
        )

        val slowDown = assertIs<DevicePollResult.SlowDown>(
            HttpsGitHubAuthTransport.parseDevicePollResponse("""{"error":"slow_down","interval":10}"""),
        )
        assertEquals(10, slowDown.intervalSeconds)

        assertIs<DevicePollResult.Expired>(
            HttpsGitHubAuthTransport.parseDevicePollResponse("""{"error":"expired_token"}"""),
        )

        assertIs<DevicePollResult.Denied>(
            HttpsGitHubAuthTransport.parseDevicePollResponse("""{"error":"access_denied"}"""),
        )

        val error = assertIs<DevicePollResult.Error>(
            HttpsGitHubAuthTransport.parseDevicePollResponse(
                """{"error":"unsupported_grant_type","error_description":"Grant not supported"}""",
            ),
        )
        assertEquals("unsupported_grant_type", error.code)
        assertEquals("Grant not supported", error.message)

        val authorized = assertIs<DevicePollResult.Authorized>(
            HttpsGitHubAuthTransport.parseDevicePollResponse(
                """
                {
                  "access_token": "ghu_access123",
                  "expires_in": 28800,
                  "refresh_token": "ghr_refresh456",
                  "refresh_token_expires_in": 15897600,
                  "token_type": "bearer",
                  "scope": ""
                }
                """.trimIndent(),
            ),
        )
        assertContentEquals("ghu_access123".toCharArray(), authorized.token.accessToken)
        assertEquals(28800L, authorized.token.expiresInSeconds)
        assertContentEquals("ghr_refresh456".toCharArray(), authorized.token.refreshToken)
        assertEquals(15897600L, authorized.token.refreshTokenExpiresInSeconds)
    }

    @Test
    fun `parses refresh token response and maps expired refresh token to unauthorized`() {
        val refreshed = HttpsGitHubAuthTransport.parseRefreshTokenResponse(
            """
            {
              "access_token": "ghu_new",
              "expires_in": 28800,
              "refresh_token": "ghr_new",
              "refresh_token_expires_in": 15897600
            }
            """.trimIndent(),
        )
        assertContentEquals("ghu_new".toCharArray(), refreshed.accessToken)
        assertContentEquals("ghr_new".toCharArray(), refreshed.refreshToken)

        assertFailsWith<GitHubUnauthorizedException> {
            HttpsGitHubAuthTransport.parseRefreshTokenResponse(
                """{"error":"bad_refresh_token","error_description":"The refresh token passed is incorrect or expired."}""",
            )
        }
    }

    @Test
    fun `parses user, installations, and merges and sorts repositories`() {
        val user = HttpsGitHubAuthTransport.parseUserResponse("""{"login":"tootal","name":"Tootal"}""")
        assertEquals("tootal", user.login)
        assertEquals("Tootal", user.name)

        val userNoName = HttpsGitHubAuthTransport.parseUserResponse("""{"login":"alice","name":""}""")
        assertNull(userNoName.name)

        val ids = HttpsGitHubAuthTransport.parseInstallationIds(
            """{"total_count":2,"installations":[{"id":196614145},{"id":200},{"id":196614145}]}""",
        )
        assertEquals(listOf(196614145L, 200L), ids)

        val reposA = HttpsGitHubAuthTransport.parseInstallationRepositories(
            """
            {
              "repositories": [
                {"full_name":"tootal/ledger","default_branch":"main","private":true},
                {"full_name":"Alpha/budget","default_branch":"master","private":false}
              ]
            }
            """.trimIndent(),
        )
        val reposB = HttpsGitHubAuthTransport.parseInstallationRepositories(
            """
            {
              "repositories": [
                {"full_name":"TOOTAL/LEDGER","default_branch":"main","private":true},
                {"full_name":"beta/finances","default_branch":"main","private":true}
              ]
            }
            """.trimIndent(),
        )
        val merged = HttpsGitHubAuthTransport.mergeAndSortRepositories(reposA + reposB)
        assertEquals(listOf("Alpha/budget", "beta/finances", "tootal/ledger"), merged.map { it.fullName })
        assertEquals(false, merged[0].isPrivate)
        assertEquals("master", merged[0].defaultBranch)
        assertEquals(true, merged[2].isPrivate)
    }

    @Test
    fun `client falls back to built-in app constants when custom client id is blank`() {
        assertEquals(GitHubAuthClient.DEFAULT_GITHUB_APP_CLIENT_ID, GitHubAuthClient.effectiveClientId("  "))
        assertEquals("Iv_custom", GitHubAuthClient.effectiveClientId(" Iv_custom "))
        assertEquals(
            "https://github.com/apps/beanbook-ledger-sync/installations/new",
            GitHubAuthClient.installAppUrl(),
        )
    }
}
