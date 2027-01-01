package com.neon.launcher

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Lee la música y las notificaciones para el panel y la isla. Todo se queda en el teléfono. */
class Escucha : NotificationListenerService() {
    companion object {
        var instancia: Escucha? = null
        /** Últimos mensajes, solo en memoria: se borran al reiniciar. */
        val historial = ArrayList<StatusBarNotification>()
        /** Borra el aviso de la isla, del panel y de Android. */
        fun borrar(n: StatusBarNotification) {
            historial.removeAll { it.key == n.key }
            val servicio = instancia
            runCatching {
                // Si del grupo solo queda el resumen, también se quita.
                val grupo = servicio?.activeNotifications?.filter { it.groupKey == n.groupKey && it.key != n.key }
                servicio?.cancelNotification(n.key)
                if (!grupo.isNullOrEmpty() && grupo.all { it.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 })
                    grupo.forEach { servicio.cancelNotification(it.key) }
            }
        }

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
        if (sbn.packageName == packageName) return
        if (visible(sbn) && !enCurso(sbn)) {
            // Cada mensaje distinto queda en el historial; las repeticiones no vuelven a saltar.
            val texto = sbn.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            val repetido = historial.any {
                it.key == sbn.key && it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() == texto
            }
            if (!repetido) {
                historial.add(0, sbn)
                while (historial.size > 20) historial.removeAt(historial.size - 1)
                Barra.instancia?.avisar(sbn)
            }
        } else if (enCurso(sbn)) Barra.instancia?.refrescarIsla()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (enCurso(sbn)) Barra.instancia?.refrescarIsla()
    }

    private fun enCurso(n: StatusBarNotification) = Actividades.tipo(n) != null
}
