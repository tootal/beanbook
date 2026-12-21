package io.github.pintofi.beanbook.core.data.update

import io.github.pintofi.beanbook.core.domain.CoreText

/**
 * A newer build of the app itself, as a release of the repository it is published from.
 *
 * [versionCode] is read from the build's own file name — `…-vc92-….apk` — or, failing that,
 * from the release's tag. That number is the one Android orders builds by, and it is the only
 * field that cannot drift: a tag is a name, and a name can say anything. A release that says
 * which build it is nowhere is not installable by this app and is skipped rather than guessed
 * at.
 */
data class AppRelease(
    val tag: String,
    /** Android `versionCode` of the offered build. */
    val versionCode: Long,
    /** Human-readable name, for the screen. */
    val versionName: String,
    /** The asset's own file name, as published. */
    val assetName: String,
    /** Where the build is. Always https, always on GitHub. */
    val url: String,
    /** The asset's size in bytes, or 0 when the answer did not say. */
    val size: Long,
    /** Lowercase hex SHA-256 GitHub published for the asset, or null when it published none. */
    val sha256: String?,
    /** What changed, as the release wrote it. */
    val notes: String,
)

/** What a repository's releases say about a newer build. */
sealed interface AppOffer {
    /** Nothing newer than the installed build — or no releases at all. */
    data object Current : AppOffer

    data class Newer(val release: AppRelease) : AppOffer

    /**
     * Releases exist, but none of them carries a build this app can install.
     *
     * This is not the same answer as [Current] and must never be shown as one: it means a build
     * was published and the app cannot tell which one, which is a publishing mistake rather than
     * a version the user already has.
     */
    data object Unusable : AppOffer
}

/**
 * Reads what GitHub's release pages say about a repository's releases.
 *
 * Two pages, in order, and neither one is the API:
 *
 * - `releases.atom` — the feed of published releases: tag, title and rendered notes for each.
 * - `releases/expanded_assets/<tag>` — the file list of one release: asset name, download
 *   address and the SHA-256 GitHub computed for it.
 *
 * The API (`api.github.com`) would answer both in one request, but its anonymous quota is
 * sixty an hour per address — and on a shared home or mobile address that is somebody else's
 * sixty. These two pages carry no such quota, and the download address was never on the API
 * to begin with. The asset list states sizes only as a rounded label ("164 MB"), so
 * [AppRelease.size] is left at 0 here; whoever downloads asks the asset itself for the exact
 * length.
 *
 * Pure: the network is the caller's, so the rules — which release counts, what is newer, what is
 * refused — are tested with recorded answers.
 */
object AppReleases {

    /** `vc` and a build number standing alone: bounded by a dash, a dot, an underscore or the end. */
    private val VERSION_CODE = Regex("""(?<![0-9A-Za-z])vc(\d{1,9})(?![0-9A-Za-z])""")
    private val SHA256 = Regex("^[0-9a-f]{64}$")

    /** The hosts a download may come from: GitHub's own, and the CDN its assets redirect to. */
    private val HOSTS = listOf("github.com", "githubusercontent.com")

    /** How much of a release's notes is kept: enough for a screen, not a whole changelog. */
    private const val NOTES_LIMIT = 2000

    private val ENTRY = Regex("""<entry\b[^>]*>(.*?)</entry>""", RegexOption.DOT_MATCHES_ALL)
    private val ID = Regex("""<id\b[^>]*>(.*?)</id>""", RegexOption.DOT_MATCHES_ALL)
    private val TITLE = Regex("""<title\b[^>]*>(.*?)</title>""", RegexOption.DOT_MATCHES_ALL)
    private val CONTENT = Regex("""<content\b[^>]*>(.*?)</content>""", RegexOption.DOT_MATCHES_ALL)

    /** The tail of an entry id: `tag:github.com,2008:Repository/<number>/<tag>`. */
    private val REPOSITORY_ID = Regex("""Repository/\d+/(.+)$""")

