package com.neon.launcher

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Lee la música y las notificaciones para el panel y la isla. Todo se queda en el teléfono. */
class Escucha : NotificationListenerService() {
    companion object {
        var instancia: Escucha? = null
        fun visible(n: StatusBarNotification): Boolean {
            val x = n.notification.extras
            val ocultas = Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_FOREGROUND_SERVICE or Notification.FLAG_NO_CLEAR
            return !n.isOngoing && n.notification.flags and ocultas == 0 && n.packageName != "android" &&
                !x.containsKey(Notification.EXTRA_MEDIA_SESSION) &&
                x.getCharSequence(Notification.EXTRA_TITLE) != null
        }
    }

    override fun onListenerConnected() {
        instancia = this
        Barra.instancia?.refrescarIsla()
    }

    override fun onListenerDisconnected() { instancia = null }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // Las actualizaciones silenciosas de una misma notificación no vuelven a saltar.
        if (sbn.packageName != packageName && visible(sbn) &&
            sbn.notification.flags and Notification.FLAG_ONLY_ALERT_ONCE == 0) Barra.instancia?.avisar(sbn)
    }
}
