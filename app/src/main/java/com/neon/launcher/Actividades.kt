package com.neon.launcher

import android.app.Notification
import android.service.notification.StatusBarNotification

/** Las actividades en vivo que puede mostrar la isla, en orden de prioridad. */
enum class Tipo { LLAMADA, NAVEGACION, TEMPORIZADOR, CRONOMETRO, GRABANDO, PANTALLA, VIAJE, USB, PROGRESO, LINTERNA, MUSICA }

/** Decide qué es cada notificación en curso. */
object Actividades {
    private val mapas = setOf("com.google.android.apps.maps", "com.waze", "app.organicmaps")
    private val enVivo = Regex("uber|didi|indriver|pedidosya|rappi|yango|cabify|sofascore|fotmob|onefootball|espn|scores365|livescore|flashscore")

    fun tipo(n: StatusBarNotification): Tipo? {
        val a = n.notification
        val x = a.extras
        val fija = n.isOngoing
        return when {
            a.category == Notification.CATEGORY_CALL -> Tipo.LLAMADA
            x.containsKey(Notification.EXTRA_MEDIA_SESSION) -> null
            a.category == Notification.CATEGORY_NAVIGATION || fija && n.packageName in mapas -> Tipo.NAVEGACION
            fija && n.packageName.contains("screenrecord") -> Tipo.PANTALLA
            x.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) -> Tipo.CRONOMETRO
            fija && enVivo.containsMatchIn(n.packageName.lowercase()) -> Tipo.VIAJE
            x.getInt(Notification.EXTRA_PROGRESS_MAX) > 0 &&
                x.getInt(Notification.EXTRA_PROGRESS) < x.getInt(Notification.EXTRA_PROGRESS_MAX) -> Tipo.PROGRESO
            else -> null
        }
    }

    private val palabraPago = Regex("pago|pagaste|compra|transferencia|recibiste|abono|payment|paid", RegexOption.IGNORE_CASE)
    private val monto = Regex("(Bs\\.?|BOB|USD|US\\$|\\$)\\s?\\d|\\d\\s?(Bs\\b|BOB|bolivianos)", RegexOption.IGNORE_CASE)

    /** Aviso de un banco o billetera. No confirma el pago: solo resalta el aviso de esa app. */
    fun esPago(n: StatusBarNotification): Boolean {
        if (n.notification.category == Notification.CATEGORY_MESSAGE) return false
        if (n.packageName.contains("whatsapp") || n.packageName.contains("telegram")) return false
        val x = n.notification.extras
        val t = "${x.getCharSequence(Notification.EXTRA_TITLE)} ${x.getCharSequence(Notification.EXTRA_TEXT)}"
        return palabraPago.containsMatchIn(t) && monto.containsMatchIn(t)
    }
}
