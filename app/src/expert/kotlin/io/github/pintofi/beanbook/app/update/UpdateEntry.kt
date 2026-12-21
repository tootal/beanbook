package io.github.pintofi.beanbook.app.update

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.Strings
import io.github.pintofi.beanbook.app.ui.FolioGroup
import io.github.pintofi.beanbook.app.ui.FolioHeading
import io.github.pintofi.beanbook.app.ui.LedgerProgressRule
import io.github.pintofi.beanbook.app.ui.theme.Measure
import io.github.pintofi.beanbook.app.work.KeepWorking
import io.github.pintofi.beanbook.core.data.update.AppOffer
import io.github.pintofi.beanbook.core.data.update.AppRelease
import io.github.pintofi.beanbook.core.data.update.AppReleases
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the update row is showing. */
private sealed interface UpdateState {
    data object Checking : UpdateState
    data object Current : UpdateState

    /** Releases are published, but none of them names a build this app can install. */
    data object Unusable : UpdateState

    data class Available(val release: AppRelease) : UpdateState

    data class Downloading(val release: AppRelease, val read: Long, val total: Long, val attempt: Int) : UpdateState

    data class Ready(val release: AppRelease, val apk: File) : UpdateState

    /** [release] is the build that was being fetched, or null when the check itself failed. */
    data class Failed(val reason: String, val release: AppRelease?) : UpdateState
}

/**
 * The sideloaded edition's own updater: check for a newer build, then decide twice.
 *
 * **Nothing here downloads or installs on its own.** The check asks GitHub what the newest build
 * is, and it asks once when this row first appears — a question, not an action. The user reads
 * what is offered, chooses to download it, and then chooses to install it — after which Android
 * shows its own confirmation, which this app cannot skip and does not pretend to.
 *
 * Two decisions rather than one, because they are different: agreeing to fetch a file is not
 * agreeing to run it, and between them the app can say whether the file it got is the file the
 * release described.
 */
