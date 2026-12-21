package io.github.pintofi.beanbook.app.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.Strings
import io.github.pintofi.beanbook.app.diagnostics.Diagnostics
import io.github.pintofi.beanbook.core.data.update.AppRelease
import io.github.pintofi.beanbook.core.data.update.AppReleases
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Fetching and installing a newer build of the app. **Expert edition only.**
 *
 * This file lives in `src/expert` and may never move: `REQUEST_INSTALL_PACKAGES` is a Play
 * policy boundary, and `gradle/play-boundaries.gradle.kts` fails the build if an installer
 * appears in a source set the Play edition compiles (docs/distribution.md 2.1, D3).
 *
 * Three things are checked before Android is asked to install anything, and none of them is
 * redundant:
 *
 * 1. **The size** the release published, so a truncated download is not offered as a build.
 * 2. **The download's SHA-256**, against the digest GitHub published for the asset. The release
 *    says what the bytes should be; this says the bytes are those.
 * 3. **The APK's own signing certificate**, against the running app's. Android would refuse a
 *    mismatch anyway, but it refuses with an opaque failure long after the download — and
 *    checking here means the app can say *why*.
 *
 * Where the offer itself comes from is `AppReleases`: this class is handed a build that has
 * already been judged newer, and does not decide what counts.
 */
class AppUpdate(private val context: Context) {

    sealed interface Result {
        /** Downloaded, checked, and waiting for the user to confirm the install. */
        data class Ready(val apk: File) : Result

        data class Failed(val reason: String) : Result
    }

