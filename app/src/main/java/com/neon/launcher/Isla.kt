package com.neon.launcher

import android.app.Notification
import android.content.ComponentName
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.StatusBarNotification
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Isla sobre la cámara: siempre visible, con la música que suena y los avisos nuevos. */
class Isla(private val s: Barra) {
    private val ventanas = s.getSystemService(WindowManager::class.java)
    private val sesiones = s.getSystemService(MediaSessionManager::class.java)
    private val reloj = Handler(Looper.getMainLooper())
    private var vista: View? = null
    private var musica: MediaController? = null
    private var aviso: StatusBarNotification? = null
    private var abierta = false
    private var escuchando = false

    private val cambios = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = s.refrescarIsla()
        override fun onPlaybackStateChanged(state: PlaybackState?) = s.refrescarIsla()
    }
    private val lista = MediaSessionManager.OnActiveSessionsChangedListener { elegir(it); s.refrescarIsla() }
    private val finAviso = Runnable { aviso = null; s.refrescarIsla() }
    private val plegar = Runnable { abierta = false; s.refrescarIsla() }

    /** Necesita el acceso a notificaciones; si aún no está, se reintenta en el siguiente refresco. */
    private fun conectar() {
        if (escuchando) return
        runCatching {
            val yo = ComponentName(s, Escucha::class.java)
            sesiones.addOnActiveSessionsChangedListener(lista, yo)
            elegir(sesiones.getActiveSessions(yo))
            escuchando = true
        }
    }

    private fun elegir(todas: List<MediaController>?) {
        musica?.unregisterCallback(cambios)
        musica = todas?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: todas?.firstOrNull()
        musica?.registerCallback(cambios)
    }

    fun avisar(n: StatusBarNotification) {
        aviso = n
        reloj.removeCallbacks(finAviso)
        reloj.postDelayed(finAviso, 4500)
        s.refrescarIsla()
    }

    fun quitar() {
        vista?.let { runCatching { ventanas.removeView(it) } }
        vista = null
    }

    fun refrescar() {
        conectar()
        quitar()
        val n = aviso
        val estado = musica?.playbackState?.state
        val nueva = when {
            n != null -> pildoraAviso(n)
            musica?.metadata != null && (estado == PlaybackState.STATE_PLAYING || abierta) -> pildoraMusica()
            else -> caja(false).apply { minimumWidth = dp(92); minimumHeight = dp(24) }
        }
        val params = s.parametros(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE).apply { y = dp(4) }
        s.bajarAbrePanel(nueva)
        runCatching { ventanas.addView(nueva, params); vista = nueva }
    }

    private fun dp(v: Int) = s.dp(v)
    private fun color() = s.color()

    private fun caja(vertical: Boolean) = LinearLayout(s).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(2), dp(10), dp(2))
        background = GradientDrawable().apply {
            setColor(Color.BLACK)
            cornerRadius = dp(22).toFloat()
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
        setPadding(dp(14), s.altoBarra(), dp(14), dp(10))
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
            s.refrescarIsla()
        }
    }

    private fun pildoraMusica(): View {
        val datos = musica?.metadata
        val titulo = datos?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
        val arte = datos?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: datos?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val todo = caja(true)
        val fila = LinearLayout(s).apply { gravity = Gravity.CENTER_VERTICAL }
        fila.addView(ImageView(s).apply { setImageBitmap(arte) }, dp(20), dp(20))
        // Plegada deja un hueco en medio para la cámara.
        if (abierta) fila.addView(letras(titulo, 13f), LinearLayout.LayoutParams(dp(210), -2)
            .apply { marginStart = dp(10); marginEnd = dp(10) })
        else fila.addView(View(s), dp(52), dp(1))
        fila.addView(Ecualizador(s, color()).also { it.activo = true }, dp(18), dp(14))
        if (abierta) todo.setPadding(dp(14), s.altoBarra(), dp(14), dp(6))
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
            s.refrescarIsla()
        }
        return todo
    }
}
