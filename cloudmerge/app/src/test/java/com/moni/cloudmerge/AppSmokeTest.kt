package com.moni.cloudmerge

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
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
}
