package io.github.pintofi.beanbook.app.ui

import io.github.pintofi.beanbook.app.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import io.github.pintofi.beanbook.app.mirror.MirrorHistoryEntry
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.pintofi.beanbook.app.mirror.MirrorStatus
import io.github.pintofi.beanbook.core.data.MirrorAction
import io.github.pintofi.beanbook.app.ui.theme.Measure
import io.github.pintofi.beanbook.app.ui.theme.LedgerType
import io.github.pintofi.beanbook.app.ui.theme.BeancountTheme
import io.github.pintofi.beanbook.app.ui.theme.readableMeasureCentred
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Sync
import io.github.pintofi.beanbook.app.Strings

/**
 * What the Mirror page and Home's conflict count need, handed down as one thing: the state, and what each button
 * does. Built in [io.github.pintofi.beanbook.app.MainActivity], where the mirror lives.
 */
data class MirrorUi(
    val enabled: Boolean,
    val folder: String?,
    val conflicts: List<MirrorAction.Conflict>,
    val status: MirrorStatus,
    val message: String?,
    val onChooseFolder: () -> Unit,
    val onEnabledChanged: (Boolean) -> Unit,
    val onSyncNow: () -> Unit,
    val onKeepMine: (String) -> Unit,
    val onKeepTheirs: (String) -> Unit,
)

/**
 * Auto-mirror (docs/storage-and-backup.md §6).
 *
 * The screen exists mostly to make conflicts unmissable and their resolution deliberate.
 * Everything else — a file changed here, a file changed there — happens without asking,
 * because there is only one sensible answer. When there is more than one, the app stops.
 */
@Composable
fun MirrorScreen(
    enabled: Boolean,
    folder: String?,
    status: MirrorStatus,
    conflicts: List<MirrorAction.Conflict>,
    onChooseFolder: () -> Unit,
    onEnabledChanged: (Boolean) -> Unit,
    onSyncNow: () -> Unit,
    onKeepMine: (String) -> Unit,
    onKeepTheirs: (String) -> Unit,
    modifier: Modifier = Modifier,
    message: String? = null,
) {
    Column(modifier = modifier.verticalScroll(rememberScrollState())) {
        FolioPage(modifier = Modifier.readableMeasureCentred()) {
            // The state first, before any control. A screen whose top half is settings cannot
            // answer the question people open it to ask -- is my folder current right now -- and
            // the answer used to exist only as a message left over from the last pass.
            MirrorStatusCard(status)

            FolioHeading(stringResource(R.string.mirror_heading))
            // The folder first, then what to do about it. The switch cannot be turned on without
            // a folder, so offering it above the folder was offering a dead control.
            FolioGroup {
                item {
                    FolioRow(
                        // The folder by its name, not by Android's handle for it (device audit
                        // 2026-10-10: the raw content:// grant was printed here). The whole row
                        // chooses or changes it: a button beside the words squeezed them into a
                        // column four lines tall on a phone.
                        title = folder?.let { humanFolder(it) } ?: stringResource(R.string.mirror_choose_folder),
                        detail = if (folder == null) {
                            stringResource(R.string.mirror_synced_folder_hint)
                        } else {
                            stringResource(R.string.mirror_to_this_folder)
                        },
                        icon = Icons.Outlined.Folder,
                        tone = if (folder == null) FolioTone.PLAIN else FolioTone.ACCENT,
                        onClick = onChooseFolder,
                        opens = true,
                        describe = if (folder == null) {
                            stringResource(R.string.mirror_choose_folder_cd)
                        } else {
                            stringResource(R.string.mirror_to_change, humanFolder(folder))
                        },
                    )
                }
                item {
                    FolioSwitchRow(
                        title = stringResource(R.string.mirror_after_every_change),
                        checked = enabled,
                        onCheckedChange = onEnabledChanged,
                        enabled = folder != null,
                        detail = if (folder == null) {
                            stringResource(R.string.mirror_choose_folder_first)
                        } else {
                            stringResource(R.string.mirror_both_ways)
                        },
                        icon = Icons.Outlined.Sync,
                        describe = stringResource(R.string.mirror_after_change_cd),
                    )
                }
            }
            FolioNote(stringResource(R.string.mirror_note))

            Button(
                onClick = onSyncNow,
                enabled = folder != null && !status.isRunning,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .semantics { contentDescription = Strings.get(R.string.mirror_now_cd) },
            ) { Text(stringResource(R.string.mirror_now)) }

            message?.let {
                StatusLine(
                    it, modifier = Modifier.padding(horizontal = Measure.indent),
                    onDismissError = rememberClear { a -> a.mirror.clearMessage() },
                )
            }

            if (conflicts.isNotEmpty()) {
                // One summary, then one compact row per file (device audit 2026-10-10: four loud
                // red cards stacked). The status card above already says how many, so the
                // heading names the task rather than saying the count a second time.
                FolioHeading(if (conflicts.size == 1) stringResource(R.string.mirror_decide_this) else stringResource(R.string.mirror_decide_each))
                FolioGroup {
                    conflicts.forEach { conflict ->
                        item { ConflictRow(conflict, onKeepMine, onKeepTheirs) }
                    }
                }
                FolioNote(stringResource(R.string.mirror_conflict_note))
            }

            MirrorRecentActivity()
        }
    }
}

