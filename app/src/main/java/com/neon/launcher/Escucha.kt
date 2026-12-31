package com.neon.launcher

import android.app.Notification
import android.content.res.Configuration
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Lee la música y las notificaciones para el panel y la isla. Todo se queda en el teléfono. */
class Escucha : NotificationListenerService() {
    companion object {
        var instancia: Escucha? = null
        var lanzadorVisible = false
            set(v) { field = v; instancia?.isla?.refrescar() }

        fun visible(n: StatusBarNotification): Boolean {
            val x = n.notification.extras
            return !n.isOngoing && n.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 &&
                !x.containsKey(Notification.EXTRA_MEDIA_SESSION) &&
                x.getCharSequence(Notification.EXTRA_TITLE) != null
        }
    }

    var isla: Isla? = null

    override fun onListenerConnected() {
        instancia = this
        isla = Isla(this).also { it.iniciar() }
    }

    override fun onListenerDisconnected() {
        isla?.cerrar()
        isla = null
        instancia = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // Las actualizaciones silenciosas de una misma notificación no vuelven a saltar.
        if (sbn.packageName != packageName && visible(sbn) &&
            sbn.notification.flags and Notification.FLAG_ONLY_ALERT_ONCE == 0) isla?.avisar(sbn)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        isla?.refrescar()
    }
}
