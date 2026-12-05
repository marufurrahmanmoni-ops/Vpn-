package com.moni.pocketmed

import android.app.Application
import android.content.ComponentCallbacks2
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PocketMedApp : Application() {

    lateinit var container: AppContainer
        private set

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Remove temporary files and attachment folders that no saved message references.
        appScope.launch { runCatching { container.chats.cleanupOrphanFiles() } }
    }

    /** Out-of-memory protection: release the multi-GB model when the system is about to kill us. */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val critical = level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (critical && !container.engine.isGenerating) {
            appScope.launch { container.engine.unload() }
        }
    }
}
