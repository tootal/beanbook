package io.github.pintofi.beanbook.core.data.github

import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubSyncConfigTest {

    @Test
    fun `repository config parses requiredPlugins`() {
        val config = GitHubSyncConfig.parseRepoConfig(
            """{"rootFile":"index.bean","requiredPlugins":[" fava-dashboards ","fava_invest",""]}""",
        )
        assertEquals(listOf("fava-dashboards", "fava_invest"), config.requiredPlugins)
    }

    @Test
    fun `requiredPlugins can be omitted`() {
        val config = GitHubSyncConfig.parseRepoConfig("""{"rootFile":"index.bean"}""")
        assertEquals(null, config.requiredPlugins)
    }

    @Test
    fun `applying repository config keeps locally saved requiredPlugins when omitted`() {
        val local = GitHubSyncConfig(repo = "owner/ledger", requiredPlugins = listOf("fava-dashboards"))
        val applied = local.applyRepoConfig(GitHubSyncConfig.parseRepoConfig("""{"rootFile":"main.bean"}"""))
        assertEquals(listOf("fava-dashboards"), applied.requiredPlugins)
        assertEquals("main.bean", applied.rootFile)
    }

    @Test
    fun `applying repository config replaces requiredPlugins when declared`() {
        val local = GitHubSyncConfig(repo = "owner/ledger", requiredPlugins = listOf("old-plugin"))
        val applied = local.applyRepoConfig(
            GitHubSyncConfig.parseRepoConfig("""{"requiredPlugins":["fava-dashboards"]}"""),
        )
        assertEquals(listOf("fava-dashboards"), applied.requiredPlugins)
    }
}