@Composable
internal fun UpdateEntry() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val updater = remember { AppUpdate(context) }
    val installed = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode }
            .getOrDefault(0L)
    }
    val abi = remember { Build.SUPPORTED_ABIS.firstOrNull() }

    var state by remember { mutableStateOf<UpdateState>(UpdateState.Checking) }
    var asked by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    val check: suspend () -> Unit = {
        state = UpdateState.Checking
        note = null
        state = askGitHub(updater, installed, abi).fold(
            onSuccess = { offer ->
                when (offer) {
                    AppOffer.Current -> UpdateState.Current
                    AppOffer.Unusable -> UpdateState.Unusable
                    is AppOffer.Newer -> UpdateState.Available(offer.release)
                }
            },
            onFailure = { UpdateState.Failed(it.message.orEmpty(), null) },
        )
    }

    LaunchedEffect(Unit) {
        if (!asked) {
            asked = true
            check()
        }
    }

    val current = state
    val title = when (current) {
        UpdateState.Checking -> stringResource(R.string.update_checking)
        UpdateState.Current -> stringResource(R.string.update_current)
        UpdateState.Unusable -> stringResource(R.string.update_unusable_title)
        is UpdateState.Available -> stringResource(
            R.string.update_available_title,
            current.release.versionName,
            current.release.versionCode,
        )
        is UpdateState.Downloading -> stringResource(
            R.string.update_downloading,
            readSoFar(current.read),
            megabytes(current.total),
        )
        is UpdateState.Ready -> stringResource(R.string.update_ready)
        is UpdateState.Failed ->
            current.release?.let {
                stringResource(R.string.update_available_title, it.versionName, it.versionCode)
            } ?: stringResource(R.string.update_failed_title)
    }
    val detail = when (current) {
        is UpdateState.Available -> current.release.notes.ifBlank {
            stringResource(R.string.update_available_size, megabytes(current.release.size))
        }
        is UpdateState.Failed -> current.reason
        is UpdateState.Ready -> stringResource(R.string.update_install_note)
        UpdateState.Unusable -> stringResource(R.string.update_unusable_detail)
        else -> stringResource(R.string.update_detail_idle)
    }

    FolioHeading(stringResource(R.string.update_heading))
    FolioGroup {
        item {
            Column(
                modifier = Modifier.fillMaxWidth().padding(Measure.indent),
                verticalArrangement = Arrangement.spacedBy(Measure.gap),
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (current is UpdateState.Downloading) {
                    val fraction = if (current.total > 0) {
                        (current.read.toFloat() / current.total).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    LedgerProgressRule(progress = { fraction })
                    if (current.attempt > 1) {
                        Text(
                            stringResource(R.string.update_resuming, current.attempt, AppUpdate.MAX_ATTEMPTS),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                note?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Measure.snug)) {
                    when (current) {
                        UpdateState.Current, UpdateState.Checking, UpdateState.Unusable ->
                            Button(
                                onClick = { scope.launch { check() } },
                                enabled = current !is UpdateState.Checking,
                            ) {
                                Text(stringResource(R.string.update_check_again))
                            }
                        is UpdateState.Available -> Button(
                            onClick = {
                                scope.launch {
                                    note = null
                                    state = UpdateState.Downloading(current.release, 0, current.release.size, 1)
                                    // A build is hundreds of megabytes: the app is kept alive the
                                    // way a plugin install is, so leaving it does not stop the download.
                                    val result = KeepWorking.around(
                                        context = context,
                                        what = Strings.get(R.string.update_keep_working),
                                        onUnprotected = { note = KeepWorking.KEEP_OPEN },
                                    ) {
                                        updater.download(current.release) { read, total, attempt ->
                                            state = UpdateState.Downloading(current.release, read, total, attempt)
                                        }
                                    }
                                    state = when (result) {
                                        is AppUpdate.Result.Ready -> UpdateState.Ready(current.release, result.apk)
                                        is AppUpdate.Result.Failed ->
                                            UpdateState.Failed(result.reason, current.release)
                                    }
                                }
                            },
                        ) { Text(stringResource(R.string.update_download)) }
                        is UpdateState.Failed -> Button(
                            onClick = {
                                val release = current.release
                                if (release == null) scope.launch { check() } else {
                                    state = UpdateState.Available(release)
                                }
                            },
                        ) {
                            Text(
                                stringResource(
                                    if (current.release == null) R.string.update_check_again else R.string.update_retry,
                                ),
                            )
                        }
                        is UpdateState.Ready -> Button(
                            onClick = {
                                if (!updater.canInstall()) {
                                    note = Strings.get(R.string.update_install_blocked)
                                    updater.openInstallSettings()
                                } else {
                                    note = when (val result = updater.requestInstall(current.apk)) {
                                        is AppUpdate.Result.Ready -> null
                                        is AppUpdate.Result.Failed -> result.reason
                                    }
                                }
                            },
                        ) { Text(stringResource(R.string.update_install)) }
                        is UpdateState.Downloading -> Unit
                    }
                }
            }
        }
    }
}

/**
 * Asks GitHub what the newest build of [AppUpdate.REPOSITORY] is.
 *
 * Over HTTPS and nowhere else, and to the release pages rather than the API: `releases.atom`
 * lists the releases, and each one's `expanded_assets` page lists its files and their digests.
 * Neither is bound to the API's anonymous quota of sixty requests an hour per address, which
 * on a shared home connection has usually been spent by whoever else is behind that address.
 * No token is sent: the repository is public. A source that cannot be reached, or answers
 * something unreadable, is a failure that is reported — never "up to date".
 */
private suspend fun askGitHub(updater: AppUpdate, installed: Long, abi: String?): Result<AppOffer> =
    withContext(Dispatchers.IO) {
        runCatching {
            val releases = "https://github.com/${AppUpdate.REPOSITORY}/releases"
            val atom = readPage("$releases.atom")
            val offer = AppReleases.offer(atom, installed, abi) { tag ->
                // A page that fails to load fails the check: skipping it could let an older
                // release answer "current" while the newest one was never actually read.
                readPage("$releases/expanded_assets/${percentEncoded(tag)}")
            }.getOrThrow()
            // The asset list states only a rounded size; the download address knows the exact one.
            if (offer is AppOffer.Newer) AppOffer.Newer(updater.measure(offer.release)) else offer
        }
    }

/** One public GitHub page as text. The release pages answer directly; redirects are not followed. */
private fun readPage(address: String): String {
    val connection = URL(address).openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        connection.setRequestProperty("User-Agent", AppUpdate.USER_AGENT)
        return when (val code = connection.responseCode) {
            429 -> error(Strings.get(R.string.update_rate_limited))
            in 200..299 -> connection.inputStream.use { input ->
                val bytes = input.readBytesUpTo(MAX_ANSWER + 1)
                check(bytes.size <= MAX_ANSWER) { Strings.get(R.string.update_answer_too_big) }
                String(bytes, Charsets.UTF_8)
            }
            else -> error(Strings.get(R.string.update_github_http, code))
        }
    } finally {
        connection.disconnect()
    }
}

/** A release tag as a path segment: a tag with a slash or a space would otherwise break the address. */
private fun percentEncoded(tag: String): String =
    java.net.URLEncoder.encode(tag, "UTF-8").replace("+", "%20")

/** The size as a screen reads it; a release that said nothing reads as nothing. */
private fun megabytes(bytes: Long): String =
    if (bytes <= 0) Strings.get(R.string.update_unknown_size) else Strings.get(R.string.update_size_mb, bytes / 1_048_576.0)

/** What has arrived so far, which is a size even when nothing has: "an unknown size" is for the total. */
private fun readSoFar(bytes: Long): String =
    Strings.get(R.string.update_size_mb, maxOf(bytes, 0L) / 1_048_576.0)

/** At most [limit] bytes of the stream; API 29 has no readNBytes. */
private fun InputStream.readBytesUpTo(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (out.size() < limit) {
        val read = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (read < 0) break
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

/** How much of GitHub's answer is read: a list of releases, not a repository. */
private const val MAX_ANSWER = 3_000_000
