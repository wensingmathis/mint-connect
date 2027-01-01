package com.mintconnect.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.os.Vibrator

/** Android system adapters used by incoming Mint Connect packets. */
class AndroidDeviceAdapter(context: Context) {
    private val appContext = context.applicationContext

    fun setClipboard(content: String) {
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Mint Connect", content))
    }

    fun showNotification(id: String, title: String, text: String) {
        val manager = appContext.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            "mintconnect.received",
            "Notifications Mint Connect",
            NotificationManager.IMPORTANCE_HIGH,
        )
        manager.createNotificationChannel(channel)
        val notification = Notification.Builder(appContext, "mintconnect.received")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .build()
        runCatching { manager.notify(notificationId(id), notification) }
    }

    fun cancelNotification(id: String) {
        val manager = appContext.getSystemService(NotificationManager::class.java)
        runCatching { manager.cancel(notificationId(id)) }
    }

    private fun notificationId(id: String): Int =
        if (id.isEmpty()) System.currentTimeMillis().toInt() else id.hashCode()

    fun setVolume(volume: Int, muted: Boolean?) {
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val index = (volume.coerceIn(0, 100) * max) / 100
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
        if (muted != null) {
            audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                if (muted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
                0,
            )
        }
    }

    fun findPhone() {
        val ringtone = RingtoneManager.getRingtone(
            appContext,
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
        )
        val vibrator = appContext.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        ringtone?.play()
        @Suppress("DEPRECATION")
        vibrator.vibrate(longArrayOf(0, 500, 300, 500), -1)
        Handler(Looper.getMainLooper()).postDelayed({
            ringtone?.stop()
            vibrator.cancel()
        }, 5000L)
    }
}
