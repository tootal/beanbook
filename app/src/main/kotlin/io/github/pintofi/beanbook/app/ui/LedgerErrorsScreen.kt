package io.github.pintofi.beanbook.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.core.domain.LedgerError
import io.github.pintofi.beanbook.core.domain.LedgerSnapshot
import io.github.pintofi.beanbook.app.ui.theme.BeanbookShape

/**
 * Every problem Beancount reported while loading the ledger, in one place.
 *
 * The top bar's health line can only carry a count. Errors attached to entries used to be
 * visible only as marks in the Journal and loose errors only in the Journal banner, so a
 * person seeing "1 error" had nowhere to read what it actually said. This page lists all of
 * them (and report extensions Fava could not import) with the source position and the full
 * message, reachable from the top bar's error button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LedgerErrorsScreen(
    ledger: LedgerSnapshot,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val errors = ledger.errors
    val extensions = remember(ledger.extensionHealth) {
        ledger.extensionHealth.filterValues { it != null }.toSortedMap()
    }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
                title = {
                    Text(
                        stringResource(R.string.error_page_title),
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    val backCd = stringResource(R.string.back_cd)
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.semantics { contentDescription = backCd },
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (errors.isEmpty() && extensions.isEmpty()) {
                item {
                    EmptyState(
                        title = stringResource(R.string.error_page_empty_title),
                        detail = stringResource(R.string.error_page_empty_detail),
                    )
                }
            } else {
                item(key = "summary") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (errors.isNotEmpty()) {
                            Text(
                                pluralStringResource(R.plurals.error_page_error_count, errors.size, errors.size),
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Text(
                            stringResource(R.string.error_page_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                itemsIndexed(
                    errors,
                    key = { index, error -> "error:$index:${error.file}:${error.line}:${error.type}" },
                ) { index, error ->
                    ErrorCard(index + 1, error)
                }
                if (extensions.isNotEmpty()) {
                    item(key = "extensions-heading") {
                        Text(
                            stringResource(R.string.error_page_extensions_heading),
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    items(
                        extensions.entries.toList(),
                        key = { "extension:${it.key}" },
                    ) { entry ->
                        ExtensionErrorCard(entry.key, entry.value)
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorCard(index: Int, error: LedgerError) {
    Surface(
        shape = BeanbookShape.notice,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        SelectionContainer {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        index.toString(),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        error.position ?: stringResource(R.string.error_page_no_location),
                        style = MaterialTheme.typography.titleSmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                Text(
                    error.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (error.type.isNotBlank()) {
                    Text(
                        stringResource(R.string.error_page_type, error.type),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExtensionErrorCard(module: String, reason: String?) {
    Surface(
        shape = BeanbookShape.notice,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        SelectionContainer {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    module,
                    style = MaterialTheme.typography.titleSmall,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    reason ?: stringResource(R.string.error_page_extension_reason_missing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}