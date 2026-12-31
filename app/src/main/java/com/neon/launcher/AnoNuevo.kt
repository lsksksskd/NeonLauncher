package com.neon.launcher

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.*
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.service.media.MediaBrowserService
import android.widget.Toast
import java.time.LocalDateTime
import java.time.ZoneId

/** El 31 de diciembre a las 23:55 pone "Faltan cinco pa' las 12". */
object AnoNuevo {
    private const val BUSQUEDA = "Faltan cinco pa las doce Nestor Zavarce"

    fun programar(c: Context) {
        var hora = LocalDateTime.now().withMonth(12).withDayOfMonth(31).withHour(23).withMinute(55).withSecond(0).withNano(0)
        if (!hora.isAfter(LocalDateTime.now())) hora = hora.plusYears(1)
        val aviso = PendingIntent.getBroadcast(c, 2355, Intent(c, AlarmaAnoNuevo::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val cuando = hora.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val alarmas = c.getSystemService(AlarmManager::class.java)
        runCatching { alarmas.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cuando, aviso) }
            .onFailure { alarmas.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cuando, aviso) }
    }

    private fun paquete(c: Context): String? {
        val elegida = c.getSharedPreferences("apps", Context.MODE_PRIVATE).getString("musica", null)
            ?.let { ComponentName.unflattenFromString(it)?.packageName }
        return (listOfNotNull(elegida) + listOf("app.morphe.android.apps.youtube.music",
            "app.revanced.android.apps.youtube.music", "com.google.android.apps.youtube.music", "com.spotify.music"))
            .firstOrNull { c.packageManager.getLaunchIntentForPackage(it) != null }
    }

    private fun sesion(c: Context, paquete: String): MediaController? = runCatching {
        c.getSystemService(MediaSessionManager::class.java)
            .getActiveSessions(ComponentName(c, Escucha::class.java))
            .firstOrNull { it.packageName == paquete }
    }.getOrNull()

    private fun sonando(c: Context, paquete: String): Boolean {
        val s = sesion(c, paquete) ?: return false
        val titulo = s.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.lowercase() ?: return false
        return s.playbackState?.state == PlaybackState.STATE_PLAYING &&
            (titulo.contains("cinco pa") || titulo.contains("5 pa"))
    }

    fun tocar(c: Context, terminado: () -> Unit = {}) {
        val app = paquete(c) ?: return terminado()
        val audio = c.getSystemService(AudioManager::class.java)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) < max * 0.4f)
            runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, (max * 0.6f).toInt(), 0) }

        var navegador: MediaBrowser? = null
        val activa = sesion(c, app)
        if (activa != null) {
            activa.transportControls.playFromSearch(BUSQUEDA, null)
        } else {
            // La app está cerrada: se despierta su servicio de música sin mostrarla.
            val servicio = c.packageManager.queryIntentServices(
                Intent(MediaBrowserService.SERVICE_INTERFACE).setPackage(app), 0).firstOrNull()?.serviceInfo
            if (servicio != null) {
                navegador = MediaBrowser(c, ComponentName(servicio.packageName, servicio.name),
                    object : MediaBrowser.ConnectionCallback() {
                        override fun onConnected() {
                            val token = navegador?.sessionToken ?: return
                            MediaController(c, token).transportControls.playFromSearch(BUSQUEDA, null)
                        }
                    }, null).also { it.connect() }
            }
        }

        val reloj = Handler(Looper.getMainLooper())
        // Si no está sonando esa canción, se pide abriendo la app.
        reloj.postDelayed({
            if (!sonando(c, app)) runCatching {
                c.startActivity(Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                    .setPackage(app)
                    .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                    .putExtra("query", BUSQUEDA)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { Toast.makeText(c, "No pude poner la canción de Año Nuevo", Toast.LENGTH_LONG).show() }
        }, 4000)
        reloj.postDelayed({ navegador?.disconnect(); terminado() }, 8000)
    }
}

class AlarmaAnoNuevo : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val pendiente = goAsync()
        AnoNuevo.tocar(c.applicationContext) { pendiente.finish() }
        AnoNuevo.programar(c)
    }
}

/** Las alarmas se borran al reiniciar o actualizar: se vuelven a crear. */
class Arranque : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = AnoNuevo.programar(c)
}
