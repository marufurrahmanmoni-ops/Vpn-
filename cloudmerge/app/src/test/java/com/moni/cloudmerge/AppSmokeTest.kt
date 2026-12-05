package com.moni.cloudmerge

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Launches the real app (Hilt graph, Room, WorkManager, Compose) under Robolectric and opens every
 * tab and info screen. Catches start-up and navigation crashes; it does not talk to Google.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class AppSmokeTest {

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun text(id: Int) = compose.activity.getString(id)

    @Test fun everyTabRendersWithoutAccounts() {
        compose.onNodeWithText(text(R.string.home_add_account)).assertExists()
        for (tab in listOf(R.string.nav_files, R.string.nav_transfers, R.string.nav_accounts, R.string.nav_settings, R.string.nav_home)) {
            compose.onAllNodesWithText(text(tab))[0].performClick()
            compose.waitForIdle()
        }
        compose.onAllNodesWithText(text(R.string.nav_transfers))[0].performClick()
        compose.onNodeWithText(text(R.string.tr_empty)).assertExists()
    }

    @Test fun privacyPolicyOpensFromSettings() {
        compose.onAllNodesWithText(text(R.string.nav_settings))[0].performClick()
        compose.onAllNodes(hasScrollAction())[0].performScrollToNode(hasText(text(R.string.set_privacy_policy)))
        compose.onNodeWithText(text(R.string.set_privacy_policy)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.info_privacy_body)).assertExists()
    }

    @Test fun aboutShowsDeveloper() {
        compose.onAllNodesWithText(text(R.string.nav_settings))[0].performClick()
        compose.onAllNodes(hasScrollAction())[0].performScrollToNode(hasText("Md. Marufur Rahman Moni"))
        compose.onNodeWithText("Md. Marufur Rahman Moni").assertExists()
    }

    private fun openFromSettings(entry: Int) {
        compose.onAllNodesWithText(text(R.string.nav_settings))[0].performClick()
        compose.onAllNodes(hasScrollAction())[0].performScrollToNode(hasClickAction() and hasText(text(entry)))
        // The row can sit under the bottom bar after scrolling, so trigger its click action directly.
        compose.onNode(hasClickAction() and hasText(text(entry))).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    @Test fun syncTasksOpen() {
        openFromSettings(R.string.sync_title)
        compose.onNodeWithText(text(R.string.sync_empty)).assertExists()
    }

    @Test fun filesAppAndWifiShareOpen() {
        openFromSettings(R.string.serve_screen_title)
        compose.onAllNodesWithText(text(R.string.serve_screen_title))[0].assertExists()
    }

    @Test fun otherCloudsOpen() {
        openFromSettings(R.string.settings_other_clouds)
        compose.onNodeWithText(text(R.string.rc_title)).assertExists()
        // Robolectric has no native library folder, so the screen must say rclone is missing rather than crash.
        compose.onNodeWithText(text(R.string.rc_not_included)).assertExists()
    }

    @Test fun photoBackupOpens() {
        openFromSettings(R.string.pb_title)
        compose.onNodeWithText(text(R.string.pb_enable)).assertExists()
    }

    @Test fun addAccountOffersWholeDriveOrLimitedAccess() {
        compose.onAllNodesWithText(text(R.string.nav_accounts))[0].performClick()
        compose.waitForIdle()
        // The FAB clears its children's semantics, so find its label in the unmerged tree.
        compose.onAllNodesWithText(text(R.string.acc_add), useUnmergedTree = true)[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.access_full)).assertExists()
        compose.onNodeWithText(text(R.string.access_limited)).assertExists()
        compose.onNodeWithText(text(R.string.own_add_with_play)).assertExists()
    }

    @Test fun ownClientIsHiddenUntilChosenFromTheMenu() {
        compose.onAllNodesWithText(text(R.string.nav_accounts))[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.own_title)).assertDoesNotExist()
        compose.onNodeWithContentDescription(text(R.string.more)).performClick()
        compose.onNodeWithText(text(R.string.own_menu)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.own_dialog_desc)).assertExists()
    }
}
