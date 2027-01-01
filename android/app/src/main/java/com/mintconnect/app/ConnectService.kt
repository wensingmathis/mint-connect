package com.mintconnect.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Binder
import android.os.Build
import android.os.IBinder

/** Foreground, local-only network service. */
class ConnectService : Service() {
    inner class LocalBinder : Binder() {
        fun getService(): ConnectService = this@ConnectService
    }

    private val binder = LocalBinder()

    @Volatile
    var manager: ConnectManager? = null
        private set

    private var batteryReceiverRegistered = false
    private var clipboardRegistered = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val current = manager ?: return
            if (intent == null) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            if (level < 0 || scale <= 0) return
            val charge = (level * 100) / scale
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            current.batteryChanged(charge, charging)
        }
    }

    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener { onClipboardChanged() }

    override fun onCreate() {
        super.onCreate()
        instance = this
        try {
            manager = ConnectManager(this)
        } catch (_: Exception) {
            manager = null
            stopSelf()
            return
        }
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        batteryReceiverRegistered = true
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.addPrimaryClipChangedListener(clipboardListener)
        clipboardRegistered = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val current = manager
        if (current == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundWithNotification()
        current.start()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        if (batteryReceiverRegistered) {
            runCatching { unregisterReceiver(batteryReceiver) }
            batteryReceiverRegistered = false
        }
        if (clipboardRegistered) {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.removePrimaryClipChangedListener(clipboardListener)
            clipboardRegistered = false
        }
        runCatching { manager?.stop() }
        manager = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun relayNotification(id: String, title: String, text: String, cancel: Boolean) {
        val current = manager ?: return
        if (cancel) current.notificationCancel(id) else current.notification(title, text, notificationId = id)
    }

    private fun onClipboardChanged() {
        val current = manager ?: return
        if (!current.settings.clipboardEnabled || current.shouldSuppressClipboard()) return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        if (!clipboard.hasPrimaryClip()) return
        val clip = clipboard.primaryClip ?: return
        if (clip.itemCount == 0) return
        val text = clip.getItemAt(0).text ?: return
        current.clipboardChanged(text.toString())
    }

    private fun startForegroundWithNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                "mintconnect.service",
                "Mint Connect local",
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, "mintconnect.service")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Mint Connect")
            .setContentText("Découverte et connexions locale actives")
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val ACTION_STOP = "com.mintconnect.app.action.STOP"
        private const val NOTIFICATION_ID = 4101

        @Volatile
        var instance: ConnectService? = null
    }
}
