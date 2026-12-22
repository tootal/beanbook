package io.github.pintofi.beanbook.app

import io.github.pintofi.beanbook.app.github.GitHubSyncUiState
import io.github.pintofi.beanbook.core.data.github.GitHubCommitSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TopBarSyncTest {
    @Test fun unconfiguredStateStillMapsToFirstSyncRow() {
        assertEquals(TopBarSyncStatus.NOT_SYNCED, topBarSyncStatus(GitHubSyncUiState()))
        assertEquals(TopBarSyncAction.SYNC, topBarSyncAction(GitHubSyncUiState()))
    }

    @Test fun syncInProgressWinsOverOtherFields() {
        val state = GitHubSyncUiState(
            running = true,
            error = "earlier failure",
            lastSyncedTree = "a",
            cloudHeadTreeSha = "b",
        )
        assertEquals(TopBarSyncStatus.SYNCING, topBarSyncStatus(state))
        assertEquals(TopBarSyncAction.NONE, topBarSyncAction(state))
    }

    @Test fun failedSyncOffersRetryEvenWhenCloudIsBehind() {
        val state = GitHubSyncUiState(
            error = "network down",
            lastSyncedTree = "a",
            cloudHeadTreeSha = "b",
        )
        assertEquals(TopBarSyncStatus.FAILED, topBarSyncStatus(state))
        assertEquals(TopBarSyncAction.SYNC, topBarSyncAction(state))
    }

    @Test fun checkingCloudShowsProgressWithoutAnAction() {
        val state = GitHubSyncUiState(
            statusLoading = true,
            lastSyncedTree = "a",
            cloudHeadTreeSha = "b",
        )
        assertEquals(TopBarSyncStatus.CHECKING, topBarSyncStatus(state))
        assertEquals(TopBarSyncAction.NONE, topBarSyncAction(state))
    }

    @Test fun firstSyncOffersSyncBeforeCloudIsChecked() {
        val state = GitHubSyncUiState(lastSyncedTree = null, cloudHeadTreeSha = null)
        assertEquals(TopBarSyncStatus.NOT_SYNCED, topBarSyncStatus(state))
        assertEquals(TopBarSyncAction.SYNC, topBarSyncAction(state))
    }

    @Test fun unknownCloudStatusOffersCheck() {
        val state = GitHubSyncUiState(lastSyncedTree = "a", cloudHeadTreeSha = null)
        assertEquals(TopBarSyncStatus.UNKNOWN, topBarSyncStatus(state))
        assertEquals(TopBarSyncAction.REFRESH, topBarSyncAction(state))
    }

    @Test fun failedCloudCheckOffersRetry() {
        val state = GitHubSyncUiState(
            lastSyncedTree = "a",
            cloudHeadTreeSha = null,
            statusError = "HTTP 500",
        )
        assertEquals(TopBarSyncStatus.CHECK_FAILED, topBarSyncStatus(state))
        assertEquals(TopBarSyncAction.REFRESH, topBarSyncAction(state))
    }

    @Test fun movedCloudHeadOffersSync() {
        val state = GitHubSyncUiState(lastSyncedTree = "a", cloudHeadTreeSha = "b")
        assertEquals(TopBarSyncStatus.BEHIND, topBarSyncStatus(state))
        assertEquals(TopBarSyncAction.SYNC, topBarSyncAction(state))
    }

    @Test fun matchingCloudHeadIsUpToDateWithNoAction() {
        val state = GitHubSyncUiState(lastSyncedTree = "a", cloudHeadTreeSha = "a")
        assertEquals(TopBarSyncStatus.UP_TO_DATE, topBarSyncStatus(state))
        assertEquals(TopBarSyncAction.NONE, topBarSyncAction(state))
    }

    @Test fun newestCloudCommitProvidesUpdatedTime() {
        fun commit(at: Long) = GitHubCommitSummary(
            sha = "sha",
            title = "title",
            author = "author",
            committedAtEpochMs = at,
            treeSha = "tree",
        )
        val state = GitHubSyncUiState(recentCommits = listOf(commit(100), commit(300), commit(200)))
        assertEquals(300L, topBarCloudUpdatedAtMs(state))
        assertNull(topBarCloudUpdatedAtMs(GitHubSyncUiState()))
    }

    @Test fun syncAgeBucketsFromSecondsToDate() {
        assertNull(topBarSyncAge(null, 1_000_000L))
        assertEquals(TopBarSyncAge.JustNow, topBarSyncAge(1_000_000L, 1_000_000L))
        assertEquals(TopBarSyncAge.JustNow, topBarSyncAge(1_000_000L, 1_059_999L))
        assertEquals(TopBarSyncAge.Minutes(1), topBarSyncAge(1_000_000L, 1_060_000L))
        assertEquals(TopBarSyncAge.Minutes(59), topBarSyncAge(1_000_000L, 1_000_000L + 3_599_999L))
        assertEquals(TopBarSyncAge.Hours(1), topBarSyncAge(1_000_000L, 1_000_000L + 3_600_000L))
        assertEquals(TopBarSyncAge.Hours(23), topBarSyncAge(1_000_000L, 1_000_000L + 86_399_999L))
        assertEquals(TopBarSyncAge.Date(1_000_000L), topBarSyncAge(1_000_000L, 1_000_000L + 86_400_000L))
        // A clock behind the commit timestamp still reads as just now, never negative.
        assertEquals(TopBarSyncAge.JustNow, topBarSyncAge(2_000_000L, 1_000_000L))
    }
}