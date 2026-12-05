package com.moni.pocketmed.ui

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.moni.pocketmed.AppContainer
import com.moni.pocketmed.core.settings.AppSettings
import com.moni.pocketmed.ui.chat.ChatScreen
import com.moni.pocketmed.ui.chat.ChatViewModel
import com.moni.pocketmed.ui.models.ModelManagerScreen
import com.moni.pocketmed.ui.screens.AboutScreen
import com.moni.pocketmed.ui.screens.AttachmentManagerScreen
import com.moni.pocketmed.ui.screens.DeviceCheckScreen
import com.moni.pocketmed.ui.screens.LicensesScreen
import com.moni.pocketmed.ui.screens.OnboardingScreen
import com.moni.pocketmed.ui.screens.PerformanceScreen
import com.moni.pocketmed.ui.screens.PrivacyScreen
import com.moni.pocketmed.ui.screens.SettingsScreen

object Routes {
    const val ONBOARDING = "onboarding"
    const val CHAT = "chat"
    const val MODELS = "models"
    const val DEVICE = "device"
    const val PERFORMANCE = "performance"
    const val SETTINGS = "settings"
    const val PRIVACY = "privacy"
    const val ABOUT = "about"
    const val LICENSES = "licenses"
    const val ATTACHMENTS = "attachments"
}

@Composable
fun PocketMedNavHost(container: AppContainer, settings: AppSettings) {
    val nav = rememberNavController()
    val start = if (settings.onboardingDone && settings.disclaimerAccepted) Routes.CHAT else Routes.ONBOARDING
    val back: () -> Unit = { nav.popBackStack() }
    val go: (String) -> Unit = { nav.navigate(it) { launchSingleTop = true } }
    NavHost(nav, startDestination = start) {
        composable(Routes.ONBOARDING) {
            OnboardingScreen(container, onDone = { toModels ->
                nav.navigate(Routes.CHAT) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
                if (toModels) nav.navigate(Routes.MODELS)
            })
        }
        composable(Routes.CHAT) {
            val vm: ChatViewModel = viewModel()
            ChatScreen(vm, go)
        }
        composable(Routes.MODELS) { ModelManagerScreen(container, back) }
        composable(Routes.DEVICE) { DeviceCheckScreen(container, back) }
        composable(Routes.PERFORMANCE) { PerformanceScreen(container, back) }
        composable(Routes.SETTINGS) { SettingsScreen(container, back, go) }
        composable(Routes.PRIVACY) { PrivacyScreen(container, back) }
        composable(Routes.ABOUT) { AboutScreen(back, go) }
        composable(Routes.LICENSES) { LicensesScreen(back) }
        composable(Routes.ATTACHMENTS) { AttachmentManagerScreen(container, back) }
    }
}
