package io.github.pintofi.beanbook.app.about

import io.github.pintofi.beanbook.app.R

import androidx.compose.ui.res.stringResource

import android.content.Context
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.toShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import io.github.pintofi.beanbook.app.ui.RollingFigure
import io.github.pintofi.beanbook.app.ui.theme.rememberAnimationsEnabled
import io.github.pintofi.beanbook.core.data.WhatsNewGroup
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.pintofi.beanbook.app.BeancountApplication
import io.github.pintofi.beanbook.app.BuildConfig
import io.github.pintofi.beanbook.app.ui.theme.BeanbookShape
import io.github.pintofi.beanbook.app.ui.theme.Measure
import io.github.pintofi.beanbook.app.route
import io.github.pintofi.beanbook.core.data.WhatsNew
import io.github.pintofi.beanbook.core.data.WhatsNewRelease
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import io.github.pintofi.beanbook.app.Strings

/** The changelog bundled with this edition in the app's language, up to the installed version; empty if unreadable. */
internal fun loadWhatsNew(context: Context): List<WhatsNewRelease> {
    val languageTag = context.resources.configuration.locales[0].toLanguageTag()
    val preferred = WhatsNew.changelogAsset(languageTag)
    fun read(asset: String): List<WhatsNewRelease>? = runCatching {
        val text = context.assets.open(asset).bufferedReader().use { it.readText() }
        WhatsNew.parse(text, upTo = BuildConfig.VERSION_NAME, expert = EditionFacts.NAME == "Expert")
    }.getOrNull()
    return read(preferred) ?: (if (preferred != WhatsNew.CHANGELOG_ASSET) read(WhatsNew.CHANGELOG_ASSET) else null).orEmpty()
}

/**
 * What changed, in a sheet from the bottom of the screen like the Filters sheet.
 *
 * The newest release comes first as a header (its version large, its date, and a chip for each kind of change
 * with its count), then one card for each kind. A release newer than [lastSeen] but not the installed one gets
 * its own "New" heading and cards; every older release is a folded row that says its version and date. A long
 * card shows its first entries and a button for the rest. The text is the changelog itself, so it cannot
 * disagree with it. It opens nothing and works with no network; the only motion is the badge settling and the
 * version rolling from the one last seen, and neither happens with animations off.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WhatsNewSheet(onDismiss: () -> Unit, releases: List<WhatsNewRelease>, lastSeen: String? = null) {
    val newest = releases.firstOrNull()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = BeanbookShape.sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .navigationBarsPadding()
                .padding(horizontal = Measure.gutter)
                .padding(bottom = Measure.section)
                .semantics { paneTitle = Strings.get(R.string.whatsnew_pane_title, newest?.version ?: "").trim() },
            verticalArrangement = Arrangement.spacedBy(Measure.snug),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Measure.snug),
            ) {
                if (newest == null) {
                    Text(
                        stringResource(R.string.whatsnew_title),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        stringResource(R.string.whatsnew_unreadable),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    NewestHeader(newest, lastSeen)
                    newest.groups.forEach { GroupCard(it, newest.version) }
                    val rest = releases.drop(1)
                    val fresh = rest.filter { lastSeen != null && WhatsNew.compare(it.version, lastSeen) > 0 }
                    fresh.forEach { release ->
                        VersionTitle(release, isNew = true, modifier = Modifier.padding(top = Measure.snug))
                        release.groups.forEach { GroupCard(it, release.version) }
                    }
                    val earlier = rest - fresh.toSet()
                    if (earlier.isNotEmpty()) {
                        Text(
                            stringResource(R.string.whatsnew_earlier),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = Measure.snug).semantics { heading() },
                        )
                        earlier.forEach { EarlierRelease(it) }
                    }
                }
            }
            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.close)) }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun NewestHeader(release: WhatsNewRelease, lastSeen: String?) {
    val animate = rememberAnimationsEnabled()
    var entered by remember { mutableStateOf(!animate) }
    LaunchedEffect(Unit) { entered = true }
    val spring = spring<Float>(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)
    val scale by animateFloatAsState(if (entered) 1f else 0.7f, spring, label = stringResource(R.string.badge_scale))
    Column(verticalArrangement = Arrangement.spacedBy(Measure.snug)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Measure.gutter),
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .clip(MaterialShapes.Cookie9Sided.toShape())
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(32.dp),
                )
            }
            Column {
                Text(
                    stringResource(R.string.whatsnew_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { heading() },
                )
                RollingFigure(
                    text = release.version,
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    rollInFrom = lastSeen.takeIf { animate && it != null && it != release.version },
                )
                release.date?.let {
                    Text(
                        longDate(it),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Measure.snug),
            verticalArrangement = Arrangement.spacedBy(Measure.snug),
        ) {
            release.groups.forEach { group ->
                Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = Measure.snug, vertical = Measure.tight),
                    ) {
                        Icon(
                            groupIcon(group.title),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            " ${group.entries.size} ${kindLabel(group.title)}",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}

/** A version's number, its date and, for one the person has not seen, a "New" label. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VersionTitle(release: WhatsNewRelease, isNew: Boolean, modifier: Modifier = Modifier) {
    FlowRow(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(Measure.snug),
        verticalArrangement = Arrangement.Center,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            release.version,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        if (isNew) {
            Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
                Text(
                    stringResource(R.string.whatsnew_badge_new),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = Measure.snug, vertical = Measure.tight),
                )
            }
        }
        release.date?.let {
            Text(
                longDate(it),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One kind of change in one release. A long one shows its first entries and a button for the rest. */
