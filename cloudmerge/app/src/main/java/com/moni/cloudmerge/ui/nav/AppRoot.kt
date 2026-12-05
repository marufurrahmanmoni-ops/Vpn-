package com.moni.cloudmerge.ui.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.moni.cloudmerge.R
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.repo.LocalFileRepository
import com.moni.cloudmerge.data.transfer.TransferRepository
import com.moni.cloudmerge.domain.model.Location
import com.moni.cloudmerge.domain.transfer.TransferOperation
import com.moni.cloudmerge.ui.accounts.AccountsScreen
import com.moni.cloudmerge.ui.analyzer.AnalyzerScreen
import com.moni.cloudmerge.ui.files.AccountPickerDialog
import com.moni.cloudmerge.ui.files.FilesScreen
import com.moni.cloudmerge.ui.files.Place
import com.moni.cloudmerge.ui.home.HomeScreen
import com.moni.cloudmerge.ui.info.InfoScreen
import com.moni.cloudmerge.ui.settings.SettingsScreen
import com.moni.cloudmerge.ui.transfers.TransfersScreen
import com.moni.cloudmerge.ui.viewer.ViewerScreen
import android.net.Uri
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

private enum class Tab(val route: String, val label: Int, val icon: ImageVector) {
    HOME("home", R.string.nav_home, Icons.Outlined.Home),
    FILES("files", R.string.nav_files, Icons.Outlined.Folder),
    TRANSFERS("transfers", R.string.nav_transfers, Icons.Outlined.SwapVert),
    ACCOUNTS("accounts", R.string.nav_accounts, Icons.Outlined.AccountCircle),
    SETTINGS("settings", R.string.nav_settings, Icons.Outlined.Settings),
}

/** Holds files shared into the app until the user picks where to upload them. */
@HiltViewModel
class RootViewModel @Inject constructor(
    accounts: AccountRepository,
    transfers: TransferRepository,
    private val local: LocalFileRepository,
    private val transferRepo: TransferRepository,
) : ViewModel() {
    val accounts = accounts.accounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val activeCount = transfers.active.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val pendingShare = MutableStateFlow<List<Uri>>(emptyList())

    fun offerShared(uris: List<Uri>) { if (uris.isNotEmpty()) pendingShare.value = uris }
    fun dismissShare() { pendingShare.value = emptyList() }

    /** Copies shared content to private storage, then queues uploads into the Unified root. */
    fun uploadShared(accountId: String?, chunked: Boolean) {
        val uris = pendingShare.value
        pendingShare.value = emptyList()
        viewModelScope.launch {
            val items = uris.mapNotNull { local.importShared(it) }
            if (items.isNotEmpty()) transferRepo.enqueue(items, Location.Unified(emptyList()), TransferOperation.COPY,
                manualAccountId = accountId, origin = "SHARE", forceChunked = chunked)
        }
    }
}

@Composable
fun AppRoot(vm: RootViewModel = hiltViewModel()) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    val active by vm.activeCount.collectAsState()
    val shared by vm.pendingShare.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val showBar = Tab.entries.any { it.route == route || (it == Tab.FILES && route?.startsWith("files") == true) }

    Scaffold(bottomBar = {
        if (showBar) NavigationBar {
            Tab.entries.forEach { tab ->
                val selected = route == tab.route || (tab == Tab.FILES && route?.startsWith("files") == true)
                NavigationBarItem(selected = selected, onClick = { nav.goTab(tab.route) }, label = { Text(stringResource(tab.label)) },
                    icon = {
                        if (tab == Tab.TRANSFERS && active.isNotEmpty()) BadgedBox(badge = { Badge { Text(active.size.toString()) } }) { Icon(tab.icon, null) }
                        else Icon(tab.icon, null)
                    })
            }
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding())) {
            NavHost(nav, startDestination = Tab.HOME.route) {
                composable(Tab.HOME.route) {
                    HomeScreen(
                        onUpload = { nav.goTab("files/unified") },
                        onDownload = { nav.goTab("files/unified") },
                        onDriveToDrive = { nav.goTab(Tab.FILES.route) },
                        onAnalyzer = { nav.navigate("analyzer") },
                        onAddAccount = { nav.goTab(Tab.ACCOUNTS.route) },
                        onTransfers = { nav.goTab(Tab.TRANSFERS.route) },
                        onOpenViewer = { nav.navigate("viewer") },
                    )
                }
                composable(Tab.FILES.route) { FilesScreen(onOpenViewer = { nav.navigate("viewer") }) }
                composable("files/unified") { FilesScreen(onOpenViewer = { nav.navigate("viewer") }, initialPlace = Place.Unified(emptyList())) }
                composable(Tab.TRANSFERS.route) { TransfersScreen() }
                composable(Tab.ACCOUNTS.route) { AccountsScreen(onOwnClientGuide = { nav.navigate("ownclient") }) }
                composable(Tab.SETTINGS.route) { SettingsScreen(onPrivacy = { nav.navigate("privacy") }, onOAuthInfo = { nav.navigate("oauth") }, onSync = { nav.navigate("sync") }, onServe = { nav.navigate("serve") }, onClouds = { nav.navigate("clouds") }, onPhotos = { nav.navigate("photos") }) }
                composable("viewer") { ViewerScreen(onBack = { nav.popBackStack() }) }
                composable("analyzer") { AnalyzerScreen(onBack = { nav.popBackStack() }) }
                composable("privacy") { InfoScreen(R.string.set_privacy_policy, R.string.info_privacy_body) { nav.popBackStack() } }
                composable("oauth") { InfoScreen(R.string.set_oauth_info, R.string.info_access_body) { nav.popBackStack() } }
                composable("sync") { com.moni.cloudmerge.ui.sync.SyncScreen(onBack = { nav.popBackStack() }) }
                composable("photos") { com.moni.cloudmerge.ui.photos.PhotoBackupScreen(onBack = { nav.popBackStack() }) }
                composable("clouds") { com.moni.cloudmerge.ui.clouds.OtherCloudsScreen(onBack = { nav.popBackStack() }) }
                composable("serve") { com.moni.cloudmerge.ui.serve.ServeScreen(onBack = { nav.popBackStack() }) }
                composable("ownclient") { InfoScreen(R.string.own_title, R.string.info_own_body) { nav.popBackStack() } }
            }
        }
    }

    if (shared.isNotEmpty()) {
        if (accounts.isEmpty()) { vm.dismissShare(); nav.goTab(Tab.ACCOUNTS.route) }
        else AccountPickerDialog(accounts, stringResource(R.string.share_upload_title, shared.size), allowAuto = true, showChunk = true,
            onDismiss = vm::dismissShare) { id, chunked -> vm.uploadShared(id, chunked) }
    }
}

private fun NavHostController.goTab(route: String) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}
