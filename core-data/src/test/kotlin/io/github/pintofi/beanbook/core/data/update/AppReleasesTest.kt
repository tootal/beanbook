package io.github.pintofi.beanbook.core.data.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AppReleasesTest {

    private val sha = "e6e589b8195f4c249c91d891b1c149b838d8ddf8125aad686033660b47817778"

    /** One entry of `releases.atom`, with the notes as the feed escapes them. */
    private fun entry(tag: String, title: String, escaped: String): String = """
        <entry>
          <id>tag:github.com,2008:Repository/1495044712/$tag</id>
          <updated>2026-12-21T11:26:52Z</updated>
          <link rel="alternate" type="text/html" href="https://github.com/tootal/beanbook/releases/tag/$tag"/>
          <title>$title</title>
          <content type="html">$escaped</content>
        </entry>
    """.trimIndent()

    private fun feed(vararg entries: String): String = """<?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom" xml:lang="en-US">
        ${entries.joinToString("\n")}
        </feed>
    """.trimIndent()

    /** One file row of `releases/expanded_assets/<tag>`, as GitHub renders it. */
    private fun row(tag: String, name: String, digest: String?): String = """
        <li data-view-component="true" class="Box-row d-flex flex-column flex-md-row">
          <a href="/tootal/beanbook/releases/download/$tag/$name" rel="nofollow" data-turbo="false" class="wb-break-all">
            <span class="text-bold">$name</span>
          </a>
          ${digest?.let { """<span class="Truncate-text">sha256:$it</span>""" }.orEmpty()}
          <span style="white-space: nowrap;">164 MB</span>
        </li>
    """.trimIndent()

    private fun assetList(tag: String, vararg files: Pair<String, String?>): String {
        val source = """
            <li data-view-component="true" class="Box-row d-flex flex-column flex-md-row">
              <a href="/tootal/beanbook/archive/refs/tags/$tag.zip" rel="nofollow" class="wb-break-all">
                <span class="text-bold">Source code</span> (zip)
              </a>
            </li>
        """.trimIndent()
        return files.joinToString("\n") { (name, digest) -> row(tag, name, digest) } + "\n" + source
    }

    @Test
    fun `a newer build is offered from the feed and its asset list`() {
        val tag = "v1.0.11-personal-20261221"
        val name = "beanbook-1.0.11-personal-20261221-arm64-debug-vc121.apk"
        val atom = feed(
            entry(
                tag,
                "Beanbook 1.0.11 · personal 调试包（2026-12-21）",
                "&lt;p&gt;面向个人使用的调试包。&lt;/p&gt;\n&lt;ul&gt;\n&lt;li&gt;应用内更新&lt;/li&gt;\n&lt;li&gt;修复「误报」&lt;/li&gt;\n&lt;/ul&gt;",
            ),
            entry("v1.0.8-personal-20261221", "Beanbook 1.0.8 · personal 调试包（2026-12-21）", "&lt;p&gt;旧&lt;/p&gt;"),
        )
        val lists = mapOf(
            tag to assetList(tag, name to sha),
            "v1.0.8-personal-20261221" to assetList("v1.0.8-personal-20261221", "beanbook-1.0.8-personal-20261221-arm64-debug.apk" to null),
        )

        val offer = AppReleases.offer(atom, 111, "arm64-v8a") { lists[it] }.getOrThrow()

        val release = assertIs<AppOffer.Newer>(offer).release
        assertEquals(tag, release.tag)
        assertEquals(121L, release.versionCode)
        assertEquals("Beanbook 1.0.11 · personal 调试包（2026-12-21）", release.versionName)
        assertEquals(name, release.assetName)
        assertEquals("https://github.com/tootal/beanbook/releases/download/$tag/$name", release.url)
        assertEquals(sha, release.sha256)
        assertEquals("面向个人使用的调试包。\n\n- 应用内更新\n- 修复「误报」", release.notes)
    }

    @Test
    fun `the installed build or anything newer is current rather than unusable`() {
        val tag = "v1.0.11-personal-20261221"
        val atom = feed(entry(tag, "Beanbook 1.0.11", "&lt;p&gt;note&lt;/p&gt;"))
        val list = assetList(tag, "beanbook-1.0.11-personal-20261221-arm64-debug-vc121.apk" to sha)

        assertEquals(AppOffer.Current, AppReleases.offer(atom, 121, "arm64-v8a") { list }.getOrThrow())
        assertEquals(AppOffer.Current, AppReleases.offer(atom, 999, "arm64-v8a") { list }.getOrThrow())
    }

    @Test
    fun `a published release with no build this app can install is unusable`() {
        val tag = "v1.0.8-personal-20261221"
        val atom = feed(entry(tag, "Beanbook 1.0.8", "&lt;p&gt;note&lt;/p&gt;"))
        val list = assetList(tag, "beanbook-1.0.8-personal-20261221-arm64-debug.apk" to null)

        assertEquals(AppOffer.Unusable, AppReleases.offer(atom, 91, "arm64-v8a") { list }.getOrThrow())
    }

    @Test
    fun `a feed with no releases is current, and one whose lists cannot be read is a failure`() {
        assertEquals(AppOffer.Current, AppReleases.offer(feed(), 91, "arm64-v8a") { null }.getOrThrow())

        val atom = feed(entry("v1.0.11-personal-20261221", "Beanbook 1.0.11", "&lt;p&gt;note&lt;/p&gt;"))
        assertTrue(AppReleases.offer(atom, 91, "arm64-v8a") { null }.isFailure)
    }

    @Test
    fun `the build for the device's abi is chosen when a release carries several`() {
        val tag = "v1.0.12-personal-20261221"
        val atom = feed(entry(tag, "Beanbook 1.0.12", ""))
        val list = assetList(
            tag,
            "beanbook-1.0.12-personal-20261221-arm64-debug-vc131.apk" to sha,
            "beanbook-1.0.12-personal-20261221-x86_64-debug-vc132.apk" to sha,
        )

        val arm = assertIs<AppOffer.Newer>(AppReleases.offer(atom, 121, "arm64-v8a") { list }.getOrThrow())
        val x86 = assertIs<AppOffer.Newer>(AppReleases.offer(atom, 121, "x86_64") { list }.getOrThrow())

        assertEquals(131L, arm.release.versionCode)
        assertEquals(132L, x86.release.versionCode)
    }
}