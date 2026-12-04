package com.moni.cloudmerge.data.serve

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.moni.cloudmerge.R
import com.moni.cloudmerge.core.util.SafeLog
import com.moni.cloudmerge.data.auth.KeystoreSecretStore
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.data.transfer.TransferWorker
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.Inet4Address
import java.net.InetAddress
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ServeState {
    data object Stopped : ServeState
    data class Running(val url: String) : ServeState
    data class Failed(val message: String) : ServeState
}

/** Starts and stops the Wi-Fi share and owns its password (Keystore-encrypted, never logged). */
@Singleton
class ServeController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secrets: KeystoreSecretStore,
) {
    internal val _state = MutableStateFlow<ServeState>(ServeState.Stopped)
    val state: StateFlow<ServeState> = _state

    val user = "cloudmerge"

    fun password(): String = secrets.read(PASSWORD) ?: newPassword()

    fun newPassword(): String {
        val alphabet = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val rnd = SecureRandom()
        val p = (1..12).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString("")
        secrets.write(PASSWORD, p)
        return p
    }

    fun start() = ContextCompat.startForegroundService(context, Intent(context, ServeService::class.java))
    fun stop() { context.startService(Intent(context, ServeService::class.java).setAction(ServeService.ACTION_STOP)) }

    /** The phone's IPv4 address on Wi-Fi or Ethernet; null on mobile data only. */
    fun lanAddress(): InetAddress? {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue
            cm.getLinkProperties(n)?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.let { return it }
        }
        return null
    }

    companion object { private const val PASSWORD = "webdav-password" }
}

/**
 * Foreground service that keeps the WebDAV server alive while the share is on. It listens only on
 * the Wi-Fi/Ethernet address, never on mobile data. Android 15+ limits "data sync" services to
 * about 6 hours a day; the share then stops and can be started again.
 */
@AndroidEntryPoint
class ServeService : Service() {
    @Inject lateinit var fs: VirtualFs
    @Inject lateinit var controller: ServeController
    @Inject lateinit var settings: SettingsRepository

    private var server: WebDavServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.serve_title), NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIFICATION, notification(getString(R.string.serve_starting)), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (server != null) return START_NOT_STICKY
        val address = controller.lanAddress()
        if (address == null) {
            controller._state.value = ServeState.Failed(getString(R.string.serve_no_wifi)); stopSelf(); return START_NOT_STICKY
        }
        val s = settings.currentBlocking()
        try {
            val srv = WebDavServer(fs, controller.user, controller.password(), s.webdavReadOnly, address, s.webdavPort.coerceIn(1024, 65535))
            srv.start()
            server = srv
            val url = "http://${address.hostAddress}:${srv.localPort}/"
            controller._state.value = ServeState.Running(url)
            nm.notify(NOTIFICATION, notification(url))
        } catch (e: Exception) {
            SafeLog.w("webdav start failed", e)
            controller._state.value = ServeState.Failed(e.message ?: e.javaClass.simpleName)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notification(text: String) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(getString(R.string.serve_title))
        .setContentText(text)
        .setOngoing(true)
        .setContentIntent(TransferWorker.openApp(this))
        .addAction(0, getString(R.string.serve_stop), PendingIntent.getService(this, 1,
            Intent(this, ServeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE))
        .build()

    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf() }

    override fun onDestroy() {
        server?.stop(); server = null
        if (controller.state.value is ServeState.Running) controller._state.value = ServeState.Stopped
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.moni.cloudmerge.serve.STOP"
        private const val CHANNEL = "serve"
        private const val NOTIFICATION = 7301
    }
}
