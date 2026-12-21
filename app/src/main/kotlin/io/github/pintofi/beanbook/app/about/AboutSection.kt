package io.github.pintofi.beanbook.app.about

import io.github.pintofi.beanbook.app.BuildConfig
import io.github.pintofi.beanbook.app.Strings

import io.github.pintofi.beanbook.app.R

import androidx.compose.ui.res.stringResource

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.ui.res.vectorResource
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.pintofi.beanbook.app.ui.loadLicences
import io.github.pintofi.beanbook.app.ui.theme.readableMeasureCentred

/** Where the source lives. The repository is public; nothing here is fetched from it. */
private const val SOURCE_URL = "https://github.com/PintoFi/beanbook"

/** Where to write about the app. */
private const val CONTACT_EMAIL = "pintofinan@gmail.com"

/**
 * Who made this, what it is built on, and how a new version arrives.
 *
 * This was the Updates section until the self-updater was removed. With nothing left to
 * update, what remained was the screen every app has and this one did not: the identity of the
 * thing you are running. That matters more here than in most apps, because Beanbook is GPL
 * software handling your accounts — the licence entitles you to the source, so the source is a
 * button rather than a sentence, and the contact address is on screen so
 * a reply is not detective work.
 *
 * The address and the URL are on the buttons and nowhere else: printing them again underneath
 * as text said the same thing twice on a screen whose whole job is to be short.
 *
 * The Beancount and Fava versions come from `licences.json`, which `tools/licences.py`
 * generates from a built APK and CI checks for drift. A hand-written version number on an
 * About screen is a version number that stops being true.
 */
@Composable
fun AboutSection(onOpenLicences: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // The two introduction pages, shown in place of this page; Back or Done returns to it.
    var introduction by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var whatsNew by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (introduction) {
        io.github.pintofi.beanbook.app.ui.onboarding.IntroductionView(
            onClose = { introduction = false },
            modifier = modifier,
        )
        return
    }

    val version = remember {
        runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName} (build ${info.longVersionCode})"
        }.getOrDefault("unknown")
    }

    // Named from the same generated manifest the Licences screen reads, so the two cannot
    // disagree and neither can drift from what is actually bundled.
    val builtOn = remember {
        runCatching {
            val (_, components) = loadLicences(context)
            listOf("beancount", "fava")
                .mapNotNull { name -> components.firstOrNull { it.name == name } }
                .joinToString("  ·  ") { "${it.name.replaceFirstChar(Char::uppercase)} ${it.version}" }
                .ifBlank { null }
        }.getOrNull()
    }

    // A debug build and a release build of the same version number look identical everywhere
    // else; the version line says which one is running.
    val buildKind = stringResource(
        if (BuildConfig.DEBUG) R.string.about_build_debug else R.string.about_build_release,
    )

    fun open(uri: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) }
    }

    Column(modifier = modifier.verticalScroll(rememberScrollState())) {
        io.github.pintofi.beanbook.app.ui.FolioPage(modifier = Modifier.readableMeasureCentred()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Same warm cardboard tile as the launcher icon (personal branch palette).
                io.github.pintofi.beanbook.app.ui.BeanbookMark(size = 72.dp)
                Text(stringResource(R.string.beanbook), style = MaterialTheme.typography.headlineSmallEmphasized)
                Text(
                    stringResource(R.string.about_version_line, version, EditionFacts.NAME, buildKind),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.about_tagline),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            }

            // The expert edition's own updater. Nothing in the Play edition, where the store
            // delivers updates (src/play/kotlin/io/github/pintofi/beanbook/app/update/UpdateEntry.kt).
            io.github.pintofi.beanbook.app.update.UpdateEntry()

            if (whatsNew) {
                WhatsNewSheet(releases = remember { loadWhatsNew(context) }, onDismiss = { whatsNew = false })
            }
            io.github.pintofi.beanbook.app.ui.FolioGroup {
                item {
                    io.github.pintofi.beanbook.app.ui.FolioRow(
                        title = stringResource(R.string.what_s_new),
                        detail = stringResource(R.string.about_changes_detail),
                        icon = Icons.Filled.Info,
                        onClick = { whatsNew = true },
                        opens = true,
                    )
                }
                item {
                    io.github.pintofi.beanbook.app.ui.FolioRow(
                        title = stringResource(R.string.beancount_and_fava),
                        detail = stringResource(R.string.about_beancount_fava_detail),
                        icon = Icons.Filled.Info,
                        onClick = { introduction = true },
                        opens = true,
                    )
                }
                item {
                    io.github.pintofi.beanbook.app.ui.FolioRow(
                        title = stringResource(R.string.source),
                        detail = stringResource(R.string.about_source_detail),
                        // On a badge like every row beside it: the GitHub mark trailing
                        // on its own left this one row without the column of badges.
                        icon = androidx.compose.material.icons.Icons.Filled.Code,
                        onClick = { open(SOURCE_URL) },
                        describe = stringResource(R.string.about_source_detail),
                        opens = true,
                    )
                }
                item {
                    io.github.pintofi.beanbook.app.ui.FolioRow(
                        title = stringResource(R.string.email),
                        detail = stringResource(R.string.about_email_detail),
                        icon = Icons.Filled.MailOutline,
                        onClick = { open("mailto:$CONTACT_EMAIL") },
                        describe = Strings.get(R.string.about_email_cd, CONTACT_EMAIL),
                        opens = true,
                    )
                }
            }

            // Only where the edition names support pages: never the Play edition.
            if (EditionFacts.SUPPORT_LINKS.isNotEmpty()) {
                io.github.pintofi.beanbook.app.ui.FolioHeading(stringResource(R.string.about_support_heading))
                io.github.pintofi.beanbook.app.ui.FolioGroup {
                    EditionFacts.SUPPORT_LINKS.forEach { link ->
                        item {
                            io.github.pintofi.beanbook.app.ui.FolioRow(
                                title = link.name,
                                detail = stringResource(R.string.about_support_detail),
                                icon = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(link.icon),
                                onClick = { open(link.url) },
                                describe = link.name,
                                opens = true,
                            )
                        }
                    }
                }
            }

            io.github.pintofi.beanbook.app.ui.FolioHeading(stringResource(R.string.about_this_app))
            io.github.pintofi.beanbook.app.ui.FolioGroup {
                item { io.github.pintofi.beanbook.app.ui.FolioRow(
                    title = stringResource(R.string.author),
                    detail = "PintoFi",
                ) }
                item {
                    io.github.pintofi.beanbook.app.ui.FolioRow(
                        title = stringResource(R.string.licence),
                        detail = "GPL-2.0-only",
                        onClick = onOpenLicences,
                        describe = stringResource(R.string.licence),
                        opens = true,
                    )
                }
                builtOn?.let { item { io.github.pintofi.beanbook.app.ui.FolioRow(
                    title = stringResource(R.string.built_on),
                    detail = it,
                ) } }
            }
            // Said plainly rather than left to the licence text (GPL-2.0, sections 11-12).
            io.github.pintofi.beanbook.app.ui.FolioNote(
                stringResource(R.string.about_no_warranty),
            )
        }
    }
}

