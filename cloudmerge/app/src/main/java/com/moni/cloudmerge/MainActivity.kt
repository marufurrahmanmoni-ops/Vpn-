package com.moni.cloudmerge

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.moni.cloudmerge.data.repo.FileOpener
import com.moni.cloudmerge.data.repo.LocalFileRepository
import com.moni.cloudmerge.data.security.SecurityRepository
import com.moni.cloudmerge.data.settings.AppSettings
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.ui.lock.LockScreen
import com.moni.cloudmerge.ui.nav.AppRoot
import com.moni.cloudmerge.ui.nav.RootViewModel
import com.moni.cloudmerge.ui.theme.CloudMergeTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var security: SecurityRepository
    @Inject lateinit var opener: FileOpener
    @Inject lateinit var local: LocalFileRepository
    private val root: RootViewModel by viewModels()
    @Volatile private var latest: AppSettings? = null

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val lockObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) { security.lastBackground = System.currentTimeMillis() }
        override fun onStart(owner: LifecycleOwner) {
            val s = latest ?: return
            val away = System.currentTimeMillis() - security.lastBackground
            if (s.appLock && security.lastBackground > 0 && away >= s.lockTimeoutSeconds * 1000L) security.lock()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val initial = settings.currentBlocking().also { latest = it }
        if (savedInstanceState == null) {
            if (initial.appLock && !security.locked.value) security.lock()
            opener.clearCache()
            local.purgeInbox()
            handleShare(intent)
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(lockObserver)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            val s by settings.settings.collectAsState(initial = initial)
            latest = s
            val locked by security.locked.collectAsState()
            CloudMergeTheme(s.theme, s.dynamicColor) {
                if (locked) LockScreen(security) else AppRoot(root)
            }
        }
    }

    override fun onDestroy() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(lockObserver)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(intent: Intent?) {
        val uris: List<Uri> = when (intent?.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        root.offerShared(uris)
    }

}