    /**
     * Downloads [release] and checks it, but does **not** install.
     *
     * Downloading and installing are separate calls because they are separate decisions: the
     * user agrees to fetch a file, sees what it is, and then agrees to run it.
     *
     * A file already in the cache from an earlier attempt is used when it is the file the
     * release describes, so a second look at the same version costs nothing.
     *
     * A build is a hundred and sixty megabytes over a phone's connection, and that connection
     * drops. So [fetch] is tried several times, and every attempt after the first asks for the
     * bytes that are still missing instead of starting over; what has been read stays in a
     * `.part` file until the whole file has been checked, so even closing the app and coming
     * back costs only the bytes that had not arrived. A drop is not reported as a failure until
     * the attempts are used up.
     *
     * @param onProgress bytes read so far, the total, and which attempt this is.
     */
    suspend fun download(
        release: AppRelease,
        onProgress: (read: Long, total: Long, attempt: Int) -> Unit = { _, _, _ -> },
    ): Result = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, "beanbook-${release.versionCode}.apk")
        if (target.isFile && describes(target, release)) {
            onProgress(target.length(), target.length(), 1)
            return@withContext Result.Ready(target)
        }
        target.delete()
        val partial = File(dir, "beanbook-${release.versionCode}.apk.part")

        var attempt = 0
        var fromNothing = false
        var failure: Throwable? = null
        while (true) {
            attempt++
            if (fromNothing) {
                // A resume that stitched the wrong tail is worse than no resume at all.
                partial.delete()
                fromNothing = false
            }
            val have = when {
                !partial.isFile -> 0L
                // More bytes than the release has: this is not a prefix of the file being fetched.
                release.size > 0 && partial.length() > release.size -> {
                    partial.delete()
                    0L
                }
                else -> partial.length()
            }
            // Everything the release describes is already on disk: nothing to fetch, only to check.
            val complete = release.size > 0 && have == release.size
            failure = if (complete) {
                null
            } else {
                runCatching { fetch(release, partial, have, attempt, onProgress) }.exceptionOrNull()
            }
            // A cancelled scope is not a failed download, and must not be retried.
            if (failure is CancellationException) throw failure
            if (failure == null) {
                if (!describes(partial, release)) {
                    if (attempt < MAX_ATTEMPTS) {
                        fromNothing = true
                        continue
                    }
                    partial.delete()
                    return@withContext Result.Failed(
                        if (release.size > 0 && partial.length() != release.size) {
                            Strings.get(R.string.update_bad_size)
                        } else {
                            Strings.get(R.string.update_bad_digest)
                        },
                    )
                }
                if (!signedLikeThisApp(partial)) {
                    partial.delete()
                    return@withContext Result.Failed(Strings.get(R.string.update_bad_signature))
                }
                if (!partial.renameTo(target)) {
                    partial.delete()
                    return@withContext Result.Failed(Strings.get(R.string.update_no_room))
                }
                // One build at a time: an older download left behind is hundreds of megabytes of nothing.
                dir.listFiles()?.forEach { other ->
                    if (other != target && other.name.startsWith("beanbook-")) runCatching { other.delete() }
                }
                return@withContext Result.Ready(target)
            }
            // A refused host or an unreadable answer will not become readable by asking again.
            if (failure !is IOException || attempt >= MAX_ATTEMPTS) break
            delay(BACKOFF_MILLIS * attempt)
        }
        Result.Failed(
            Strings.get(
                R.string.update_download_failed,
                failure.message ?: Strings.get(R.string.update_no_connection),
            ),
        )
    }

    /**
     * Asks the host how many bytes [release]'s asset really is.
     *
     * The asset list the release feed links to states a rounded size ("164 MB"), which is fine
     * to read and no use for telling a finished download from a truncated one. A HEAD request
     * to the asset's own address answers the exact length without fetching a byte and without
     * touching GitHub's API quota. If the host does not say, the release is returned unchanged
     * and the download learns the total from the answer to its first GET.
     */
    suspend fun measure(release: AppRelease): AppRelease = withContext(Dispatchers.IO) {
        if (release.size > 0) return@withContext release
        runCatching {
            val connection = open(release.url, method = "HEAD")
            try {
                val code = connection.responseCode
                val length = connection.contentLengthLong
                if (code in 200..299 && length > 0) release.copy(size = length) else release
            } finally {
                connection.disconnect()
            }
        }.getOrDefault(release)
    }

    /**
     * One attempt at the bytes of [release] that [partial] does not have yet.
     *
     * The redirect chain is walked again on every attempt: the address the CDN hands out is
     * signed and short-lived, so a connection that dropped cannot be resumed with an address
     * that has since expired.
     *
     * @param have how many bytes [partial] already holds.
     */
    private fun fetch(
        release: AppRelease,
        partial: File,
        have: Long,
        attempt: Int,
        onProgress: (Long, Long, Int) -> Unit,
    ) {
        val connection = open(release.url, resumeFrom = have)
        try {
            val code = connection.responseCode
            // A range starting at or past the end means the file on disk is already whole. When
            // it hashes to what the release published there is nothing to fetch; [download] will
            // see that it describes the release and keep it.
            if (have > 0 && code == 416) {
                if (describes(partial, release)) return
                partial.delete()
                throw IOException("the server answered that there is nothing left to continue from")
            }
            if (have > 0 && code == HttpURLConnection.HTTP_PARTIAL && !answersFrom(connection, have)) {
                // A range that starts somewhere else is not a prefix of this file either, and
                // writing it over what is on disk would only produce a file that checks as wrong.
                partial.delete()
                throw IOException("the server answered a range that does not continue this file")
            }
            // A server that ignores the range and sends the whole file is not wrong, but the bytes
            // on disk are then not a prefix of what it sends, so they cannot be kept.
            val from = if (have > 0 && code == HttpURLConnection.HTTP_PARTIAL) have else 0L
            val remaining = connection.contentLengthLong
            val total = if (remaining > 0) from + remaining else release.size
            connection.inputStream.use { input ->
                FileOutputStream(partial, from > 0).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var read = from
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        read += count
                        onProgress(read, total, attempt)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    /** Whether the answer really continues from [have] rather than from the beginning. */
    private fun answersFrom(connection: HttpURLConnection, have: Long): Boolean {
        if (connection.responseCode != HttpURLConnection.HTTP_PARTIAL) return false
        val range = connection.getHeaderField("Content-Range") ?: return false
        return range.trim().startsWith("bytes $have-")
    }

    /** Whether [file] is the build [release] describes: its size, and its digest where one was published. */
    private fun describes(file: File, release: AppRelease): Boolean {
        if (!file.isFile) return false
        if (release.size > 0 && file.length() != release.size) return false
        val digest = release.sha256 ?: return true
        return sha256(file).equals(digest, ignoreCase = true)
    }

    /**
     * Hands [apk] to Android's installer.
     *
     * This does not install anything. It opens the system's install confirmation, which the
     * user has to accept — a sideloading app cannot install silently, and this one does not
     * try to look as though it can.
     */
    fun requestInstall(apk: File): Result = runCatching {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("update", 0, apk.length()).use { output ->
                apk.inputStream().use { input -> input.copyTo(output) }
                session.fsync(output)
            }
            val intent = Intent(INSTALL_RESULT).setPackage(context.packageName)
            val pending = PendingIntent.getBroadcast(
                context,
                sessionId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(pending.intentSender)
        }
        Result.Ready(apk)
    }.getOrElse {
        Diagnostics.w(TAG, "install session failed: ${it.javaClass.simpleName}", it)
        Result.Failed(Strings.get(R.string.update_install_failed, it.message.orEmpty()))
    }

    /** Whether Android will let this app ask to install a package at all. */
    fun canInstall(): Boolean = runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    /** The settings page where the user turns "install unknown apps" on for this app. */
    fun openInstallSettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure { Diagnostics.w(TAG, "could not open the install settings", it) }
    }

    /** Whether the downloaded APK carries the same signing certificate as this app. */
    private fun signedLikeThisApp(apk: File): Boolean = runCatching {
        val manager = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val downloaded = manager.getPackageArchiveInfo(apk.absolutePath, flags)?.signingInfo ?: return false
        val installed = manager.getPackageInfo(context.packageName, flags).signingInfo ?: return false
        val theirs = downloaded.apkContentsSigners.map { it.toCharsString() }.toSet()
        val ours = installed.apkContentsSigners.map { it.toCharsString() }.toSet()
        theirs.isNotEmpty() && theirs == ours
    }.getOrDefault(false)

    /**
     * Opens [url], following redirects itself so each hop is checked.
     *
     * `HttpURLConnection` follows a redirect without saying where it went, and a release is a
     * public page anybody can write: the address a hop lands on is checked against the hosts a
     * build may come from, and a hop that leaves them fails rather than being followed.
     *
     * @param resumeFrom how many bytes are already on disk, or 0 for a whole file.
     * @param method `GET` to fetch bytes, `HEAD` to ask only how many there are.
     */
    private fun open(url: String, resumeFrom: Long = 0L, method: String = "GET"): HttpURLConnection {
        var current = url
        repeat(MAX_REDIRECTS) {
            check(AppReleases.httpsGitHub(current)) { Strings.get(R.string.update_bad_host) }
            val connection = URL(current).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.requestMethod = method
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "application/octet-stream")
            // Asked on every hop: a redirect does not answer with bytes, and the last hop is the
            // one that has to honour it.
            if (resumeFrom > 0) connection.setRequestProperty("Range", "bytes=$resumeFrom-")
            val code = connection.responseCode
            if (code !in 300..399) return connection
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            check(!location.isNullOrBlank()) { Strings.get(R.string.update_download_failed, "HTTP $code") }
            // An absolute hop is taken as it was sent: the CDN's address carries a signature over
            // its own query string, and re-resolving it could only change what the signature covers.
            current = if (location.startsWith("https://")) location else URL(URL(current), location).toString()
        }
        error(Strings.get(R.string.update_bad_host))
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** Where this app's own builds are published, as GitHub's API names it. */
        const val REPOSITORY = "tootal/beanbook"

        /** The action [InstallResultReceiver] listens for; a `PackageInstaller` session's result. */
        const val INSTALL_RESULT = "io.github.pintofi.beanbook.app.INSTALL_RESULT"

        const val USER_AGENT = "Beanbook"

        /** How many times a download is tried before it is reported as failed. */
        const val MAX_ATTEMPTS = 5

        /** The wait before attempt N+1 is N times this: a drop is usually a moment, not an hour. */
        private const val BACKOFF_MILLIS = 1_500L

        private const val MAX_REDIRECTS = 5
        private const val TAG = "AppUpdate"
    }
}

/**
 * What Android says about a committed install session.
 *
 * The app process is usually gone by the time a successful install finishes, so this says
 * nothing then. It exists for the failures, which arrive while the app is still running and
 * would otherwise be silent: the user pressed Install and nothing happened.
 */
class InstallResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Diagnostics.i(TAG, "the new build was installed")
            return
        }
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        Diagnostics.w(TAG, "install finished with status $status: $message", null)
        runCatching {
            Toast.makeText(
                context,
                Strings.get(R.string.update_install_failed, message.ifBlank { status.toString() }),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private companion object {
        const val TAG = "InstallResultReceiver"
    }
}
