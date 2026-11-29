package dev.xferd.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.content.BroadcastReceiver
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground service hosting the server (SPEC §2):
 *  - notification shows the server URL + a Stop action
 *  - dataSync FGS type, START_STICKY, wake lock while running
 *  - stops when the device leaves the Wi-Fi/LAN (default network lost)
 */
class XferdService : Service() {

    companion object {
        const val ACTION_START = "dev.xferd.server.action.START"
        const val ACTION_STOP = "dev.xferd.server.action.STOP"
        const val ACTION_STATUS = "dev.xferd.server.action.STATUS"
        const val EXTRA_PORT = "port"
        const val CHANNEL_ID = "xferd_server"
        const val NOTIF_ID = 4445

        @JvmStatic
        val running = AtomicBoolean(false)
    }

    private var server: XferdServer? = null
    private var secureServer: XferdServer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var port: Int = 0

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "xferd server", NotificationManager.IMPORTANCE_LOW)
                    .apply {
                        description = "Shown while xferd is serving files to your network"
                        setShowBadge(false)
                    })
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val p = (intent?.getIntExtra(EXTRA_PORT, 0) ?: 0)
            .takeIf { it in 1..65535 } ?: Prefs(this).port
        port = p
        // SPEC §2: become foreground first (notification with URL + stop action),
        // so the process is protected before the socket is bound.
        postNotification(getString(R.string.app_name) + " starting on port $p…")
        startServer(p)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startServer(p: Int) {
        stopServerOnly()
        try {
            val s = XferdServer(applicationContext, p)
            s.start()
            server = s
            running.set(true)
            var msg = NetInfo.baseUrl(p)
            // HTTPS companion on port+1: Chromium's Local Network Access policy
            // blocks fetch/media from http://<private-ip> origins; the secure
            // origin (self-signed, accepted once) makes the SPA work in Chrome.
            val sp = if (p < 65535) p + 1 else p - 1
            try {
                Tls.sslContextFor(applicationContext)?.let { ssl ->
                    val ss = SecureXferdServer(applicationContext, sp, ssl)
                    ss.start()
                    secureServer = ss
                    msg += "  ·  https://" + (NetInfo.localIpv4() ?: "localhost") + ":" + sp + " (recommended for Chrome)"
                }
            } catch (t: Throwable) {
                Log.w("xferd-tls", "secure server not started: ${t.message}")
            }
            postNotification(msg)
            acquireWakeLock()
            registerNetMonitor()
        } catch (e: IOException) {
            running.set(false)
            postNotification("Could not bind port $p — change it in Settings")
            stopSelf()
        }
    }

    private fun postNotification(text: String) {
        val stopPi = PendingIntent.getService(
            this, 1,
            Intent(this, XferdService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val openPi = PendingIntent.getActivity(
            this, 2,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_xferd)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(
                Notification.Action.Builder(R.drawable.ic_stat_xferd, "Stop", stopPi).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock != null) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xferd:server").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    /** SPEC §2: stop the server on Wi-Fi disconnect (default network lost). */
    private fun registerNetMonitor() {
        if (netCallback != null) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                stopSelf()
            }
        }
        try {
            cm.registerDefaultNetworkCallback(cb)
            netCallback = cb
        } catch (t: Throwable) {
            // Connectivity monitoring unavailable: keep serving, user can stop manually.
        }
    }

    private fun stopServerOnly() {
        server?.stop()
        server = null
        secureServer?.stop()
        secureServer = null
        running.set(false)
    }

    override fun onDestroy() {
        netCallback?.let {
            try {
                (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
                    .unregisterNetworkCallback(it)
            } catch (t: Throwable) { /* already gone */ }
        }
        netCallback = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        stopServerOnly()
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            stopForeground(true)
        }
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName))
        super.onDestroy()
    }
}
