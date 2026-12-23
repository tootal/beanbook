package io.github.pintofi.beanbook.app.ui

import android.os.StatFs
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Inventory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.pintofi.beanbook.app.BeancountApplication
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.ui.theme.Measure
import io.github.pintofi.beanbook.app.ui.theme.readableMeasureCentred
import io.github.pintofi.beanbook.core.data.StorageUsage
import io.github.pintofi.beanbook.core.data.StorageUsageReader
import io.github.pintofi.beanbook.core.data.formatStorageBytes
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What Beanbook keeps on this device: the phone's overall storage, the app's own data, each
 * ledger's size, and what can safely be cleared.
 *
 * Sizes are measured from the filesystem off the main thread when the page opens and again after
 * a cleanup. The installed APK is deliberately not included: its size belongs to the package
 * manager, while everything here is app-private data the person can reason about or clear.
 */
@Composable
fun StorageScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = context.applicationContext as? BeancountApplication ?: return
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmingDocuments by remember { mutableStateOf(false) }

    val usage by produceState<StorageUsage?>(null, refresh) {
        value = withContext(Dispatchers.IO) {
            val stat = StatFs(app.filesDir.path)
            val total = stat.totalBytes
            val free = stat.availableBytes
            runCatching {
                StorageUsageReader.measure(
                    workspace = app.workspace,
                    cacheDir = app.cacheDir,
                    registry = app.registry,
                    activeProjectId = app.registry.activeProjectId(),
                    deviceTotalBytes = total,
                    deviceFreeBytes = free,
                )
            }.getOrElse {
                StorageUsage(0, 0, 0, 0, 0, emptyList(), total, free)
            }
        }
    }

    fun runClearing(clear: () -> Long) {
        if (busy) return
        busy = true
        scope.launch {
            val freed = withContext(Dispatchers.IO) { runCatching(clear).getOrNull() }
            busy = false
            message = if (freed != null) {
                context.getString(R.string.storage_cleared, formatStorageBytes(freed))
            } else {
                context.getString(R.string.storage_clear_failed)
            }
            refresh += 1
        }
    }

    if (confirmingDocuments) {
        AlertDialog(
            onDismissRequest = { confirmingDocuments = false },
            title = { Text(stringResource(R.string.storage_clear_documents_title)) },
            text = { Text(stringResource(R.string.storage_clear_documents_text)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingDocuments = false
                        runClearing { StorageUsageReader.clearDeletedDocuments(app.workspace) }
                    },
                ) {
                    Text(
                        stringResource(R.string.storage_clear_documents_confirm),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDocuments = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    Column(modifier = modifier.verticalScroll(rememberScrollState())) {
        FolioPage(modifier = Modifier.readableMeasureCentred()) {
            val current = usage
            if (current == null) {
                FolioGroup {
                    item {
                        FolioBody {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(Measure.gap),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                Text(
                                    stringResource(R.string.storage_computing),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            } else {
                StorageOverview(current)
                message?.let { StatusLine(it) }
                FolioHeading(stringResource(R.string.storage_breakdown_heading))
                FolioGroup {
                    item {
                        FolioRow(
                            title = stringResource(R.string.storage_ledgers),
                            detail = if (current.ledgers.isEmpty()) {
                                stringResource(R.string.storage_ledgers_none)
                            } else {
                                stringResource(
                                    R.string.storage_ledgers_detail,
                                    current.ledgers.size,
                                    formatStorageBytes(current.ledgers.sumOf { it.ledgerBytes }),
                                    formatStorageBytes(current.ledgers.sumOf { it.documentBytes }),
                                )
                            },
                            icon = Icons.Filled.FolderOpen,
                            tone = FolioTone.ACCENT,
                            trailing = {
                                Text(
                                    formatStorageBytes(current.ledgersBytes),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            },
                        )
                    }
                    item {
                        FolioRow(
                            title = stringResource(R.string.storage_cache),
                            detail = stringResource(
                                R.string.storage_cache_detail,
                                formatStorageBytes(current.cacheBytes),
                            ),
                            icon = Icons.Filled.Refresh,
                            trailing = {
                                TextButton(
                                    onClick = { runClearing { StorageUsageReader.clearCaches(app.workspace, app.cacheDir) } },
                                    enabled = !busy && current.cacheBytes > 0L,
                                ) {
                                    Text(stringResource(R.string.clear))
                                }
                            },
                        )
                    }
                    item {
                        FolioRow(
                            title = stringResource(R.string.storage_deleted_documents),
                            detail = stringResource(
                                R.string.storage_deleted_documents_detail,
                                formatStorageBytes(current.deletedDocumentBytes),
                            ),
                            icon = Icons.Filled.Delete,
                            trailing = {
                                TextButton(
                                    onClick = { confirmingDocuments = true },
                                    enabled = !busy && current.deletedDocumentBytes > 0L,
                                ) {
                                    Text(stringResource(R.string.clear))
                                }
                            },
                        )
                    }
                    item {
                        FolioRow(
                            title = stringResource(R.string.storage_other),
                            detail = stringResource(
                                R.string.storage_other_detail,
                                formatStorageBytes(current.otherBytes),
                            ),
                            icon = Icons.Filled.Inventory,
                            trailing = {
                                Text(
                                    formatStorageBytes(current.otherBytes),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            },
                        )
                    }
                }
                if (current.ledgers.isNotEmpty()) {
                    FolioHeading(stringResource(R.string.storage_ledgers_heading))
                    FolioGroup {
                        current.ledgers.forEach { ledger ->
                            item {
                                FolioRow(
                                    title = ledger.title,
                                    detail = stringResource(
                                        if (ledger.active) {
                                            R.string.storage_ledger_detail_active
                                        } else {
                                            R.string.storage_ledger_detail
                                        },
                                        ledger.fileCount,
                                        formatStorageBytes(ledger.ledgerBytes),
                                        formatStorageBytes(ledger.documentBytes),
                                    ),
                                    trailing = {
                                        Text(
                                            formatStorageBytes(ledger.totalBytes),
                                            style = MaterialTheme.typography.titleMedium,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
                FolioNote(stringResource(R.string.storage_note))
            }
        }
    }
}

@Composable
private fun StorageOverview(usage: StorageUsage) {
    val scheme = MaterialTheme.colorScheme
    FolioGroup {
        item {
            FolioBody {
                Text(
                    stringResource(R.string.storage_phone_heading),
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                )
                Text(
                    stringResource(
                        R.string.storage_phone_used,
                        formatStorageBytes(usage.deviceUsedBytes),
                        formatStorageBytes(usage.deviceTotalBytes),
                    ),
                    style = MaterialTheme.typography.titleMedium,
                )
                val fraction = if (usage.deviceTotalBytes > 0L) {
                    (usage.deviceUsedBytes.toDouble() / usage.deviceTotalBytes).coerceIn(0.0, 1.0).toFloat()
                } else {
                    0f
                }
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = scheme.primary,
                    trackColor = scheme.surfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Legend(scheme.primary, stringResource(R.string.storage_phone_legend_used))
                    Legend(
                        scheme.outlineVariant,
                        stringResource(R.string.storage_phone_legend_free, formatStorageBytes(usage.deviceFreeBytes)),
                    )
                }
                HorizontalDivider(color = scheme.outlineVariant)
                Text(
                    stringResource(R.string.storage_beanbook_data),
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                )
                Text(
                    formatStorageBytes(usage.dataBytes),
                    style = MaterialTheme.typography.headlineMedium,
                )
                val share = if (usage.deviceTotalBytes > 0L) {
                    String.format(Locale.US, "%.2f%%", usage.dataBytes * 100.0 / usage.deviceTotalBytes)
                } else {
                    String.format(Locale.US, "%.2f%%", 0.0)
                }
                Text(
                    stringResource(R.string.storage_share_of_phone, share),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Legend(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(color, CircleShape),
        )
        Spacer(Modifier.width(Measure.snug))
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}