/** The last ten things the mirror did, newest first. */
@Composable
private fun MirrorRecentActivity() {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
        as io.github.pintofi.beanbook.app.BeancountApplication
    val history by app.mirror.history.collectAsState()
    FolioHeading(stringResource(R.string.mirror_recent_heading))
    if (history.isEmpty()) {
        FolioNote(stringResource(R.string.mirror_nothing_yet))
        return
    }
    val format = androidx.compose.runtime.remember {
        java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault())
    }
    FolioGroup {
        history.forEach { entry ->
            item {
                FolioRow(
                    title = entry.detail,
                    detail = stringResource(R.string.mirror_history_detail, entry.kind.label, format.format(java.util.Date(entry.atEpochMs))),
                    tone = if (entry.kind == MirrorHistoryEntry.Kind.FAILED) {
                        FolioTone.ATTENTION
                    } else {
                        FolioTone.PLAIN
                    },
                    describe = stringResource(R.string.mirror_history_cd, entry.kind.label, entry.detail),
                )
            }
        }
    }
}

/** One file both sides changed: where it is, what differs, and the two ways to settle it. */
@Composable
private fun ConflictRow(
    conflict: MirrorAction.Conflict,
    onKeepMine: (String) -> Unit,
    onKeepTheirs: (String) -> Unit,
) {
    FolioBody {
        Row(verticalAlignment = Alignment.Top) {
            StampMark(LedgerMark.ATTENTION, modifier = Modifier.padding(top = 2.dp, end = Measure.gap))
            Column(verticalArrangement = Arrangement.spacedBy(Measure.tight)) {
                Text(conflict.path, style = LedgerType.small)
                Text(
                    conflict.describe(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // Outlined, not text: these two decide which copy of a file survives, and a decision
        // that destructive must look like a control rather than a caption.
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Measure.snug),
            verticalArrangement = Arrangement.spacedBy(Measure.tight),
        ) {
            OutlinedButton(
                onClick = { onKeepMine(conflict.path) },
                modifier = Modifier.semantics {
                    contentDescription = Strings.get(R.string.mirror_keep_device_cd, conflict.path)
                },
            ) { Text(keepMineLabel(conflict.kind)) }
            OutlinedButton(
                onClick = { onKeepTheirs(conflict.path) },
                modifier = Modifier.semantics {
                    contentDescription = Strings.get(R.string.mirror_keep_folder_cd, conflict.path)
                },
            ) { Text(keepTheirsLabel(conflict.kind)) }
        }
    }
}

/** What the first choice does, in words: a file deleted in the folder is put back there. */
private fun keepMineLabel(kind: MirrorAction.Conflict.Kind): String = when (kind) {
    MirrorAction.Conflict.Kind.DELETED_THERE, MirrorAction.Conflict.Kind.CHANGED_HERE_DELETED_THERE ->
        Strings.get(R.string.mirror_put_back)
    MirrorAction.Conflict.Kind.DELETED_HERE_CHANGED_THERE -> Strings.get(R.string.mirror_delete_from_folder)
    MirrorAction.Conflict.Kind.BOTH_CHANGED -> Strings.get(R.string.mirror_keep_device)
}

/** What the second choice does, in words: a file deleted in the folder is deleted here too. */
private fun keepTheirsLabel(kind: MirrorAction.Conflict.Kind): String = when (kind) {
    MirrorAction.Conflict.Kind.DELETED_THERE, MirrorAction.Conflict.Kind.CHANGED_HERE_DELETED_THERE ->
        Strings.get(R.string.mirror_delete_here_too)
    MirrorAction.Conflict.Kind.DELETED_HERE_CHANGED_THERE -> Strings.get(R.string.mirror_bring_back)
    MirrorAction.Conflict.Kind.BOTH_CHANGED -> Strings.get(R.string.mirror_keep_folder)
}

/**
 * One card that always says what mirroring is doing.
 *
 * A progress bar only while a pass is running, and a determinate one wherever there is a
 * count: a spinner that never fills says "something is happening" for as long as it is on
 * screen, which is indistinguishable from stuck.
 */
@Composable
private fun MirrorStatusCard(status: MirrorStatus) {
    val headline = when (status) {
        MirrorStatus.Off -> stringResource(R.string.mirror_status_off)
        is MirrorStatus.Manual -> stringResource(R.string.mirror_status_manual)
        is MirrorStatus.Watching -> stringResource(R.string.mirror_status_watching)
        MirrorStatus.Comparing -> stringResource(R.string.mirror_status_comparing)
        is MirrorStatus.Copying -> stringResource(R.string.mirror_status_copying, status.done, status.total)
        is MirrorStatus.NeedsDecision ->
            if (status.count == 1) stringResource(R.string.mirror_one_needs_decision) else stringResource(R.string.mirror_many_need_decision, status.count)
        is MirrorStatus.Failed -> stringResource(R.string.mirror_status_failed)
    }
    val detail = when (status) {
        MirrorStatus.Off -> stringResource(R.string.mirror_detail_off)
        is MirrorStatus.Manual -> lastPass(status.lastPassAtEpochMs) +
            " " + Strings.get(R.string.mirror_turn_on_hint)
        is MirrorStatus.Watching -> lastPass(status.lastPassAtEpochMs)
        MirrorStatus.Comparing -> stringResource(R.string.mirror_detail_comparing)
        is MirrorStatus.Copying -> stringResource(R.string.mirror_detail_copying)
        is MirrorStatus.NeedsDecision -> stringResource(R.string.mirror_detail_decision)
        is MirrorStatus.Failed -> stringResource(R.string.mirror_detail_failed, status.reason)
    }
    val tone = when (status) {
        is MirrorStatus.NeedsDecision, is MirrorStatus.Failed -> NoticeTone.PROBLEM
        else -> NoticeTone.QUIET
    }

    Notice(
        tone,
        modifier = Modifier.semantics {
            contentDescription = Strings.get(R.string.mirror_status_cd, headline, detail)
        },
    ) {
        // A pass changes what this says several times in a few seconds -- comparing, copying
        // 3 of 40, done -- and text that is replaced between frames reads as flicker. The
        // words dissolve into each other instead.
        io.github.pintofi.beanbook.app.ui.LedgerContent(
            targetState = headline to detail,
            label = stringResource(R.string.mirrorstatus),
            move = { _, _ -> io.github.pintofi.beanbook.app.ui.Move.none },
        ) { (shownHeadline, shownDetail) ->
            Column(verticalArrangement = Arrangement.spacedBy(Measure.snug)) {
                Text(shownHeadline, style = MaterialTheme.typography.titleSmall)
                Text(shownDetail, style = MaterialTheme.typography.bodyMedium)
            }
        }
        // A rule filling, in the app's own measure: a pass that is counting files fills it
        // by count, and one that is still comparing draws it without a figure to fill to.
        when (status) {
            is MirrorStatus.Copying -> LedgerProgressRule(
                progress = {
                    if (status.total <= 0) 0f else status.done.toFloat() / status.total
                },
            )

            // Still, with animations off (LedgerProgressRule).
            MirrorStatus.Comparing -> LedgerProgressRule()

            else -> Unit
        }
    }
}

/** "Last mirrored 4 minutes ago", in the words a person would use. */
private fun lastPass(atEpochMs: Long?): String {
    if (atEpochMs == null) return Strings.get(R.string.mirror_not_yet)
    val minutes = (System.currentTimeMillis() - atEpochMs) / 60_000
    return when {
        minutes < 1L -> Strings.get(R.string.mirror_last_moment)
        minutes < 60L -> Strings.quantity(R.plurals.mirror_minutes_ago, minutes.toInt(), minutes)
        minutes < 24L * 60L -> {
            val hours = minutes / 60L
            Strings.quantity(R.plurals.mirror_hours_ago, hours.toInt(), hours)
        }
        else -> {
            val days = minutes / (24L * 60L)
            Strings.quantity(R.plurals.mirror_days_ago, days.toInt(), days)
        }
    }
}
