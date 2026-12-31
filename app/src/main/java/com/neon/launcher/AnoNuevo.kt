package com.neon.launcher

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.*
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.time.LocalDateTime
import java.time.ZoneId

/** El 31 de diciembre a las 23:55 pone "Faltan cinco pa' las 12". */
object AnoNuevo {
    private const val ENLACE = "https://music.youtube.com/watch?v=5ijoWF9CiQI"

    fun programar(c: Context) {
        var hora = LocalDateTime.now().withMonth(12).withDayOfMonth(31).withHour(23).withMinute(55).withSecond(0).withNano(0)
        if (!hora.isAfter(LocalDateTime.now())) hora = hora.plusYears(1)
        val aviso = PendingIntent.getBroadcast(c, 2355, Intent(c, AlarmaAnoNuevo::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val cuando = hora.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val alarmas = c.getSystemService(AlarmManager::class.java)
        // Alarma de reloj: el ahorro de batería no la retrasa.
        runCatching { alarmas.setAlarmClock(AlarmManager.AlarmClockInfo(cuando, null), aviso) }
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

    fun tocar(c: Context, terminado: () -> Unit = {}) {
        val app = paquete(c) ?: run {
            Toast.makeText(c, "No encontré la app de música", Toast.LENGTH_LONG).show()
            return terminado()
        }
        val audio = c.getSystemService(AudioManager::class.java)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) < max * 0.4f)
            runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, (max * 0.6f).toInt(), 0) }

        // Se abre el enlace exacto de la canción, sin buscar por nombre.
        runCatching {
            c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ENLACE))
                .setPackage(app)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { Toast.makeText(c, "La app de música no pudo abrir el enlace", Toast.LENGTH_LONG).show() }

        val reloj = Handler(Looper.getMainLooper())
        // Si quedó cargada en pausa, se le da play (necesita el acceso a la música).
        reloj.postDelayed({
            val s = sesion(c, app)
            if (s != null && s.playbackState?.state != PlaybackState.STATE_PLAYING) s.transportControls.play()
        }, 5000)
        reloj.postDelayed({ terminado() }, 8000)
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
