package io.github.pintofi.beanbook.app.ui

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import io.github.pintofi.beanbook.app.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.dp
import io.github.pintofi.beanbook.core.data.ProjectSummary
import io.github.pintofi.beanbook.core.data.TrashedProject
import io.github.pintofi.beanbook.app.ui.theme.Measure
import io.github.pintofi.beanbook.app.ui.theme.readableMeasureCentred
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import io.github.pintofi.beanbook.core.data.ProjectRename
import androidx.compose.material.icons.outlined.DriveFolderUpload
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Output
import androidx.compose.material.icons.outlined.Tune

/** The trash as the project list needs it: what is in it, and what can be done to it. */
class ProjectTrash(
    val items: List<TrashedProject> = emptyList(),
    val onRestore: (String) -> Unit = {},
    val onDeleteForever: (String) -> Unit = {},
    val onEmpty: () -> Unit = {},
)

/** The trash wired to [ProjectsState]; [onRestored] is told the id of a project that came back. */
fun io.github.pintofi.beanbook.app.engine.ProjectsState.trashUi(
    items: List<TrashedProject>,
    onRestored: (String) -> Unit = {},
) = ProjectTrash(
    items = items,
    onRestore = { folder -> restore(folder, onRestored) },
    onDeleteForever = { folder -> deleteForever(folder) },
    onEmpty = { emptyTrash() },
)

/**
 * The project list. Shows enough to recognise a ledger without opening it, and never waits
 * on the engine to draw.
 *
 * Folios, in the order a person needs them: the projects there are, a new
 * one, one brought in from elsewhere, and what can be done with the open one. "New project" has
 * a heading of its own: the field used to sit under "The open project" and read as part of it
 * (device audit 2026-10-10).
 */