@Composable
private fun GroupCard(group: WhatsNewGroup, owner: String) {
    var all by rememberSaveable("$owner-${group.title}") { mutableStateOf(false) }
    val long = group.entries.size > COLLAPSED_ENTRIES + 1
    val shown = if (all || !long) group.entries else group.entries.take(COLLAPSED_ENTRIES)
    // Read once here: the semantics block below is not a composable, and cannot ask for a string.
    val label = kindLabel(group.title)
    Surface(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(modifier = Modifier.padding(Measure.gutter), verticalArrangement = Arrangement.spacedBy(Measure.snug)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics { heading() }) {
                Icon(
                    groupIcon(group.title),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    "  $label",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { contentDescription = label },
                )
            }
            shown.forEach { entry ->
                Row(horizontalArrangement = Arrangement.spacedBy(Measure.snug)) {
                    Text("•", style = MaterialTheme.typography.bodyMedium)
                    Text(styled(entry), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (shown.size < group.entries.size) {
                OutlinedButton(onClick = { all = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.whatsnew_show_all, group.entries.size))
                }
            }
        }
    }
}

private const val COLLAPSED_ENTRIES = 6

private fun groupIcon(title: String) = when (title) {
    "Added" -> Icons.Filled.Add
    "Changed" -> Icons.Filled.Edit
    "Fixed" -> Icons.Filled.Build
    "Security" -> Icons.Filled.Lock
    "Removed" -> Icons.Filled.Delete
    else -> Icons.Filled.Warning
}

/**
 * The kind of change as the screen reads it.
 *
 * The changelog is written in English and translated in its own file with the same English
 * headings, so they arrive as "Added" and "Fixed" whatever the app's language is. The icons are
 * chosen from those headings; the words a person reads are not.
 */
@Composable
private fun kindLabel(title: String): String = when (title) {
    "Added" -> stringResource(R.string.whatsnew_kind_added)
    "Changed" -> stringResource(R.string.whatsnew_kind_changed)
    "Fixed" -> stringResource(R.string.whatsnew_kind_fixed)
    "Security" -> stringResource(R.string.whatsnew_kind_security)
    "Removed" -> stringResource(R.string.whatsnew_kind_removed)
    else -> title
}

/** An earlier release, folded to one row that opens in place. */
@Composable
private fun EarlierRelease(release: WhatsNewRelease) {
    var open by rememberSaveable(release.version) { mutableStateOf(false) }
    val title = "${release.version}${release.date?.let { " · ${longDate(it)}" }.orEmpty()}"
    Column(modifier = Modifier.animateContentSize(), verticalArrangement = Arrangement.spacedBy(Measure.snug)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .heightIn(min = 48.dp)
                .clickable(onClickLabel = if (open) Strings.get(R.string.whatsnew_fold_cd, title) else Strings.get(R.string.whatsnew_open_cd, title), role = Role.Button) {
                    open = !open
                }
                .semantics {
                    heading()
                    stateDescription = if (open) Strings.get(R.string.whatsnew_state_open) else Strings.get(R.string.whatsnew_state_folded)
                }
                .padding(horizontal = Measure.snug),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Icon(
                if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (open) release.groups.forEach { GroupCard(it, release.version) }
    }
}

private fun longDate(iso: String): String = runCatching {
    LocalDate.parse(iso).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))
}.getOrDefault(iso)

