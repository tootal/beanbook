package io.github.pintofi.beanbook.core.data.update

import io.github.pintofi.beanbook.core.data.Json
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
 * Reads what GitHub answers when asked for a repository's releases.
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

    /**
     * What the newest installable build newer than [installed] is, or [AppOffer.Current] when
     * the installed one is current. Fails when the answer could not be read at all, which is
     * never "up to date".
     *
     * A release counts when it is not a draft and carries an `.apk` asset that says which build
     * it is. Pre-releases count: this app's own builds are published as pre-releases, and
     * refusing them would mean refusing every update.
     *
     * @param abi the device's primary ABI, preferred when a release carries builds for several.
     */
    fun offer(json: String, installed: Long, abi: String? = null): Result<AppOffer> = runCatching {
        val releases = (Json.parse(json) as? Json.Arr)?.items
            ?: error(CoreText.t("GitHub's answer could not be read", "无法读取 GitHub 的响应"))
        var published = false
        var installable = false
        var best: AppRelease? = null
        for (item in releases) {
            val release = item as? Json.Obj ?: continue
            if ((release.fields["draft"] as? Json.Bool)?.value == true) continue
            published = true
            val tag = release.string("tag_name")?.takeIf { it.isNotBlank() } ?: continue
            val name = release.string("name")?.takeIf { it.isNotBlank() } ?: tag
            val notes = release.string("body").orEmpty().take(NOTES_LIMIT)
            val builds = release.array("assets").orEmpty()
                .mapNotNull { it as? Json.Obj }
                .mapNotNull { asset -> build(asset, tag, name, notes) }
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
            published -> AppOffer.Unusable
            else -> AppOffer.Current
        }
    }

    /** The build made for this device; a release that names no ABI is still the newest build. */
    private fun pick(builds: List<AppRelease>, abi: String?): AppRelease {
        val keys = abi?.let { listOf(it, it.substringBefore('-')) }.orEmpty().filter { it.isNotBlank() }
        for (key in keys) {
            builds.firstOrNull { it.assetName.contains(key, ignoreCase = true) }?.let { return it }
        }
        return builds.first()
    }

    /** The build an asset describes, or null when it is not one this app may install. */
    private fun build(asset: Json.Obj, tag: String, name: String, notes: String): AppRelease? {
        val assetName = asset.string("name")?.takeIf { it.endsWith(".apk", ignoreCase = true) } ?: return null
        // The file's own name first: it is the thing that will be installed, and the only one of
        // the two that cannot be reused for a different build by editing a tag.
        val versionCode = versionCodeOf(assetName) ?: versionCodeOf(tag) ?: return null
        val url = asset.string("browser_download_url")?.takeIf { httpsGitHub(it) } ?: return null
        val digest = asset.string("digest")?.removePrefix("sha256:")?.lowercase()?.takeIf { SHA256.matches(it) }
        return AppRelease(
            tag = tag,
            versionCode = versionCode,
            versionName = name,
            assetName = assetName,
            url = url,
            size = asset.long("size") ?: 0L,
            sha256 = digest,
            notes = notes,
        )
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
}
