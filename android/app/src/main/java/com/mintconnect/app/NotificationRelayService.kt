package com.mintconnect.app

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Android -> Linux notification relay. It is inert until the user enables the
 * system Notification Listener permission and the in-app option. */
class NotificationRelayService : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName == packageName) return
        val service = ConnectService.instance ?: return
        if (service.manager?.settings?.notificationsEnabled != true) return
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()
            ?: "Notification"
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
            ?: sbn.notification.tickerText?.toString().orEmpty()
        service.relayNotification("${sbn.packageName}:${sbn.id}", title.take(256), text.take(4096), false)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName == packageName) return
        val service = ConnectService.instance ?: return
        if (service.manager?.settings?.notificationsEnabled != true) return
        service.relayNotification("${sbn.packageName}:${sbn.id}", "", "", true)
    }
}