    /** One row of the asset list: the `<li>` that names a file, its digest and its size label. */
    private val ASSET_ROW = Regex("""<li\b[^>]*>.*?</li>""", RegexOption.DOT_MATCHES_ALL)
    private val ASSET_HREF = Regex("href=\"(/[^\"]*/releases/download/[^\"]+)\"")
    private val DIGEST = Regex("""sha256:([0-9a-fA-F]{64})""")

    private val BR = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val PARAGRAPH_END = Regex("""</p\s*>""", RegexOption.IGNORE_CASE)
    private val LIST_ITEM_START = Regex("""<li\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val LIST_ITEM_END = Regex("""</li\s*>""", RegexOption.IGNORE_CASE)
    /** The newline GitHub puts between list items is layout, not a paragraph break. */
    private val NEXT_LIST_ITEM = Regex("""</li\s*>\s*<li\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val BLOCK_TAG = Regex("""</?(?:p|ul|ol|div|h[1-6])\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val ANY_TAG = Regex("""<[^>]+>""")
    private val ENTITY = Regex("""&(#x?[0-9a-fA-F]+|[a-zA-Z]+);""")
    private val MANY_BLANK_LINES = Regex("""\n{3,}""")

    /** One release as the feed tells it, before its files are looked at. */
    private data class FeedEntry(val tag: String, val name: String, val notes: String)

    /** One downloadable file as the asset list tells it. */
    private data class Asset(val name: String, val url: String, val sha256: String?)

    /**
     * What the newest installable build newer than [installed] is, or [AppOffer.Current] when
     * the installed one is current. Fails when the answer could not be read at all, which is
     * never "up to date".
     *
     * A release counts when the feed lists it and its asset list carries an `.apk` that says
     * which build it is. Pre-releases count: this app's own builds are published as
     * pre-releases, and refusing them would mean refusing every update. Drafts never reach the
     * feed, so they cannot count.
     *
     * @param abi the device's primary ABI, preferred when a release carries builds for several.
     * @param assets the asset list of one release, by tag; returning null means that release's
     *   list could not be read and the release is skipped. Throwing fails the whole check.
     */
    fun offer(
        atom: String,
        installed: Long,
        abi: String? = null,
        assets: (tag: String) -> String?,
    ): Result<AppOffer> = runCatching {
        val entries = feed(atom)
        var read = false
        var installable = false
        var best: AppRelease? = null
        for (entry in entries) {
            val html = assets(entry.tag) ?: continue
            read = true
            val builds = assetsIn(html).mapNotNull { build(it, entry) }
            if (builds.isEmpty()) continue
            installable = true
            val chosen = pick(builds, abi)
            if (chosen.versionCode <= installed) continue
            if (best == null || chosen.versionCode > best.versionCode) best = chosen
        }
        when {
            best != null -> AppOffer.Newer(best)
            // Builds this app could install, none of them newer: that is what "current" means, and
            // calling it unusable would tell the user their own build was published wrongly.
            installable -> AppOffer.Current
            // A release whose files could actually be read, and not one of them a build: that is
            // a publishing mistake, not an installed version.
            read -> AppOffer.Unusable
            entries.isEmpty() -> AppOffer.Current
            else -> error(CoreText.t("GitHub's releases could not be read", "无法读取 GitHub 的发布信息"))
        }
    }

    /** The releases the feed lists, newest first as GitHub orders it. */
    private fun feed(atom: String): List<FeedEntry> = ENTRY.findAll(atom).mapNotNull { entry ->
        val block = entry.groupValues[1]
        val id = ID.find(block)?.groupValues?.get(1)?.let(::decodeEntities).orEmpty()
        val tag = REPOSITORY_ID.find(id)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@mapNotNull null
        val title = TITLE.find(block)?.groupValues?.get(1)?.let(::decodeEntities)?.trim().orEmpty()
        val notes = CONTENT.find(block)?.groupValues?.get(1)
            ?.let { htmlToText(decodeEntities(it)) }
            .orEmpty()
            .take(NOTES_LIMIT)
        FeedEntry(tag = tag, name = title.ifEmpty { tag }, notes = notes)
    }.toList()

    /** The files one release's asset list names. Rows without a release download link are skipped. */
    private fun assetsIn(html: String): List<Asset> = ASSET_ROW.findAll(html).mapNotNull { row ->
        val href = ASSET_HREF.find(row.value)?.groupValues?.get(1) ?: return@mapNotNull null
        val name = percentDecode(href.substringAfterLast('/'))
        val digest = DIGEST.find(row.value)?.groupValues?.get(1)?.lowercase()?.takeIf { SHA256.matches(it) }
        Asset(name = name, url = "https://github.com$href", sha256 = digest)
    }.toList()

    /** The build an asset describes, or null when it is not one this app may install. */
    private fun build(asset: Asset, entry: FeedEntry): AppRelease? {
        // The file's own name first: it is the thing that will be installed, and the only one of
        // the two that cannot be reused for a different build by editing a tag.
        if (!asset.name.endsWith(".apk", ignoreCase = true)) return null
        val versionCode = versionCodeOf(asset.name) ?: versionCodeOf(entry.tag) ?: return null
        if (!httpsGitHub(asset.url)) return null
        return AppRelease(
            tag = entry.tag,
            versionCode = versionCode,
            versionName = entry.name,
            assetName = asset.name,
            url = asset.url,
            size = 0L,
            sha256 = asset.sha256,
            notes = entry.notes,
        )
    }

    /** The build made for this device; a release that names no ABI is still the newest build. */
    private fun pick(builds: List<AppRelease>, abi: String?): AppRelease {
        val keys = abi?.let { listOf(it, it.substringBefore('-')) }.orEmpty().filter { it.isNotBlank() }
        for (key in keys) {
            builds.firstOrNull { it.assetName.contains(key, ignoreCase = true) }?.let { return it }
        }
        return builds.first()
    }

    /** The build number [text] names, or null when it names none. */
    fun versionCodeOf(text: String): Long? = VERSION_CODE.find(text)?.groupValues?.get(1)?.toLongOrNull()

    /** Whether [url] is an https address on a host a build may come from. */
    fun httpsGitHub(url: String): Boolean = runCatching {
        val address = java.net.URI(url)
        address.scheme == "https" && HOSTS.any { host ->
            address.host.equals(host, ignoreCase = true) || address.host.endsWith(".$host", ignoreCase = true)
        }
    }.getOrDefault(false)

    /** How the feed's rendered HTML reads as plain text: paragraphs and list items on their own lines. */
    private fun htmlToText(html: String): String {
        val broken = BR.replace(html, "\n")
        val paragraphs = PARAGRAPH_END.replace(broken, "\n\n")
        val joined = NEXT_LIST_ITEM.replace(paragraphs, "</li><li>")
        val items = LIST_ITEM_START.replace(joined, "- ")
        val ended = LIST_ITEM_END.replace(items, "\n")
        val blocks = BLOCK_TAG.replace(ended, "")
        val plain = ANY_TAG.replace(blocks, "")
        return decodeEntities(plain)
            .lines()
            .joinToString("\n") { it.trim() }
            .let { MANY_BLANK_LINES.replace(it, "\n\n") }
            .trim()
    }

    /** Named and numeric entities as text. Both the feed's XML and the notes' HTML use them. */
    private fun decodeEntities(text: String): String = ENTITY.replace(text) { match ->
        val name = match.groupValues[1]
        when {
            name == "amp" -> "&"
            name == "lt" -> "<"
            name == "gt" -> ">"
            name == "quot" -> "\""
            name == "apos" -> "'"
            name == "nbsp" -> " "
            name.startsWith("#x", ignoreCase = true) ->
                name.substring(2).toIntOrNull(16)?.let(::codePoint) ?: match.value
            name.startsWith("#") ->
                name.substring(1).toIntOrNull()?.let(::codePoint) ?: match.value
            else -> match.value
        }
    }

    private fun codePoint(value: Int): String =
        if (value in 0..0x10FFFF) String(Character.toChars(value)) else ""

    /** A percent-encoded path segment as text; `+` is a plus here, not a space. */
    private fun percentDecode(text: String): String =
        runCatching { java.net.URLDecoder.decode(text.replace("+", "%2B"), "UTF-8") }.getOrDefault(text)
}