@Composable
fun ProjectPickerScreen(
    projects: List<ProjectSummary>,
    activeId: String?,
    onOpen: (String) -> Unit,
    onCreateNew: (String) -> Unit,
    onOpenFolder: () -> Unit,
    onOpenArchive: () -> Unit,
    onExport: () -> Unit,
    onDelete: (String) -> Unit,
    modifier: Modifier = Modifier,
    onRename: (String, String) -> Unit = { _, _ -> },
    onOpenBottomTabs: (() -> Unit)? = null,
    busyMessage: String? = null,
    trash: ProjectTrash = ProjectTrash(),
) {
    var pendingDelete by remember { mutableStateOf<ProjectSummary?>(null) }
    var pendingRename by remember { mutableStateOf<ProjectSummary?>(null) }
    var newTitle by remember { mutableStateOf("") }

    Column(modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        FolioPage(modifier = Modifier.readableMeasureCentred()) {
            busyMessage?.let { StatusLine(it, modifier = Modifier.padding(horizontal = Measure.indent)) }

            FolioHeading(stringResource(R.string.your_ledgers))
            FolioGroup {
                projects.forEach { project ->
                    item {
                        val open = project.id == activeId
                        val describe = project.describeHere()
                        FolioRow(
                            title = project.title,
                            detail = if (open) stringResource(R.string.open_now_detail, describe) else describe,
                            icon = if (open) Icons.Filled.FolderOpen else Icons.Outlined.Folder,
                            tone = if (open) FolioTone.ACCENT else FolioTone.PLAIN,
                            onClick = { onOpen(project.id) },
                            describe = if (open) {
                                stringResource(R.string.open_ledger_active_cd, project.title, describe)
                            } else {
                                stringResource(R.string.open_ledger_cd, project.title, describe)
                            },
                        ) {
                            // An icon, not a second text button of the same weight as the row's
                            // own action (audit): deleting is the rare choice, and it asks first.
                            val renameCd = stringResource(R.string.rename_ledger_cd, project.title)
                            IconButton(
                                onClick = { pendingRename = project },
                                modifier = Modifier.semantics { contentDescription = renameCd },
                            ) {
                                Icon(
                                    Icons.Outlined.Edit,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            val deleteCd = stringResource(R.string.delete_ledger_cd, project.title)
                            IconButton(
                                onClick = { pendingDelete = project },
                                modifier = Modifier.semantics { contentDescription = deleteCd },
                            ) {
                                Icon(
                                    Icons.Outlined.Delete,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            FolioHeading(stringResource(R.string.new_ledger))
            FolioGroup {
                item {
                    FolioBody {
                        OutlinedTextField(
                            value = newTitle,
                            onValueChange = { newTitle = it },
                            label = { Text(stringResource(R.string.name)) },
                            placeholder = { Text(stringResource(R.string.household)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val setUpCd = stringResource(R.string.set_up_new_ledger_cd)
                        Button(
                            onClick = { onCreateNew(newTitle); newTitle = "" },
                            enabled = newTitle.isNotBlank(),
                            modifier = Modifier.semantics { contentDescription = setUpCd },
                        ) { Text(stringResource(R.string.set_it_up)) }
                    }
                }
            }
            FolioNote(stringResource(R.string.new_ledger_note))

            FolioHeading(stringResource(R.string.bring_one_in))
            FolioGroup {
                item {
                    FolioRow(
                        title = stringResource(R.string.select_your_beancount_file),
                        detail = stringResource(R.string.import_row_detail),
                        icon = Icons.Outlined.DriveFolderUpload,
                        onClick = onOpenFolder,
                        opens = true,
                    )
                }
                item {
                    FolioRow(
                        title = stringResource(R.string.restore_a_backup_bcaz),
                        detail = stringResource(R.string.onboarding_restore_detail),
                        icon = Icons.Outlined.FolderZip,
                        onClick = onOpenArchive,
                        opens = true,
                    )
                }
            }

            TrashSection(trash)

            if (activeId != null) {
                FolioHeading(stringResource(R.string.the_open_ledger))
                FolioGroup {
                    if (onOpenBottomTabs != null) {
                        item {
                            val title = stringResource(R.string.more_section_default_report)
                            val detail = stringResource(R.string.more_desc_default_report)
                            FolioRow(
                                title = title,
                                detail = detail,
                                icon = Icons.Outlined.Tune,
                                onClick = onOpenBottomTabs,
                                opens = true,
                                describe = stringResource(R.string.chrome_nav_cd, title, detail),
                            )
                        }
                    }
                    item {
                        FolioRow(
                            title = stringResource(R.string.export_a_copy),
                            detail = stringResource(R.string.export_copy_detail),
                            icon = Icons.Outlined.Output,
                            onClick = onExport,
                            describe = stringResource(R.string.export_copy_cd),
                        )
                    }
                }
            }
        }
    }


    pendingRename?.let { project ->
        RenameDialog(
            project = project,
            onRename = { title ->
                onRename(project.id, title)
                pendingRename = null
            },
            onDismiss = { pendingRename = null },
        )
    }

    // Invariant 7: a destructive action names its exact scope, and this one is reversible —
    // the files move to the trash rather than being deleted.
    pendingDelete?.let { project ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            icon = {
                Icon(Icons.Outlined.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            },
            title = { Text(stringResource(R.string.delete_ledger_title, project.title)) },
            text = {
                Text(pluralStringResource(R.plurals.ledger_trash_body, project.fileCount, project.fileCount))
            },
            confirmButton = {
                androidx.compose.material3.Button(
                    onClick = {
                        onDelete(project.id)
                        pendingDelete = null
                    },
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text(stringResource(R.string.move_to_trash)) }
            },
            dismissButton = {
                OutlinedButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.keep_it)) }
            },
        )
    }
}

/** Asks for a project's new name. The folder, the id and everything keyed by them stay as they are. */
@Composable
private fun RenameDialog(project: ProjectSummary, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    var title by remember(project.id) { mutableStateOf(project.title) }
    val problem = ProjectRename.problemWith(title)
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
        title = { Text(stringResource(R.string.rename_ledger_title, project.title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Measure.gap)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.name)) },
                    singleLine = true,
                    isError = problem != null && title.isNotEmpty(),
                    supportingText = { problem?.takeIf { title.isNotEmpty() }?.let { Text(it) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.rename_writes_title_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(onClick = { onRename(title) }, enabled = problem == null) { Text(stringResource(R.string.rename)) }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * The mark, the name, and one sentence.
 *
 * The icon is rebuilt from its two layers rather than loaded, because `painterResource`
 * cannot take the `AdaptiveIconDrawable` that `@mipmap/ic_launcher` resolves to, and the
 * foreground is a 108dp drawable whose visible area is the central 72 — the same reason and
 * the same arithmetic as the About screen.
 */
@Composable
internal fun WelcomeHeader(mark: @Composable () -> Unit = { BeanbookMark(size = 72.dp) }) {
    // Left-aligned, like every other page in the app. Centred type is what a marketing
    // splash does; this is the first page of a ledger, and a ledger has a margin.
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Measure.gap),
    ) {
        // The same warm tile as the launcher icon, so the app names itself with one mark
        // from the first page to the about page.
        mark()
        Text(stringResource(R.string.beanbook), style = MaterialTheme.typography.displaySmall)
        Text(
            stringResource(R.string.welcome_tagline),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * What the app does, before asking for anything.
 *
 * The screen used to open on two cards headed "Open an existing project" and "Start a new
 * project", which asks a decision of somebody who has not been told what they are deciding
 * about. These four lines are the answer, and they are deliberately **facts rather than
 * claims**: each one is either a property of the file format or something the app provably
 * does, so none of it is marketing that a user could later find untrue.
 *
 * No illustrations and no screenshots of itself. The audience keeps books in a text editor;
 * a carousel of stock imagery would be the wrong register, and a tour of screens they have
 * not reached yet teaches nothing they can act on.
 */
@Composable
internal fun WhatThisIs() {
    // Four facts hung off one rule, separated by hairlines: the same page the app uses for
    // everything it states, so the first screen already teaches the second.
    RuledColumn {
        Highlight(
            stringResource(R.string.welcome_plain_text_title),
            stringResource(R.string.welcome_plain_text_detail),
        )
        LedgerHairline()
        Highlight(
            stringResource(R.string.welcome_beancount_fava_title),
            stringResource(R.string.welcome_beancount_fava_detail),
        )
        LedgerHairline()
        Highlight(
            stringResource(R.string.welcome_offline_title),
            stringResource(R.string.privacy_highlight),
        )
        LedgerHairline()
        Highlight(
            stringResource(R.string.welcome_receipts_title),
            stringResource(R.string.welcome_receipts_detail),
        )
    }
}

/** One capability: a claim, and the detail under it. */
@Composable
internal fun Highlight(title: String, detail: String) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Measure.tight),
        // One description for the pair. Read separately a screen reader announces a heading
        // and then an orphaned sentence.
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Measure.gap)
            .semantics(mergeDescendants = true) { contentDescription = "$title. $detail" },
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(
            detail,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun describeBytes(bytes: Long): String = when {
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1e6)
    bytes >= 1_000 -> "${bytes / 1000} KB"
    else -> "$bytes B"
}

/**
 * "3 files · 12 KB" in the reader's language. The one in core-data is English only, and these
 * two screens are the only places that show it.
 */
@Composable
private fun ProjectSummary.describeHere(): String =
    pluralStringResource(R.plurals.project_files_size, fileCount, fileCount, describeBytes(totalBytes))

@Composable
private fun TrashedProject.describeHere(): String =
    pluralStringResource(R.plurals.project_files_size, fileCount, fileCount, describeBytes(totalBytes))

private fun trashedOn(millis: Long): String =
    java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()

/**
 * Deleted projects: put one back, delete one for good, or empty the lot. Shown on the project
 * list and, when there are no projects at all, on the Add a ledger page, so that deleting the
 * only project is never a one-way door. Draws nothing when the trash is empty.
 */
@Composable
internal fun TrashSection(trash: ProjectTrash) {
    var pendingForever by remember { mutableStateOf<TrashedProject?>(null) }
    var confirmEmpty by remember { mutableStateOf(false) }

    if (trash.items.isNotEmpty()) {
        val total = trash.items.sumOf { it.totalBytes }
        FolioHeading(stringResource(R.string.trash))
        FolioGroup {
            trash.items.forEach { item ->
                item {
                    val describe = item.describeHere()
                    FolioRow(
                        title = item.title,
                        // A no-break space before the unit: when the line has to wrap, "799 B" moves down whole.
                        detail = stringResource(R.string.trashed_on_detail, trashedOn(item.trashedAt), describe)
                            .replace(Regex(" (B|KB|MB)$"), "\u00a0$1"),
                        icon = Icons.Outlined.Folder,
                        onClick = { trash.onRestore(item.folder) },
                        describe = stringResource(R.string.restore_ledger_cd, item.title, describe),
                    ) {
                        val deleteForeverCd = stringResource(R.string.delete_forever_cd, item.title)
                        IconButton(
                            onClick = { pendingForever = item },
                            modifier = Modifier.semantics { contentDescription = deleteForeverCd },
                        ) {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
            item {
                FolioRow(
                    title = stringResource(R.string.empty_the_trash),
                    detail = pluralStringResource(
                        R.plurals.empty_trash_detail,
                        trash.items.size,
                        trash.items.size,
                        describeBytes(total),
                    ),
                    icon = Icons.Outlined.Delete,
                    tone = FolioTone.PLAIN,
                    onClick = { confirmEmpty = true },
                    describe = stringResource(R.string.empty_trash_cd, trash.items.size, describeBytes(total)),
                )
            }
        }
        FolioNote(stringResource(R.string.trash_note))
    }

    pendingForever?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingForever = null },
            title = { Text(stringResource(R.string.delete_forever_title, item.title)) },
            text = {
                Text(
                    pluralStringResource(
                        R.plurals.ledger_delete_body,
                        item.fileCount,
                        item.fileCount,
                        describeBytes(item.totalBytes),
                    ),
                )
            },
            confirmButton = {
                androidx.compose.material3.Button(
                    onClick = { trash.onDeleteForever(item.folder); pendingForever = null },
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text(stringResource(R.string.delete_for_good)) }
            },
            dismissButton = { OutlinedButton(onClick = { pendingForever = null }) { Text(
                stringResource(R.string.keep_it),
            ) } },
        )
    }

    if (confirmEmpty) {
        val names = trash.items.joinToString(", ") { "\"${it.title}\"" }
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text(stringResource(R.string.empty_the_trash_2)) },
            text = {
                val files = trash.items.sumOf { it.fileCount }
                Text(
                    pluralStringResource(
                        R.plurals.trash_empty_body,
                        files,
                        names,
                        files,
                        describeBytes(trash.items.sumOf { it.totalBytes }),
                    ),
                )
            },
            confirmButton = {
                androidx.compose.material3.Button(
                    onClick = { trash.onEmpty(); confirmEmpty = false },
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text(stringResource(R.string.empty_the_trash)) }
            },
            dismissButton = { OutlinedButton(onClick = { confirmEmpty = false }) { Text(
                stringResource(R.string.keep_them),
            ) } },
        )
    }
}