/** An entry with its `**bold**` and `code` marks turned into styles. Expert-only entries lose their prefix. */
@Composable
private fun styled(entry: String): AnnotatedString {
    val code = SpanStyle(fontFamily = FontFamily.Monospace)
    val label = SpanStyle(fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
    val expertBadge = stringResource(R.string.whats_new_expert_badge)
    return remember(entry, code, label, expertBadge) {
        buildAnnotatedString {
            var rest = entry
            val expertBody = WhatsNew.stripExpertPrefix(rest)
            if (expertBody != null) {
                withStyle(label) { append(expertBadge + "  ") }
                rest = expertBody
            }
            val marks = Regex("""\*\*(.+?)\*\*|`(.+?)`""")
            var at = 0
            for (m in marks.findAll(rest)) {
                append(rest.substring(at, m.range.first))
                val bold = m.groups[1]?.value
                if (bold != null) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(bold) }
                else withStyle(code) { append(m.groups[2]?.value.orEmpty()) }
                at = m.range.last + 1
            }
            append(rest.substring(at))
        }
    }
}

/**
 * Opens [WhatsNewSheet] once for each version after an update, from the top of Home. Returns whether it is open,
 * so the page can leave its other notice for the next launch.
 *
 * Only Home hosts it, and Home is composed only when it is the page in front and no entry is being added, so it
 * never opens over the entry form, setup, a restore or a passphrase prompt. A first install records the version
 * without showing anything: the introduction is for new people.
 */
@Composable
internal fun WhatsNewHost(freshInstall: Boolean? = null): Boolean {
    val context = LocalContext.current
    val app = context.applicationContext as? BeancountApplication ?: return false
    // Read before the sheet can mark the version seen, so the versions since then can be labelled New.
    val lastSeen = remember { app.whatsNewRecord.seen() }
    var open by remember {
        mutableStateOf(
            runCatching {
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                val fresh = freshInstall ?: (info.firstInstallTime == info.lastUpdateTime)
                app.whatsNewRecord.isDue(BuildConfig.VERSION_NAME, freshInstall = fresh)
            }.getOrDefault(false),
        )
    }
    // After What's new, the page of this release's new features, when it has one that was not shown before.
    var features by remember { mutableStateOf(false) }
    if (!open && !features) return false
    val page = NEW_FEATURES?.let { (version, all) ->
        val shown = all.filter { !it.expertOnly || BuildConfig.FLAVOR != "play" }
        if (shown.isEmpty()) null else version to shown
    }
    val finish = {
        runCatching { app.whatsNewRecord.markSeen(BuildConfig.VERSION_NAME) }
        open = false
        features = false
    }
    if (open) {
        val releases = remember { loadWhatsNew(context) }
        WhatsNewSheet(
            releases = releases,
            lastSeen = lastSeen,
            onDismiss = {
                if (WhatsNew.featuresDue(page?.first, lastSeen, BuildConfig.VERSION_NAME) != null) {
                    open = false
                    features = true
                } else {
                    finish()
                }
            },
        )
    } else if (page != null) {
        NewFeaturesSheet(
            version = page.first,
            features = page.second,
            onClose = finish,
            onOpen = { target ->
                val activity = context as? io.github.pintofi.beanbook.app.MainActivity
                io.github.pintofi.beanbook.app.OpenPage.known(target)?.let { activity?.route(it) }
                finish()
            },
        )
    }
    return true
}
