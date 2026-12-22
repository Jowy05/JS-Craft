package dev.jowy05.jscraft.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.ui.MainActivity

class ServerService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        acquireLocks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val name = intent?.getStringExtra(EXTRA_SERVER_NAME) ?: "Servidor activo"
        val text = intent?.getStringExtra(EXTRA_STATUS_TEXT) ?: "Ejecutando Soulshale…"
        val notif = buildNotification(this, name, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        inForeground = true
        // Sin servidor en marcha (Android recreó el servicio tras matar la app, o el motor falló nada más
        // arrancar) no debe quedarse el móvil despierto anunciando «Servidor activo».
        if (!JsCraftApp.instance.serverManager.hasRunningServers()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        inForeground = false
        releaseLocks()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JS-Craft::ServerWakeLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "JS-Craft::WifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Servidor JS-Craft",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Mantiene activo el servidor de Minecraft en segundo plano"
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    companion object {
        const val CHANNEL_ID = "jscraft_server_channel"
        const val NOTIF_ID = 1001
        const val ACTION_START = "dev.jowy05.jscraft.START_SERVER_SVC"
        const val EXTRA_SERVER_NAME = "server_name"
        const val EXTRA_STATUS_TEXT = "status_text"

        /** Ya se ha llamado a `startForeground`: desde aquí se puede detener sin que Android se queje. */
        @Volatile
        var inForeground = false
            private set

        @Volatile
        private var cachedLargeIcon: Bitmap? = null

        private fun largeIcon(context: Context): Bitmap? {
            cachedLargeIcon?.takeIf { !it.isRecycled }?.let { return it }
            return try {
                BitmapFactory.decodeResource(context.resources, R.drawable.ic_app_logo)?.also {
                    cachedLargeIcon = it
                }
            } catch (_: Throwable) {
                null
            }
        }

        fun updateNotification(context: Context, title: String, text: String) {
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID, buildNotification(context, title, text))
            } catch (_: Exception) {
            }
        }

        private fun buildNotification(context: Context, title: String, text: String): Notification {
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pi = PendingIntent.getActivity(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val builder = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_server_stack)
                .setContentTitle("JS-Craft · $title")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(pi)
            largeIcon(context)?.let { builder.setLargeIcon(it) }
            return builder.build()
        }
    }
}
