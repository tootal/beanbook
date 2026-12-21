package io.github.pintofi.beanbook.app.ui

import io.github.pintofi.beanbook.app.R

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import io.github.pintofi.beanbook.app.backup.RestoreStatus
import io.github.pintofi.beanbook.app.backup.RestoreItem
import io.github.pintofi.beanbook.app.backup.Clash
import io.github.pintofi.beanbook.app.backup.AppDataItem
import io.github.pintofi.beanbook.core.data.AppDataGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.pintofi.beanbook.core.data.RestoreStaged
import io.github.pintofi.beanbook.app.ui.theme.Measure
import io.github.pintofi.beanbook.app.ui.theme.readableMeasureCentred
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import io.github.pintofi.beanbook.app.Strings

/**
 * Whether scheduled backups are encrypted, and how to change it: [onChange] gets the passphrase
 * to turn encryption on, or null to turn it off.
 */
class ScheduleEncryption(val enabled: Boolean, val onChange: (CharArray?) -> Unit)

/** What the Backup page needs, handed down as one thing: its state, and what each button does. */
data class BackupUi(
    val pendingRestore: RestoreStaged.Ready?,
    val passphraseNeeded: Boolean,
    val onUnlockRestore: (CharArray) -> Unit,
    val onBackUpNow: (CharArray?, Set<String>?) -> Unit,
    val message: String?,
    val scheduleEnabled: Boolean,
    val scheduleFolder: String?,
    val lastRun: String?,
    val rollbackPoints: List<String>,
    val onChooseRestoreFile: () -> Unit,
    val onAcceptRestore: (Set<String>, Clash) -> Unit,
    val loadAppData: () -> AppDataUi,
    val onDiscardRestore: () -> Unit,
    val onChooseScheduleFolder: () -> Unit,
    val onScheduleChanged: (Boolean) -> Unit,
    val scheduleEncryption: ScheduleEncryption,
)

/**
 * Back up, restore, and schedule (docs/storage-and-backup.md §7).
 *
 * The screen's job is to make one thing impossible: restoring without seeing what it would
 * change. A staged restore always shows its diff first, and the confirmation names what is
 * about to be lost rather than asking "are you sure?".
 */
