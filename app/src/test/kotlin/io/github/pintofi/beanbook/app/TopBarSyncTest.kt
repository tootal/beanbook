package io.github.pintofi.beanbook.app

import io.github.pintofi.beanbook.app.github.GitHubSyncUiState
import org.junit.Assert.assertEquals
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
}