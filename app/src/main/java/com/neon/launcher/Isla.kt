package com.neon.launcher

import android.app.Notification
import android.content.ComponentName
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.StatusBarNotification
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalTime

/** Píldora flotante bajo la cámara: música que suena y notificaciones nuevas. */
class Isla(private val s: Escucha) {
    private val ventanas = s.getSystemService(WindowManager::class.java)
    private val sesiones = s.getSystemService(MediaSessionManager::class.java)
    private val reloj = Handler(Looper.getMainLooper())
    private var vista: View? = null
    private var musica: MediaController? = null
    private var aviso: StatusBarNotification? = null
    private var abierta = false

    private val cambios = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = refrescar()
        override fun onPlaybackStateChanged(state: PlaybackState?) = refrescar()
    }
    private val lista = MediaSessionManager.OnActiveSessionsChangedListener { elegir(it) }
    private val finAviso = Runnable { aviso = null; refrescar() }
    private val plegar = Runnable { abierta = false; refrescar() }

    fun iniciar() {
        val yo = ComponentName(s, Escucha::class.java)
        sesiones.addOnActiveSessionsChangedListener(lista, yo)
        elegir(sesiones.getActiveSessions(yo))
    }

    fun cerrar() {
        sesiones.removeOnActiveSessionsChangedListener(lista)
        musica?.unregisterCallback(cambios)
        reloj.removeCallbacksAndMessages(null)
        quitar()
    }

    private fun elegir(todas: List<MediaController>?) {
        musica?.unregisterCallback(cambios)
        musica = todas?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: todas?.firstOrNull()
        musica?.registerCallback(cambios)
        refrescar()
    }

    fun avisar(n: StatusBarNotification) {
        aviso = n
        reloj.removeCallbacks(finAviso)
        reloj.postDelayed(finAviso, 4500)
        refrescar()
    }

    private fun quitar() {
        vista?.let { runCatching { ventanas.removeView(it) } }
        vista = null
    }

    fun refrescar() {
        quitar()
        // En horizontal (juegos, videos) no estorba.
        if (!Settings.canDrawOverlays(s) || s.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) return
        val n = aviso
        val estado = musica?.playbackState?.state
        val nueva = when {
            n != null -> pildoraAviso(n)
            !Escucha.lanzadorVisible && musica?.metadata != null &&
                (estado == PlaybackState.STATE_PLAYING || abierta) -> pildoraMusica()
            else -> return
        }
        val params = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(2)
        }
        runCatching { ventanas.addView(nueva, params); vista = nueva }
    }

    private fun dp(v: Int) = (v * s.resources.displayMetrics.density).toInt()
    private fun color() = when (LocalTime.now().hour) {
        in 5..11 -> 0xFF00F0FF.toInt()
        in 12..18 -> 0xFFFF2BD6.toInt()
        else -> 0xFF39FF14.toInt()
    }

    private fun caja(vertical: Boolean) = LinearLayout(s).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(7), dp(12), dp(7))
        background = GradientDrawable().apply {
            setColor(Color.BLACK)
            cornerRadius = dp(26).toFloat()
            setStroke(dp(1), color())
        }
    }

    private fun letras(t: CharSequence, tam: Float, c: Int = Color.WHITE) = TextView(s).apply {
        text = t
        textSize = tam
        setTextColor(c)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun pildoraAviso(n: StatusBarNotification) = caja(false).apply {
        val x = n.notification.extras
        addView(ImageView(s).apply {
            setImageDrawable(runCatching { s.packageManager.getApplicationIcon(n.packageName) }.getOrNull())
        }, dp(30), dp(30))
        val columna = LinearLayout(s).apply { orientation = LinearLayout.VERTICAL }
        columna.addView(letras(x.getCharSequence(Notification.EXTRA_TITLE) ?: "", 13f))
        columna.addView(letras(x.getCharSequence(Notification.EXTRA_TEXT) ?: "", 12f, color()))
        addView(columna, LinearLayout.LayoutParams(dp(220), -2).apply { marginStart = dp(10) })
        setOnClickListener {
            runCatching { n.notification.contentIntent?.send() }
            aviso = null
            refrescar()
        }
    }

    private fun pildoraMusica(): View {
        val datos = musica?.metadata
        val titulo = datos?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
        val arte = datos?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: datos?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val todo = caja(true)
        val fila = LinearLayout(s).apply { gravity = Gravity.CENTER_VERTICAL }
        fila.addView(ImageView(s).apply { setImageBitmap(arte) }, dp(26), dp(26))
        fila.addView(letras(titulo, 12f), LinearLayout.LayoutParams(dp(if (abierta) 220 else 96), -2)
            .apply { marginStart = dp(8); marginEnd = dp(8) })
        fila.addView(Ecualizador(s, color()).also { it.activo = true }, dp(18), dp(16))
        todo.addView(fila)
        if (abierta) {
            val botones = LinearLayout(s)
            val sonando = musica?.playbackState?.state == PlaybackState.STATE_PLAYING
            listOf<Pair<String, () -> Unit>>(
                "⏮︎" to { musica?.transportControls?.skipToPrevious() },
                (if (sonando) "⏸︎" else "▶︎") to {
                    if (sonando) musica?.transportControls?.pause() else musica?.transportControls?.play()
                },
                "⏭︎" to { musica?.transportControls?.skipToNext() }).forEach { (simbolo, accion) ->
                botones.addView(letras(simbolo, 24f, color()).apply {
                    gravity = Gravity.CENTER
                    setOnClickListener { accion(); reloj.removeCallbacks(plegar); reloj.postDelayed(plegar, 5000) }
                }, dp(70), dp(48))
            }
            todo.addView(botones)
        }
        todo.setOnClickListener {
            abierta = !abierta
            reloj.removeCallbacks(plegar)
            if (abierta) reloj.postDelayed(plegar, 5000)
            refrescar()
        }
        return todo
    }
}