@Composable
fun BackupScreen(
    projectTitle: String,
    pendingRestore: RestoreStaged.Ready?,
    passphraseNeeded: Boolean,
    scheduleEnabled: Boolean,
    scheduleFolder: String?,
    lastRun: String?,
    rollbackPoints: List<String>,
    onBackUpNow: (CharArray?, Set<String>?) -> Unit,
    onUnlockRestore: (CharArray) -> Unit,
    onChooseRestoreFile: () -> Unit,
    onAcceptRestore: (Set<String>, Clash) -> Unit,
    onDiscardRestore: () -> Unit,
    onChooseScheduleFolder: () -> Unit,
    onScheduleChanged: (Boolean) -> Unit,
    scheduleEncryption: ScheduleEncryption,
    modifier: Modifier = Modifier,
    message: String? = null,
    loadAppData: () -> AppDataUi = { AppDataUi() },
) {
    // Read when this screen opens and again after a backup or a restore, never from a list made at launch: a
    // template, plugin or script made since would be missing from it.
    val appData by androidx.compose.runtime.produceState(AppDataUi(), message, pendingRestore, projectTitle) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { loadAppData() }
    }
    var ticked by remember(appData.available) {
        mutableStateOf(appData.available.filter { it.onByDefault }.map { it.key }.toSet())
    }
    var includeAppData by remember { mutableStateOf(false) }
    // What the restore brings back from the app data: new items start ticked, except code and a server address,
    // and anything that would replace a setting here starts off. A file is only a checksum away from being altered.
    var restoreTicked by remember(appData.restoreItems) {
        mutableStateOf(appData.restoreItems.filter { it.startsTicked() }.map { it.key }.toSet())
    }
    var clash by remember { mutableStateOf(Clash.KEEP_MINE) }
    var askingSchedulePassphrase by remember { mutableStateOf(false) }
    var schedulePassphrase by remember { mutableStateOf("") }
    var scheduleConfirmation by remember { mutableStateOf("") }
    val schedulePassphrasesMatch = schedulePassphrase.isNotEmpty() && schedulePassphrase == scheduleConfirmation
    var encrypt by remember { mutableStateOf(false) }
    var passphrase by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var unlockPassphrase by remember { mutableStateOf("") }

    val passphrasesMatch = passphrase.isNotEmpty() && passphrase == confirmation

    Column(modifier = modifier.verticalScroll(rememberScrollState())) {
    FolioPage(modifier = Modifier.readableMeasureCentred()) {
        FolioHeading(stringResource(R.string.backup_now_heading))
        FolioGroup {
            item {
                FolioSwitchRow(
                    title = stringResource(R.string.encrypt_with_a_passphrase),
                    checked = encrypt,
                    onCheckedChange = { encrypt = it },
                    icon = Icons.Outlined.Lock,
                    describe = stringResource(R.string.backup_encrypt_cd),
                )
            }
            if (encrypt) {
                item {
                    FolioBody {
                        // The warning is deliberately blunt and sits *above* the fields, where it
                        // is read before a passphrase is chosen rather than after
                        // (docs/storage-and-backup.md 7).
                        Notice(NoticeTone.PROBLEM) {
                            Text(
                                stringResource(R.string.backup_passphrase_warning),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        PasswordField(
                            value = passphrase,
                            onValueChange = { passphrase = it },
                            label = stringResource(R.string.passphrase),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = Strings.get(R.string.backup_passphrase_cd) },
                        )
                        PasswordField(
                            value = confirmation,
                            onValueChange = { confirmation = it },
                            label = stringResource(R.string.passphrase_again),
                            isError = confirmation.isNotEmpty() && !passphrasesMatch,
                            supportingText = if (confirmation.isNotEmpty() && !passphrasesMatch) {
                                stringResource(R.string.backup_passphrases_differ)
                            } else {
                                null
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = Strings.get(R.string.backup_passphrase_again_cd) },
                        )
                    }
                }
            }
        }
        if (appData.available.isNotEmpty()) {
            FolioGroup {
                item {
                    FolioSwitchRow(
                        title = stringResource(R.string.also_include_app_data),
                        checked = includeAppData,
                        onCheckedChange = { includeAppData = it },
                        icon = Icons.Outlined.Tune,
                        detail = stringResource(R.string.backup_app_data_detail),
                        describe = stringResource(R.string.backup_include_app_data_cd),
                    )
                }
            }
            if (includeAppData) {
                FolioNote(stringResource(R.string.backup_app_data_note))
                AppDataSections(
                    rows = appData.available.map { it.asRow() },
                    ticked = ticked,
                    onTicked = { ticked = it },
                )
                val readable = ticked.any { it.startsWith("script:") || it == "remote" }
                if (!encrypt && readable) {
                    Notice(NoticeTone.ATTENTION, modifier = Modifier.padding(horizontal = Measure.indent)) {
                        Text(
                            stringResource(R.string.backup_unencrypted_secrets),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
        FolioNote(stringResource(R.string.backup_file_note))
        Button(
            onClick = {
                onBackUpNow(
                    if (encrypt) passphrase.toCharArray() else null,
                    if (includeAppData) ticked else null,
                )
            },
            enabled = !encrypt || passphrasesMatch,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .semantics { contentDescription = Strings.get(R.string.backup_now_project_cd, projectTitle) },
        ) { Text(if (encrypt) stringResource(R.string.backup_encrypted_button) else stringResource(R.string.backup_now_button)) }

        message?.let {
            StatusLine(
                it, modifier = Modifier.padding(horizontal = Measure.indent),
                onDismissError = rememberClear { a -> a.backupController.clearMessage() },
            )
        }

        FolioHeading(stringResource(R.string.backup_restore_heading))
        FolioGroup {
            if (pendingRestore == null) {
                item {
                    FolioRow(
                        title = stringResource(R.string.choose_a_backup_file),
                        detail = stringResource(R.string.backup_restore_detail),
                        icon = Icons.Outlined.SettingsBackupRestore,
                        onClick = onChooseRestoreFile,
                        opens = true,
                    )
                }
                if (passphraseNeeded) {
                    item {
                        FolioBody {
                            PasswordField(
                                value = unlockPassphrase,
                                onValueChange = { unlockPassphrase = it },
                                label = stringResource(R.string.passphrase_for_this_backup),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { contentDescription = Strings.get(R.string.backup_passphrase_for_backup_cd) },
                            )
                            Button(
                                onClick = { onUnlockRestore(unlockPassphrase.toCharArray()) },
                                enabled = unlockPassphrase.isNotEmpty(),
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(stringResource(R.string.open_this_backup)) }
                        }
                    }
                }
            } else {
                item { FolioBody { RestoreSummary(staged = pendingRestore) } }
            }
        }
        if (pendingRestore != null) {
            RestoreAppData(
                items = appData.restoreItems,
                ticked = restoreTicked,
                onTicked = { restoreTicked = it },
                clash = clash,
                onClash = { clash = it },
            )
            FolioNote(stringResource(R.string.backup_restore_kept))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = Measure.indent),
            ) {
                Button(
                    onClick = { onAcceptRestore(restoreTicked, clash) },
                    modifier = Modifier.semantics {
                        contentDescription = Strings.get(R.string.backup_restore_over_cd)
                    },
                ) { Text(stringResource(R.string.restore)) }
                OutlinedButton(onClick = onDiscardRestore) { Text(stringResource(R.string.cancel)) }
            }
        }
        val installAgain = appData.installAgain
        if (appData.reinstall.isNotEmpty() && installAgain != null) {
            val names = appData.reinstall.take(3).joinToString(", ") +
                if (appData.reinstall.size > 3) " " + Strings.get(R.string.backup_and_more_names, appData.reinstall.size - 3) else ""
            Button(
                onClick = installAgain,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) { Text(stringResource(R.string.backup_install_again, names)) }
        }

        if (rollbackPoints.isNotEmpty()) {
            FolioHeading(stringResource(R.string.backup_kept_heading))
            FolioGroup {
                rollbackPoints.forEach { name ->
                    item { FolioRow(title = name, icon = Icons.Outlined.History) }
                }
            }
        }

        // The folder first, then the switch that needs it (device audit 2026-10-10): the switch
        // sat above "Choose a folder", disabled, with nothing beside it saying why.
        FolioHeading(stringResource(R.string.backup_scheduled_heading))
        FolioGroup {
            item {
                // The whole row chooses or changes the folder: a button beside the words
                // squeezed them into a narrow column on a phone.
                FolioRow(
                    title = scheduleFolder?.let { humanFolder(it) } ?: stringResource(R.string.backup_choose_folder),
                    detail = if (scheduleFolder == null) {
                        stringResource(R.string.backup_folder_cd)
                    } else {
                        stringResource(R.string.backup_goes_here)
                    },
                    icon = Icons.Outlined.Folder,
                    tone = if (scheduleFolder == null) FolioTone.PLAIN else FolioTone.ACCENT,
                    onClick = onChooseScheduleFolder,
                    opens = true,
                    describe = if (scheduleFolder == null) {
                        stringResource(R.string.backup_choose_folder_cd)
                    } else {
                        stringResource(R.string.backup_goes_to_change, humanFolder(scheduleFolder))
                    },
                )
            }
            item {
                FolioSwitchRow(
                    title = stringResource(R.string.back_up_automatically),
                    checked = scheduleEnabled,
                    onCheckedChange = onScheduleChanged,
                    enabled = scheduleFolder != null,
                    // Said plainly rather than implied: Android decides when this actually runs.
                    detail = if (scheduleFolder == null) {
                        stringResource(R.string.backup_choose_folder_first)
                    } else {
                        stringResource(R.string.backup_schedule_detail)
                    },
                    icon = Icons.Outlined.Schedule,
                    describe = stringResource(R.string.backup_auto_cd),
                )
            }
            item {
                FolioSwitchRow(
                    title = stringResource(R.string.encrypt_scheduled_backups),
                    checked = scheduleEncryption.enabled || askingSchedulePassphrase,
                    onCheckedChange = { on ->
                        if (on) {
                            askingSchedulePassphrase = true
                        } else {
                            askingSchedulePassphrase = false
                            schedulePassphrase = ""
                            scheduleConfirmation = ""
                            scheduleEncryption.onChange(null)
                        }
                    },
                    detail = if (askingSchedulePassphrase && !scheduleEncryption.enabled) {
                        stringResource(R.string.backup_choose_passphrase)
                    } else if (scheduleEncryption.enabled) {
                        stringResource(R.string.backup_schedule_on)
                    } else {
                        stringResource(R.string.backup_schedule_off)
                    },
                    icon = Icons.Outlined.Lock,
                    describe = stringResource(R.string.backup_encrypt_scheduled_cd),
                )
            }
            if (askingSchedulePassphrase) {
                item {
                    FolioBody {
                        Notice(NoticeTone.PROBLEM) {
                            Text(
                                stringResource(R.string.backup_schedule_passphrase_warning),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        PasswordField(
                            value = schedulePassphrase,
                            onValueChange = { schedulePassphrase = it },
                            label = stringResource(R.string.passphrase_for_scheduled_backups),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = Strings.get(R.string.backup_scheduled_passphrase_cd) },
                        )
                        PasswordField(
                            value = scheduleConfirmation,
                            onValueChange = { scheduleConfirmation = it },
                            label = stringResource(R.string.passphrase_again),
                            isError = scheduleConfirmation.isNotEmpty() && !schedulePassphrasesMatch,
                            supportingText = if (scheduleConfirmation.isNotEmpty() && !schedulePassphrasesMatch) {
                                stringResource(R.string.backup_passphrases_differ)
                            } else {
                                null
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = Strings.get(R.string.backup_scheduled_passphrase_again_cd) },
                        )
                        Button(
                            onClick = {
                                val chars = schedulePassphrase.toCharArray()
                                scheduleEncryption.onChange(chars)
                                chars.fill('\u0000')
                                schedulePassphrase = ""
                                scheduleConfirmation = ""
                                askingSchedulePassphrase = false
                            },
                            enabled = schedulePassphrasesMatch,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.encrypt_scheduled_backups)) }
                    }
                }
            }
        }
        lastRun?.let { FolioNote(it) }
    }
    }
}

/** What a restore would do, before it does it. */
@Composable
private fun RestoreSummary(staged: RestoreStaged.Ready) {
    Column(verticalArrangement = Arrangement.spacedBy(Measure.snug)) {
        run {
            Text(
                stringResource(R.string.backup_of_project, staged.manifest.projectTitle),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(bottom = Measure.snug),
            )
            Text(
                pluralStringResource(
                    R.plurals.backup_taken,
                    staged.manifest.files.size,
                    staged.manifest.createdAt,
                    staged.manifest.files.size,
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(staged.diff.describe(), style = MaterialTheme.typography.bodyMedium)

            // The list that matters most: files that exist now and are not in the backup.
            if (staged.diff.removed.isNotEmpty()) {
                MessageBox(
                    stringResource(R.string.backup_files_left_out),
                    kind = NoticeKind.ERROR,
                )
                staged.diff.removed.take(REMOVED_SHOWN).forEach {
                    Text(stringResource(R.string.backup_bullet, it), style = MaterialTheme.typography.bodySmall)
                }
                if (staged.diff.removed.size > REMOVED_SHOWN) {
                    Text(
                        stringResource(R.string.backup_and_more, staged.diff.removed.size - REMOVED_SHOWN),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (staged.diff.changed.isNotEmpty()) {
                Text(stringResource(R.string.replaced), style = MaterialTheme.typography.bodySmall)
                staged.diff.changed.take(REMOVED_SHOWN).forEach {
                    Text(stringResource(R.string.backup_bullet, it), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private const val REMOVED_SHOWN = 5

/** What the Backup screen needs to offer app data: what can go in, and what a chosen backup holds. */
data class AppDataUi(
    /** Catalogue plugins the last restore listed; offered for installing again. */
    val reinstall: List<String> = emptyList(),
    /** Starts installing [reinstall]; null where this edition cannot download plugins. */
    val installAgain: (() -> Unit)? = null,
    val available: List<AppDataItem> = emptyList(),
    val restoreItems: List<RestoreItem> = emptyList(),
)

/** One line of either checklist, so the two share their layout. */
private class AppDataRow(
    val key: String,
    val group: AppDataGroup,
    val title: String,
    val detail: String,
    /** False for a line that is only information: no checkbox. */
    val selectable: Boolean,
)

private fun AppDataItem.asRow() = AppDataRow(
    key, group, title,
    listOf(detail, bytes.takeIf { it > 0 }?.let { formatBytes(it) }.orEmpty()).filter { it.isNotEmpty() }
        .joinToString(" · "),
    selectable,
)

private fun RestoreItem.asRow() = AppDataRow(
    key, group, title,
    listOf(
        detail,
        when (status) {
            RestoreStatus.CLASH -> Strings.get(R.string.restore_already_here)
            RestoreStatus.REPLACES -> Strings.get(R.string.restore_replaces)
            else -> ""
        },
    ).filter { it.isNotEmpty() }.joinToString(" · "),
    selectable,
)

/** Whether a restore ticks this item by itself: new things, but never code or a server address. */
private fun RestoreItem.startsTicked() =
    selectable && status == RestoreStatus.NEW && group != AppDataGroup.SCRIPTS && group != AppDataGroup.REMOTE

/** The headings app data is grouped under, in the order shown, with the groups each one holds. */
private val SECTIONS = listOf(
    Strings.get(R.string.restore_group_templates) to setOf(AppDataGroup.TEMPLATES),
    Strings.get(R.string.restore_group_entry_files) to setOf(AppDataGroup.ENTRY_FILES),
    Strings.get(R.string.restore_group_share_rules) to setOf(AppDataGroup.SHARE_RULES),
    Strings.get(R.string.restore_group_plugins) to setOf(AppDataGroup.PLUGINS),
    Strings.get(R.string.restore_group_catalogue) to setOf(AppDataGroup.CATALOGUE),
    Strings.get(R.string.restore_group_scripts) to setOf(AppDataGroup.SCRIPTS),
    Strings.get(R.string.restore_group_preferences) to setOf(AppDataGroup.PREFERENCES, AppDataGroup.COLOUR),
    Strings.get(R.string.restore_group_remote) to setOf(AppDataGroup.REMOTE),
)

/** More items than this in a kind and it starts folded, with how many are ticked in its heading. */
private const val FOLD_ABOVE = 5

/**
 * [rows] under a heading for each kind, each kind in its own group, with a way to tick or clear a kind at once.
 * A long kind (many templates or scripts) starts folded, so the page stays short; its heading says how many of
 * its items are ticked.
 */
@Composable
private fun AppDataSections(rows: List<AppDataRow>, ticked: Set<String>, onTicked: (Set<String>) -> Unit) {
    SECTIONS.forEach { (title, groups) ->
        val inSection = rows.filter { it.group in groups }
        if (inSection.isEmpty()) return@forEach
        val choosable = inSection.filter { it.selectable }.map { it.key }
        val allTicked = choosable.isNotEmpty() && choosable.all { it in ticked }
        val folds = inSection.size > FOLD_ABOVE
        var open by rememberSaveable(title) { mutableStateOf(!folds) }
        val tickAll: @Composable () -> Unit = {
            OutlinedButton(
                onClick = { onTicked(if (allTicked) ticked - choosable.toSet() else ticked + choosable) },
                modifier = Modifier.semantics {
                    contentDescription = if (allTicked) Strings.get(R.string.restore_clear_all_cd, title) else Strings.get(R.string.restore_tick_all_cd, title)
                },
            ) { Text(if (allTicked) stringResource(R.string.restore_none) else stringResource(R.string.restore_all)) }
        }
        if (folds) {
            FolioToggleHeading(
                text = title,
                count = stringResource(R.string.restore_count_of, choosable.count { it in ticked }, inSection.size),
                expanded = open,
                onToggle = { open = !open },
            )
        } else {
            FolioHeading(title, trailing = if (choosable.size > 1) tickAll else null)
        }
        if (!open) return@forEach
        if (folds && choosable.size > 1) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Measure.indent), horizontalArrangement = Arrangement.End) {
                tickAll()
            }
        }
        FolioGroup {
            inSection.forEach { row ->
                item {
                    if (row.selectable) {
                        FolioCheckRow(
                            title = row.title,
                            checked = row.key in ticked,
                            onCheckedChange = { on -> onTicked(if (on) ticked + row.key else ticked - row.key) },
                            detail = row.detail.ifEmpty { null },
                        )
                    } else {
                        FolioRow(title = row.title, detail = row.detail.ifEmpty { null })
                    }
                }
            }
        }
    }
}

/** What a restore would bring back besides the ledger, each kind together, and how a clash is settled. */
@Composable
private fun RestoreAppData(
    items: List<RestoreItem>,
    ticked: Set<String>,
    onTicked: (Set<String>) -> Unit,
    clash: Clash,
    onClash: (Clash) -> Unit,
) {
    if (items.isEmpty()) return
    FolioHeading(stringResource(R.string.backup_app_data_heading))
    AppDataSections(items.map { it.asRow() }, ticked, onTicked)
    if (items.any { it.status == RestoreStatus.CLASH }) {
        FolioNote(stringResource(R.string.backup_clash_note))
        Column(Modifier.selectableGroup().padding(horizontal = Measure.indent)) {
            Clash.entries.forEach { option ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .selectable(selected = clash == option, role = Role.RadioButton) { onClash(option) },
                ) {
                    RadioButton(selected = clash == option, onClick = null)
                    Text(option.label, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
    if (items.any { it.group == AppDataGroup.SCRIPTS }) {
        FolioNote(stringResource(R.string.backup_scripts_note))
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1e6)
    bytes >= 1_000 -> "${bytes / 1000} KB"
    else -> "$bytes B"
}
