package com.neon.launcher

import android.app.Notification
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.text.TextUtils
import android.view.*
import android.view.animation.OvershootInterpolator
import android.widget.*
import kotlin.math.abs

/**
 * Isla sobre la cámara. Tocar abre la app, mantener pulsado expande, deslizar arriba pliega,
 * deslizar a un lado descarta y con dos actividades aparece una segunda burbuja.
 */
class Isla(private val s: Barra) {
    private enum class Tipo { LLAMADA, CRONOMETRO, MUSICA }

    private val ventanas = s.getSystemService(WindowManager::class.java)
    private val sesiones = s.getSystemService(MediaSessionManager::class.java)
    private val reloj = Handler(Looper.getMainLooper())
    private var vista: View? = null
    private var musica: MediaController? = null
    private var aviso: StatusBarNotification? = null
    private var instante: Pair<String, String>? = null
    private var expandida: Any? = null   // un Tipo o "historial"
    private var escuchando = false
    private var forma = ""
    private var descartada: String? = null
    private var arrastrandoBarra = false

    private val cambios = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) { descartada = null; s.refrescarIsla() }
        override fun onPlaybackStateChanged(state: PlaybackState?) = s.refrescarIsla()
    }
    private val lista = MediaSessionManager.OnActiveSessionsChangedListener { elegir(it); s.refrescarIsla() }
    private val finAviso = Runnable { aviso = null; instante = null; s.refrescarIsla() }
    private val plegar = Runnable { expandida = null; s.refrescarIsla() }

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
        instante = null
        temporizar(finAviso, 5000)
        s.refrescarIsla()
    }

    /** Aviso corto del sistema: cargando, silencio, auriculares. */
    fun mostrar(icono: String, texto: String) {
        instante = icono to texto
        aviso = null
        temporizar(finAviso, 2500)
        s.refrescarIsla()
    }

    private fun temporizar(r: Runnable, ms: Long) { reloj.removeCallbacks(r); reloj.postDelayed(r, ms) }

    fun quitar() {
        reloj.removeCallbacks(avance)
        vista?.let { runCatching { ventanas.removeView(it) } }
        vista = null
    }

    private fun activas() = runCatching { Escucha.instancia?.activeNotifications?.toList() }.getOrNull() ?: emptyList()
    private fun llamada() = activas().firstOrNull { it.notification.category == Notification.CATEGORY_CALL }
    private fun cronometro() = activas().firstOrNull {
        it.packageName != s.packageName && it.notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) &&
            it.notification.category != Notification.CATEGORY_CALL
    }
    private fun hayMusica() = musica?.metadata != null &&
        (musica?.playbackState?.state == PlaybackState.STATE_PLAYING || expandida == Tipo.MUSICA)

    fun refrescar() {
        conectar()
        quitar()
        val actividades = listOfNotNull(
            Tipo.LLAMADA.takeIf { llamada() != null },
            Tipo.CRONOMETRO.takeIf { cronometro() != null },
            Tipo.MUSICA.takeIf { hayMusica() }).filter { it.name != descartada }
        val n = aviso
        val breve = instante
        val abierta = expandida
        val nueva: View
        val nombre: String
        when {
            abierta == "historial" -> { nueva = historial(); nombre = "historial" }
            abierta is Tipo && abierta in actividades -> { nueva = grande(abierta); nombre = "grande $abierta" }
            n != null -> { nueva = banner(n); nombre = "aviso ${n.key}" }
            breve != null -> { nueva = momento(breve); nombre = "instante ${breve.second}" }
            actividades.isNotEmpty() -> { nueva = compacta(actividades); nombre = "compacta $actividades" }
            else -> { nueva = reposo(); nombre = "reposo" }
        }
        val params = s.parametros(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
            .apply { y = dp(4) }
        runCatching { ventanas.addView(nueva, params); vista = nueva }
        if (nombre != forma) {
            forma = nombre
            nueva.scaleX = 0.55f
            nueva.scaleY = 0.7f
            nueva.pivotY = 0f
            nueva.post { nueva.pivotX = nueva.width / 2f }
            nueva.animate().scaleX(1f).scaleY(1f).setDuration(320).setInterpolator(OvershootInterpolator(1.4f)).start()
        }
        reloj.removeCallbacks(avance)
        avance.run()
    }

    // ---------- piezas ----------

    private fun dp(v: Int) = s.dp(v)
    private fun color() = s.color()

    private fun fondo(radio: Int) = GradientDrawable().apply {
        setColor(Color.BLACK)
        cornerRadius = dp(radio).toFloat()
        setStroke(dp(1), (color() and 0x00FFFFFF) or 0x66000000)
    }

    private fun letras(t: CharSequence, tam: Float, c: Int = Color.WHITE, lineas: Int = 1) = TextView(s).apply {
        text = t
        textSize = tam
        setTextColor(c)
        maxLines = lineas
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun imagenApp(paquete: String) = ImageView(s).apply {
        setImageDrawable(runCatching { s.packageManager.getApplicationIcon(paquete) }.getOrNull())
    }

    private fun caratula() = ImageView(s).apply {
        val d = musica?.metadata
        setImageBitmap(d?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: d?.getBitmap(MediaMetadata.METADATA_KEY_ART))
        scaleType = ImageView.ScaleType.CENTER_CROP
    }

    private fun contador(n: StatusBarNotification, tam: Float) = Chronometer(s).apply {
        val abajo = n.notification.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)
        base = SystemClock.elapsedRealtime() + (n.notification.`when` - System.currentTimeMillis())
        isCountDown = abajo
        textSize = tam
        setTextColor(0xFFFF9F0A.toInt())
        start()
    }

    /** Gestos comunes. Deslizar abajo sobre la isla plegada sigue abriendo el panel. */
    private fun gestos(v: View, tocar: () -> Unit, mantener: () -> Unit, lado: () -> Unit = {}) {
        var x0 = 0f
        var y0 = 0f
        var hecho = false
        val largo = Runnable { hecho = true; v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); mantener() }
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { x0 = e.rawX; y0 = e.rawY; hecho = false; reloj.postDelayed(largo, 350) }
                MotionEvent.ACTION_MOVE -> if (!hecho) {
                    val dx = e.rawX - x0
                    val dy = e.rawY - y0
                    if (abs(dx) > dp(30) || abs(dy) > dp(20)) {
                        hecho = true
                        reloj.removeCallbacks(largo)
                        when {
                            abs(dx) > abs(dy) -> lado()
                            dy < 0 -> { expandida = null; aviso = null; instante = null; s.refrescarIsla() }
                            else -> s.abrirPanel()
                        }
                    }
                }
                MotionEvent.ACTION_UP -> { reloj.removeCallbacks(largo); if (!hecho) tocar() }
                MotionEvent.ACTION_CANCEL -> reloj.removeCallbacks(largo)
                MotionEvent.ACTION_OUTSIDE -> if (expandida != null) plegar.run()
            }
            true
        }
    }

    private fun expandir(que: Any) {
        expandida = que
        temporizar(plegar, 8000)
        s.refrescarIsla()
    }

    private fun abrirAviso(n: StatusBarNotification) {
        expandida = null
        aviso = null
        s.refrescarIsla()
        s.abrirNotificacion(n)
    }

    private fun abrirApp(paquete: String?) {
        val i = paquete?.let { s.packageManager.getLaunchIntentForPackage(it) } ?: return
        runCatching { s.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    // ---------- estados ----------

    // Debe ser un contenedor: un View vacío con "wrap_content" ocupa toda la pantalla.
    private fun reposo() = FrameLayout(s).apply {
        background = fondo(22)
        minimumWidth = dp(92)
        minimumHeight = dp(24)
        gestos(this, { expandir("historial") }, { expandir("historial") })
    }

    private fun compacta(actividades: List<Tipo>): View {
        val fila = LinearLayout(s).apply { gravity = Gravity.CENTER_VERTICAL }
        val principal = actividades.first()
        val pildora = LinearLayout(s).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = fondo(22)
            minimumHeight = dp(26)
            setPadding(dp(10), dp(2), dp(10), dp(2))
        }
        val camara = View(s)
        when (principal) {
            Tipo.LLAMADA -> {
                pildora.addView(letras("📞", 13f))
                pildora.addView(camara, dp(52), 1)
                val n = llamada()
                if (n != null && n.notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
                    pildora.addView(contador(n, 12f))
                else pildora.addView(letras("Llamada", 12f, 0xFF30D158.toInt()))
            }
            Tipo.CRONOMETRO -> {
                pildora.addView(letras("⏱", 13f))
                pildora.addView(camara, dp(52), 1)
                cronometro()?.let { pildora.addView(contador(it, 12f)) }
            }
            Tipo.MUSICA -> {
                pildora.addView(caratula(), dp(20), dp(20))
                pildora.addView(camara, dp(52), 1)
                pildora.addView(Ecualizador(s, color()).also { it.activo = true }, dp(18), dp(14))
            }
        }
        val paquete = when (principal) {
            Tipo.LLAMADA -> llamada()?.packageName
            Tipo.CRONOMETRO -> cronometro()?.packageName
            Tipo.MUSICA -> musica?.packageName
        }
        gestos(pildora, { abrirApp(paquete) }, { expandir(principal) }, { descartada = principal.name; s.refrescarIsla() })
        fila.addView(pildora)
        actividades.getOrNull(1)?.let { otra ->
            val burbuja = FrameLayout(s).apply { background = fondo(14); setPadding(dp(4), dp(4), dp(4), dp(4)) }
            if (otra == Tipo.MUSICA) burbuja.addView(caratula(), FrameLayout.LayoutParams(dp(18), dp(18)))
            else burbuja.addView(letras(if (otra == Tipo.CRONOMETRO) "⏱" else "📞", 12f), FrameLayout.LayoutParams(dp(18), dp(18)))
            gestos(burbuja, { expandir(otra) }, { expandir(otra) })
            fila.addView(burbuja, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        }
        return fila
    }

    private fun tarjeta() = LinearLayout(s).apply {
        orientation = LinearLayout.VERTICAL
        background = fondo(34)
        setPadding(dp(18), s.altoBarra(), dp(18), dp(14))
        minimumWidth = s.resources.displayMetrics.widthPixels - dp(20)
    }

    private fun ancho() = s.resources.displayMetrics.widthPixels - dp(20)

    private fun momento(dato: Pair<String, String>) = LinearLayout(s).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = fondo(22)
        minimumHeight = dp(28)
        setPadding(dp(12), dp(2), dp(12), dp(2))
        addView(letras(dato.first, 13f))
        addView(View(s), dp(52), 1)
        addView(letras(dato.second, 12f, color()))
    }

    private fun banner(n: StatusBarNotification): View {
        val caja = tarjeta()
        caja.addView(filaAviso(n.packageName, titulo(n), cuerpo(n)), ancho() - dp(36), -2)
        gestos(caja, { abrirAviso(n) }, { expandir("historial") }, { aviso = null; s.refrescarIsla() })
        return caja
    }

    private fun titulo(n: StatusBarNotification) = n.notification.extras.getCharSequence(Notification.EXTRA_TITLE) ?: ""
    private fun cuerpo(n: StatusBarNotification) = n.notification.extras.getCharSequence(Notification.EXTRA_TEXT) ?: ""

    private fun filaAviso(paquete: String, titulo: CharSequence, texto: CharSequence) = LinearLayout(s).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(imagenApp(paquete), dp(34), dp(34))
        val columna = LinearLayout(s).apply { orientation = LinearLayout.VERTICAL }
        columna.addView(letras(titulo, 14f))
        columna.addView(letras(texto, 13f, 0xFFB0B0B8.toInt(), 2))
        addView(columna, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
    }

    private fun historial(): View {
        val caja = tarjeta()
        val filas = LinearLayout(s).apply { orientation = LinearLayout.VERTICAL }
        if (Escucha.historial.isEmpty()) filas.addView(letras("Aún no llegó ningún mensaje", 13f, 0xFFB0B0B8.toInt()))
        Escucha.historial.forEach { n ->
            val fila = filaAviso(n.packageName, titulo(n), cuerpo(n))
            fila.setPadding(0, dp(8), 0, dp(8))
            fila.setOnClickListener { abrirAviso(n) }
            filas.addView(fila, -1, -2)
        }
        val scroll = ScrollView(s).apply {
            addView(filas)
            setOnTouchListener { _, _ -> temporizar(plegar, 8000); false }
        }
        caja.addView(scroll, ancho() - dp(36), if (Escucha.historial.size > 4) dp(280) else -2)
        caja.addView(letras("⌃ Cerrar", 13f, color()).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
            setOnClickListener { plegar.run() }
        }, ancho() - dp(36), -2)
        caja.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_OUTSIDE) plegar.run(); false }
        return caja
    }

    private var barra: SeekBar? = null
    private var antes: TextView? = null
    private var despues: TextView? = null

    private fun grande(tipo: Tipo): View {
        val caja = tarjeta()
        val dentro = ancho() - dp(36)
        when (tipo) {
            Tipo.MUSICA -> {
                val d = musica?.metadata
                val cabecera = LinearLayout(s).apply { gravity = Gravity.CENTER_VERTICAL }
                cabecera.addView(caratula(), dp(58), dp(58))
                val columna = LinearLayout(s).apply { orientation = LinearLayout.VERTICAL }
                columna.addView(letras(d?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "", 16f))
                columna.addView(letras(d?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "", 13f, 0xFFB0B0B8.toInt()))
                cabecera.addView(columna, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12); marginEnd = dp(8) })
                cabecera.addView(Ecualizador(s, color()).also { it.activo = true }, dp(22), dp(18))
                cabecera.setOnClickListener { expandida = null; abrirApp(musica?.packageName); s.refrescarIsla() }
                caja.addView(cabecera, dentro, -2)

                val linea = LinearLayout(s).apply { gravity = Gravity.CENTER_VERTICAL }
                antes = letras("0:00", 11f, 0xFFB0B0B8.toInt())
                despues = letras("0:00", 11f, 0xFFB0B0B8.toInt())
                barra = SeekBar(s).apply {
                    max = 1000
                    progressTintList = ColorStateList.valueOf(Color.WHITE)
                    thumbTintList = ColorStateList.valueOf(Color.WHITE)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) {}
                        override fun onStartTrackingTouch(b: SeekBar?) { arrastrandoBarra = true; reloj.removeCallbacks(plegar) }
                        override fun onStopTrackingTouch(b: SeekBar) {
                            arrastrandoBarra = false
                            musica?.transportControls?.seekTo(duracion() * b.progress / 1000)
                            temporizar(plegar, 8000)
                        }
                    })
                }
                linea.addView(antes)
                linea.addView(barra, LinearLayout.LayoutParams(0, dp(34), 1f))
                linea.addView(despues)
                caja.addView(linea, dentro, -2)

                val botones = LinearLayout(s)
                val sonando = musica?.playbackState?.state == PlaybackState.STATE_PLAYING
                listOf("⏮︎", if (sonando) "⏸︎" else "▶︎", "⏭︎").forEachIndexed { i, simbolo ->
                    botones.addView(letras(simbolo, 28f).apply {
                        gravity = Gravity.CENTER
                        setOnClickListener {
                            val c = musica?.transportControls
                            if (i == 0) c?.skipToPrevious() else if (i == 2) c?.skipToNext()
                            else if (sonando) c?.pause() else c?.play()
                            temporizar(plegar, 8000)
                        }
                    }, LinearLayout.LayoutParams(0, dp(50), 1f))
                }
                caja.addView(botones, dentro, -2)
            }
            Tipo.LLAMADA, Tipo.CRONOMETRO -> {
                val n = if (tipo == Tipo.LLAMADA) llamada() else cronometro()
                if (n != null) {
                    val fila = filaAviso(n.packageName, titulo(n), cuerpo(n))
                    fila.setOnClickListener { abrirAviso(n) }
                    if (tipo == Tipo.CRONOMETRO) fila.addView(contador(n, 26f))
                    caja.addView(fila, dentro, -2)
                    // Botones de la propia notificación: contestar, colgar, pausar…
                    val botones = LinearLayout(s)
                    n.notification.actions?.filter { it.remoteInputs == null }?.take(3)?.forEach { a ->
                        botones.addView(letras(a.title ?: "", 14f, color()).apply {
                            gravity = Gravity.CENTER
                            setPadding(0, dp(14), 0, dp(6))
                            setOnClickListener { runCatching { a.actionIntent.send() } }
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                    }
                    caja.addView(botones, dentro, -2)
                }
            }
        }
        caja.setOnTouchListener(object : View.OnTouchListener {
            var y0 = 0f
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                if (e.action == MotionEvent.ACTION_DOWN) y0 = e.rawY
                if (e.action == MotionEvent.ACTION_OUTSIDE || (e.action == MotionEvent.ACTION_UP && y0 - e.rawY > dp(20)))
                    plegar.run()
                return true
            }
        })
        return caja
    }

    private fun duracion() = musica?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
    private fun minutos(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

    private val avance = object : Runnable {
        override fun run() {
            if (expandida != Tipo.MUSICA) return
            val estado = musica?.playbackState ?: return
            val total = duracion()
            if (total <= 0) return
            val extra = if (estado.state == PlaybackState.STATE_PLAYING)
                ((SystemClock.elapsedRealtime() - estado.lastPositionUpdateTime) * estado.playbackSpeed).toLong() else 0L
            val ahora = (estado.position + extra).coerceIn(0, total)
            if (!arrastrandoBarra) barra?.progress = (ahora * 1000 / total).toInt()
            antes?.text = minutos(ahora)
            despues?.text = "-" + minutos(total - ahora)
            reloj.postDelayed(this, 1000)
        }
    }
}
