package io.github.pintofi.beanbook.app

import io.github.pintofi.beanbook.app.github.GitHubSyncUiState

/** What the + menu's sync row should say about the configured GitHub sync. */
internal enum class TopBarSyncStatus {
    SYNCING,
    FAILED,
    CHECKING,
    NOT_SYNCED,
    BEHIND,
    UP_TO_DATE,
    CHECK_FAILED,
    UNKNOWN,
}

/** What tapping the + menu's sync row does. */
internal enum class TopBarSyncAction {
    NONE,
    SYNC,
    REFRESH,
}

/**
 * Reduces the sync controller state to the one status shown in the + menu.
 *
 * A failed sync wins over a background status refresh so the retry stays reachable; while
 * either operation is running, that operation is the status. Cloud comparison only happens
 * after a local manifest exists, so a first sync is never mistaken for "up to date".
 */
internal fun topBarSyncStatus(state: GitHubSyncUiState): TopBarSyncStatus = when {
    state.running -> TopBarSyncStatus.SYNCING
    state.error != null -> TopBarSyncStatus.FAILED
    state.statusLoading -> TopBarSyncStatus.CHECKING
    state.lastSyncedTree == null -> TopBarSyncStatus.NOT_SYNCED
    state.cloudHeadTreeSha == null ->
        if (state.statusError != null) TopBarSyncStatus.CHECK_FAILED else TopBarSyncStatus.UNKNOWN
    state.cloudHeadTreeSha != state.lastSyncedTree -> TopBarSyncStatus.BEHIND
    else -> TopBarSyncStatus.UP_TO_DATE
}

internal fun topBarSyncAction(state: GitHubSyncUiState): TopBarSyncAction = when (topBarSyncStatus(state)) {
    TopBarSyncStatus.FAILED,
    TopBarSyncStatus.NOT_SYNCED,
    TopBarSyncStatus.BEHIND -> TopBarSyncAction.SYNC
    TopBarSyncStatus.CHECK_FAILED,
    TopBarSyncStatus.UNKNOWN -> TopBarSyncAction.REFRESH
    TopBarSyncStatus.SYNCING,
    TopBarSyncStatus.CHECKING,
    TopBarSyncStatus.UP_TO_DATE -> TopBarSyncAction.NONE
}

/** Timestamp of the newest cloud commit fetched for the status check, if any. */
internal fun topBarCloudUpdatedAtMs(state: GitHubSyncUiState): Long? =
    state.recentCommits.maxOfOrNull { it.committedAtEpochMs }

/** How recent the newest cloud commit is, bucketed for the compact + menu subtitle. */
internal sealed interface TopBarSyncAge {
    data object JustNow : TopBarSyncAge
    data class Minutes(val value: Long) : TopBarSyncAge
    data class Hours(val value: Long) : TopBarSyncAge
    data class Date(val epochMs: Long) : TopBarSyncAge
}

internal fun topBarSyncAge(updatedAtMs: Long?, nowMs: Long): TopBarSyncAge? {
    if (updatedAtMs == null) return null
    val elapsed = (nowMs - updatedAtMs).coerceAtLeast(0L)
    return when {
        elapsed < 60_000L -> TopBarSyncAge.JustNow
        elapsed < 3_600_000L -> TopBarSyncAge.Minutes(elapsed / 60_000L)
        elapsed < 86_400_000L -> TopBarSyncAge.Hours(elapsed / 3_600_000L)
        else -> TopBarSyncAge.Date(updatedAtMs)
    }
}