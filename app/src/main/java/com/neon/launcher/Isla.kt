package com.neon.launcher

import android.Manifest
import android.app.Notification
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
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
 * Isla sobre la cámara. Tocar abre la app; mantener o deslizar abajo expande; deslizar hacia el
 * centro contrae; deslizar hacia fuera recupera o cambia de actividad.
 */
class Isla(private val s: Barra) {
    private val ventanas = s.getSystemService(WindowManager::class.java)
    private val sesiones = s.getSystemService(MediaSessionManager::class.java)
    private val reloj = Handler(Looper.getMainLooper())
    private var vista: View? = null
    private var musica: MediaController? = null
    private var aviso: StatusBarNotification? = null
    private var instante: Pair<String, String>? = null
    private var expandida: Any? = null   // un Tipo o "centro"
    private var preferida: Tipo? = null
    private val ocultas = mutableSetOf<Tipo>()
    private var sonandoLlamada: String? = null
    private var escuchando = false
    private var forma = ""
    private var firma = ""
    private var arrastrandoBarra = false

    /** Las pone Barra: linterna, cámara y micrófono en uso. */
    var linterna = false
    var camara = false
    var microfono = false

    /** 0 sin PC, 1 conectado solo cargando, 2 transfiriendo archivos. */
    private var usb = 0
    fun estadoUsb(nuevo: Int) {
        if (nuevo == usb) return
        // Al enchufar a la PC la isla se abre sola para elegir el modo.
        if (usb == 0) { expandida = Tipo.USB; temporizar(plegar, 12000) }
        usb = nuevo
        s.refrescarIsla()
    }

    private val cambios = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) { ocultas.remove(Tipo.MUSICA); s.refrescarIsla() }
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
    fun mostrar(icono: String, texto: String, ms: Long = 2500) {
        instante = icono to texto
        aviso = null
        temporizar(finAviso, ms)
        s.refrescarIsla()
    }

    private fun temporizar(r: Runnable, ms: Long) { reloj.removeCallbacks(r); reloj.postDelayed(r, ms) }

    fun quitar() {
        reloj.removeCallbacks(avance)
        vista?.let { runCatching { ventanas.removeView(it) } }
        vista = null
        firma = ""
    }

    // ---------- actividades ----------

    private fun activas() = runCatching { Escucha.instancia?.activeNotifications?.toList() }.getOrNull() ?: emptyList()
    private fun aviso(t: Tipo) = activas().firstOrNull { it.packageName != s.packageName && Actividades.tipo(it) == t }

    private fun presentes(): List<Tipo> {
        val vivos = activas().filter { it.packageName != s.packageName }.mapNotNull { Actividades.tipo(it) }.toSet()
        return Tipo.values().filter {
            when (it) {
                Tipo.TEMPORIZADOR -> Herramientas.fin > 0 || Herramientas.sonando
                Tipo.CRONOMETRO -> Herramientas.hayCrono || it in vivos
                Tipo.GRABANDO -> Grabadora.desde > 0
                Tipo.LINTERNA -> linterna
                Tipo.USB -> usb > 0
                Tipo.MUSICA -> musica?.metadata != null &&
                    (musica?.playbackState?.state == PlaybackState.STATE_PLAYING || expandida == Tipo.MUSICA)
                else -> it in vivos
            }
        }
    }

    private fun silencio() = s.getSystemService(AudioManager::class.java).ringerMode != AudioManager.RINGER_MODE_NORMAL

    /** Todo lo que cambia el dibujo: si no cambia, no se vuelve a crear la ventana. */
    private fun huella(actividades: List<Tipo>): String {
        val avisos = activas().filter { Actividades.tipo(it) != null }.joinToString {
            val x = it.notification.extras
            "${it.key}${titulo(it)}${cuerpo(it)}${x.getInt(Notification.EXTRA_PROGRESS)}${it.notification.actions?.size}"
        }
        return "$usb|$actividades|$avisos|${musica?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)}|" +
            "${musica?.playbackState?.state}|$camara$microfono${silencio()}|${Herramientas.fin}|" +
            "${Herramientas.corriendo}${Herramientas.sonando}|${Escucha.historial.size}${Escucha.historial.firstOrNull()?.postTime}"
    }

    fun refrescar() {
        conectar()
        val presentes = presentes()
        ocultas.retainAll(presentes.toSet())

        // Una llamada entrante se abre sola, una sola vez.
        val entrante = aviso(Tipo.LLAMADA)?.takeIf {
            !it.notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) &&
                (it.notification.fullScreenIntent != null)
        }
        if (entrante != null && entrante.key != sonandoLlamada) expandida = Tipo.LLAMADA
        sonandoLlamada = entrante?.key
        if (Herramientas.sonando) expandida = Tipo.TEMPORIZADOR

        var actividades = presentes.filter { it !in ocultas }
        preferida?.let { p -> if (p in actividades) actividades = listOf(p) + (actividades - p) }
        val n = aviso
        val breve = instante
        val abierta = expandida
        val nombre = when {
            abierta == "centro" -> "centro"
            abierta == "minutos" -> "minutos"
            abierta is Tipo && abierta in presentes -> "grande $abierta"
            n != null -> "aviso ${n.key}"
            breve != null -> "instante ${breve.second}"
            actividades.isNotEmpty() -> "compacta ${actividades.take(2)}"
            else -> "reposo"
        }
        val nuevaFirma = nombre + huella(actividades)
        if (nuevaFirma == firma && vista != null) return
        quitar()
        firma = nuevaFirma

        barra = null
        val nueva: View = when {
            abierta == "centro" -> centro()
            abierta == "minutos" -> minutosTemporizador()
            abierta is Tipo && abierta in presentes -> grande(abierta, presentes)
            n != null -> banner(n)
            breve != null -> momento(breve)
            actividades.isNotEmpty() -> compacta(actividades)
            else -> reposo()
        }
        val corte = recorte()
        val params = s.parametros(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
            .apply { y = if (corte == null) dp(4) else maxOf(0, corte.centerY() - dp(PILDORA) / 2) }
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

    private val PILDORA = 30

    private fun dp(v: Int) = s.dp(v)
    private fun color() = s.color()
    private val gris = 0xFFB0B0B8.toInt()
    private val verde = 0xFF30D158.toInt()
    private val naranja = 0xFFFF9F0A.toInt()
    private val rojo = 0xFFFF453A.toInt()

    /** Agujero de la cámara, para rodearlo con la isla. */
    private fun recorte(): Rect? = runCatching {
        ventanas.maximumWindowMetrics.windowInsets.displayCutout?.boundingRectTop?.takeIf { !it.isEmpty }
    }.getOrNull()

    private fun huecoCamara() = maxOf(dp(52), (recorte()?.width() ?: 0) + dp(16))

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

    private fun punto(c: Int) = View(s).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c) }
    }

    /** Puntos de privacidad: verde cámara, naranja micrófono. Siempre con tamaño fijo. */
    private fun privacidad(fila: LinearLayout) {
        listOfNotNull(verde.takeIf { camara }, naranja.takeIf { microfono }).forEach {
            fila.addView(punto(it), LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginStart = dp(5) })
        }
    }

    private fun crono(base: Long, atras: Boolean, tam: Float, c: Int, corre: Boolean = true) = Chronometer(s).apply {
        this.base = base
        isCountDown = atras
        textSize = tam
        setTextColor(c)
        if (corre) start()
    }

    private fun contador(n: StatusBarNotification, tam: Float) = crono(
        SystemClock.elapsedRealtime() + (n.notification.`when` - System.currentTimeMillis()),
        n.notification.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN), tam, naranja)

    private fun cronoPropio(tam: Float) = crono(SystemClock.elapsedRealtime() - Herramientas.transcurrido(),
        false, tam, naranja, Herramientas.corriendo)

    private fun porcentaje(n: StatusBarNotification): String {
        val x = n.notification.extras
        val max = x.getInt(Notification.EXTRA_PROGRESS_MAX)
        return if (max > 0) "${x.getInt(Notification.EXTRA_PROGRESS) * 100L / max} %" else ""
    }

    /** Icono grande de la notificación: en los mapas es la flecha del próximo giro. */
    private fun imagenAviso(n: StatusBarNotification) = ImageView(s).apply {
        val grande = runCatching { n.notification.getLargeIcon()?.loadDrawable(s) }.getOrNull()
        setImageDrawable(grande ?: runCatching { s.packageManager.getApplicationIcon(n.packageName) }.getOrNull())
    }

    /** Gestos comunes de la isla plegada. */
    private fun gestos(v: View, tocar: () -> Unit, mantener: () -> Unit,
                       lado: (haciaCentro: Boolean) -> Unit = {}) {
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
                    if (abs(dx) > dp(24) || abs(dy) > dp(18)) {
                        hecho = true
                        reloj.removeCallbacks(largo)
                        when {
                            abs(dx) > abs(dy) -> lado(dx * (s.resources.displayMetrics.widthPixels / 2 - x0) > 0)
                            dy < 0 -> { expandida = null; aviso = null; instante = null; s.refrescarIsla() }
                            else -> mantener()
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
        if (que == Tipo.LLAMADA) reloj.removeCallbacks(plegar) else temporizar(plegar, 10000)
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
        expandida = null
        runCatching { s.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        s.refrescarIsla()
    }

    private fun abrir(t: Tipo) {
        if (t == Tipo.MUSICA) return abrirApp(musica?.packageName)
        val n = aviso(t)
        if (n != null) abrirAviso(n) else expandir(t)
    }

    // ---------- estados ----------

    // Contenedor y no View: un View vacío con "wrap_content" ocupa toda la pantalla.
    private fun reposo() = LinearLayout(s).apply {
        gravity = Gravity.CENTER
        background = fondo(22)
        minimumWidth = dp(96)
        minimumHeight = dp(PILDORA)
        if (silencio()) {
            setPadding(dp(8), 0, dp(8), 0)
            addView(letras("🔕", 10f))
            addView(View(s), LinearLayout.LayoutParams(huecoCamara(), 1))
        }
        privacidad(this)
        gestos(this, { expandir("centro") }, { expandir("centro") }, { ocultas.clear(); s.refrescarIsla() })
    }

    /** Lo que se ve a cada lado de la cámara. */
    private fun lados(t: Tipo): Pair<View, View> = when (t) {
        Tipo.LLAMADA -> {
            val n = aviso(t)
            letras("📞", 13f) to if (n != null && n.notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
                contador(n, 12f).also { it.setTextColor(verde) } else letras("Llamada", 12f, verde)
        }
        Tipo.NAVEGACION -> {
            val n = aviso(t)
            (n?.let { imagenAviso(it) } ?: letras("🧭", 13f)) to
                letras(n?.let { titulo(it) } ?: "", 12f, verde).also { it.maxWidth = dp(90) }
        }
        Tipo.TEMPORIZADOR -> letras("⏲", 13f) to
            if (Herramientas.sonando) letras("¡Tiempo!", 12f, naranja) else crono(Herramientas.fin, true, 12f, naranja)
        Tipo.CRONOMETRO -> letras("⏱", 13f) to
            (if (Herramientas.hayCrono) cronoPropio(12f) else aviso(t)?.let { contador(it, 12f) } ?: letras("", 12f))
        Tipo.GRABANDO -> letras("🎙", 13f) to crono(Grabadora.desde, false, 12f, rojo)
        Tipo.PANTALLA -> letras("⏺", 13f, rojo) to letras("Pantalla", 12f, rojo)
        Tipo.VIAJE -> {
            val n = aviso(t)
            (n?.let { imagenApp(it.packageName) } ?: letras("🚗", 13f)) to
                letras(n?.let { titulo(it) } ?: "", 12f, color()).also { it.maxWidth = dp(90) }
        }
        Tipo.PROGRESO -> {
            val n = aviso(t)
            (n?.let { imagenApp(it.packageName) } ?: letras("⇅", 13f)) to
                letras(n?.let { porcentaje(it) } ?: "", 12f, color())
        }
        Tipo.USB -> letras("🔌", 13f) to letras(if (usb == 2) "Archivos" else "USB", 12f, color())
        Tipo.LINTERNA -> letras("🔦", 13f) to letras("Encendida", 12f, 0xFFFFD60A.toInt())
        Tipo.MUSICA -> caratula() to Ecualizador(s, color()).also { it.activo = true }
    }

    private fun tamano(v: View) = when (v) {
        is ImageView -> LinearLayout.LayoutParams(dp(20), dp(20))
        is Ecualizador -> LinearLayout.LayoutParams(dp(18), dp(14))
        else -> LinearLayout.LayoutParams(-2, -2)
    }

    private fun compacta(actividades: List<Tipo>): View {
        val fila = LinearLayout(s).apply { gravity = Gravity.CENTER_VERTICAL }
        val principal = actividades.first()
        val pildora = LinearLayout(s).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = fondo(22)
            minimumHeight = dp(PILDORA)
            setPadding(dp(10), dp(2), dp(10), dp(2))
        }
        val (izquierda, derecha) = lados(principal)
        pildora.addView(izquierda, tamano(izquierda))
        pildora.addView(View(s), LinearLayout.LayoutParams(huecoCamara(), 1))
        pildora.addView(derecha, tamano(derecha))
        privacidad(pildora)
        gestos(pildora, { abrir(principal) }, { expandir(principal) }, { haciaCentro ->
            if (haciaCentro) ocultas.add(principal)
            else if (ocultas.isNotEmpty()) ocultas.clear()
            else preferida = actividades.getOrNull(1)
            s.refrescarIsla()
        })
        fila.addView(pildora)
        actividades.getOrNull(1)?.let { otra ->
            val burbuja = LinearLayout(s).apply {
                gravity = Gravity.CENTER
                background = fondo(15)
                minimumWidth = dp(PILDORA)
                minimumHeight = dp(PILDORA)
            }
            val icono = lados(otra).first
            burbuja.addView(icono, tamano(icono))
            // Tocar la burbuja intercambia las dos actividades.
            gestos(burbuja, { preferida = otra; s.refrescarIsla() }, { expandir(otra) })
            fila.addView(burbuja, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        }
        return fila
    }

    private fun tarjeta() = LinearLayout(s).apply {
        orientation = LinearLayout.VERTICAL
        background = fondo(34)
        setPadding(dp(18), s.altoBarra() + dp(4), dp(18), dp(14))
        minimumWidth = s.resources.displayMetrics.widthPixels - dp(20)
    }

    private fun ancho() = s.resources.displayMetrics.widthPixels - dp(20)
    private fun dentro() = ancho() - dp(36)

    private fun momento(dato: Pair<String, String>) = LinearLayout(s).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = fondo(22)
        minimumHeight = dp(PILDORA)
        setPadding(dp(12), dp(2), dp(12), dp(2))
        val icono = letras(dato.first, 14f)
        addView(icono)
        addView(View(s), LinearLayout.LayoutParams(huecoCamara(), 1))
        addView(letras(dato.second, 12f, color()).also { it.maxWidth = dp(120) })
        privacidad(this)
        // Animación del icono, al estilo de la confirmación de desbloqueo.
        icono.scaleX = 0f
        icono.scaleY = 0f
        icono.animate().scaleX(1f).scaleY(1f).rotationBy(360f).setDuration(450)
            .setInterpolator(OvershootInterpolator()).start()
    }

    private fun banner(n: StatusBarNotification): View {
        val caja = tarjeta()
        if (Actividades.esPago(n)) caja.addView(letras("💳  Aviso de pago", 13f, verde))
        caja.addView(filaAviso(n.packageName, titulo(n), cuerpo(n)), dentro(), -2)
        gestos(caja, { abrirAviso(n) }, { expandir("centro") }, { aviso = null; Escucha.borrar(n); s.refrescarIsla() })
        return caja
    }

    private fun titulo(n: StatusBarNotification) = n.notification.extras.getCharSequence(Notification.EXTRA_TITLE) ?: ""
    private fun cuerpo(n: StatusBarNotification) = n.notification.extras.getCharSequence(Notification.EXTRA_TEXT) ?: ""

    private fun filaAviso(paquete: String, titulo: CharSequence, texto: CharSequence,
                          imagen: View = imagenApp(paquete)) = LinearLayout(s).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(imagen, dp(38), dp(38))
        val columna = LinearLayout(s).apply { orientation = LinearLayout.VERTICAL }
        columna.addView(letras(titulo, 15f))
        columna.addView(letras(texto, 13f, gris, 2))
        addView(columna, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12); marginEnd = dp(8) })
    }

    private fun botones(caja: LinearLayout, lista: List<Pair<CharSequence, () -> Unit>>, tam: Float = 15f) {
        val fila = LinearLayout(s)
        lista.forEach { (nombre, accion) ->
            fila.addView(letras(nombre, tam, color(), 2).apply {
                gravity = Gravity.CENTER
                setPadding(dp(2), dp(12), dp(2), dp(10))
                setOnClickListener { accion() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        caja.addView(fila, dentro(), -2)
    }

    private fun identificarCancion() {
        val google = Intent("com.google.android.googlequicksearchbox.MUSIC_SEARCH")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        expandida = null
        if (runCatching { s.startActivity(google) }.isSuccess) return s.refrescarIsla()
        if (s.packageManager.getLaunchIntentForPackage("com.shazam.android") != null) abrirApp("com.shazam.android")
        else mostrar("🔎", "Instala Shazam")
    }

    private fun puente(que: String) {
        expandida = null
        runCatching {
            s.startActivity(Intent(s, Puente::class.java).putExtra("que", que).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        s.refrescarIsla()
    }

    /** Centro de la isla: herramientas e historial de mensajes. */
    private fun centro(): View {
        val caja = tarjeta()
        botones(caja, listOf<Pair<CharSequence, () -> Unit>>("🤖  Hablar con Jarvis" to {
            expandida = null
            runCatching { s.startActivity(Intent(s, Jarvis::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            s.refrescarIsla()
        }))
        botones(caja, listOf<Pair<CharSequence, () -> Unit>>(
            "⏱\nCrono" to { Herramientas.iniciarCrono(); expandir(Tipo.CRONOMETRO) },
            "⏲\nTimer" to { expandir("minutos") },
            "🎙\nGrabar" to { puente("grabar") },
            "🔎\nCanción" to { identificarCancion() },
            "🔦\nLinterna" to { s.alternarLinterna(); plegar.run() }), 12f)
        if (Build.VERSION.SDK_INT >= 31 &&
            s.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            botones(caja, listOf<Pair<CharSequence, () -> Unit>>("🎧 Activar avisos de auriculares" to { puente("bluetooth") }), 13f)
        val filas = LinearLayout(s).apply { orientation = LinearLayout.VERTICAL }
        if (Escucha.historial.isEmpty()) filas.addView(letras(
            if (Escucha.instancia == null) "Activa el acceso a notificaciones" else "Aún no llegó ningún mensaje", 13f, gris))
        Escucha.historial.forEach { n ->
            val fila = filaAviso(n.packageName, titulo(n), cuerpo(n))
            fila.setPadding(0, dp(8), 0, dp(8))
            fila.deslizable({ Escucha.borrar(n); filas.removeView(fila); temporizar(plegar, 10000) }) { abrirAviso(n) }
            filas.addView(fila, -1, -2)
        }
        val scroll = ScrollView(s).apply {
            addView(filas)
            setOnTouchListener { _, _ -> temporizar(plegar, 10000); false }
        }
        caja.addView(scroll, dentro(), if (Escucha.historial.size > 4) dp(260) else -2)
        botones(caja, listOf<Pair<CharSequence, () -> Unit>>("⌃ Cerrar" to { plegar.run() }), 13f)
        caja.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_OUTSIDE) plegar.run(); false }
        return caja
    }

    private fun minutosTemporizador(): View {
        val caja = tarjeta()
        caja.addView(letras("⏲ Temporizador", 15f))
        listOf(listOf(1, 3, 5), listOf(10, 30, 60)).forEach { grupo ->
            botones(caja, grupo.map { m ->
                "$m min" to { Herramientas.temporizador(s.applicationContext, m); expandida = null; s.refrescarIsla() }
            }, 18f)
        }
        caja.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_OUTSIDE) plegar.run(); false }
        return caja
    }

    private var barra: SeekBar? = null
    private var antes: TextView? = null
    private var despues: TextView? = null

    private fun reproductor(caja: LinearLayout) {
        val d = musica?.metadata
        val cabecera = LinearLayout(s).apply { gravity = Gravity.CENTER_VERTICAL }
        cabecera.addView(caratula(), dp(58), dp(58))
        val columna = LinearLayout(s).apply { orientation = LinearLayout.VERTICAL }
        columna.addView(letras(d?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "", 16f))
        columna.addView(letras(d?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "", 13f, gris))
        cabecera.addView(columna, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12); marginEnd = dp(8) })
        val sonando = musica?.playbackState?.state == PlaybackState.STATE_PLAYING
        cabecera.addView(Ecualizador(s, color()).also { it.activo = sonando }, dp(22), dp(18))
        cabecera.setOnClickListener { abrirApp(musica?.packageName) }
        caja.addView(cabecera, dentro(), -2)

        val linea = LinearLayout(s).apply { gravity = Gravity.CENTER_VERTICAL }
        antes = letras("0:00", 11f, gris)
        despues = letras("0:00", 11f, gris)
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
                    temporizar(plegar, 10000)
                }
            })
        }
        linea.addView(antes)
        linea.addView(barra, LinearLayout.LayoutParams(0, dp(34), 1f))
        linea.addView(despues)
        caja.addView(linea, dentro(), -2)

        fun control(accion: () -> Unit): () -> Unit = { accion(); temporizar(plegar, 10000) }
        val lista = mutableListOf<Pair<CharSequence, () -> Unit>>(
            "⏮︎" to control { musica?.transportControls?.skipToPrevious() },
            (if (sonando) "⏸︎" else "▶︎") to control {
                if (sonando) musica?.transportControls?.pause() else musica?.transportControls?.play()
            },
            "⏭︎" to control { musica?.transportControls?.skipToNext() })
        // Podcasts y audios largos: saltos de 15 y 30 segundos.
        if (duracion() > 20 * 60_000 || musica?.packageName?.contains("podcast") == true) {
            lista.add(1, "−15" to control { saltar(-15_000) })
            lista.add(3, "+30" to control { saltar(30_000) })
        }
        botones(caja, lista, 24f)
    }

    private fun posicion(): Long {
        val estado = musica?.playbackState ?: return 0
        val extra = if (estado.state == PlaybackState.STATE_PLAYING)
            ((SystemClock.elapsedRealtime() - estado.lastPositionUpdateTime) * estado.playbackSpeed).toLong() else 0L
        return estado.position + extra
    }

    private fun saltar(ms: Long) { musica?.transportControls?.seekTo((posicion() + ms).coerceAtLeast(0)) }

    private fun grande(tipo: Tipo, presentes: List<Tipo>): View {
        val caja = tarjeta()
        when (tipo) {
            Tipo.MUSICA -> reproductor(caja)
            Tipo.TEMPORIZADOR -> {
                caja.addView(if (Herramientas.sonando) letras("⏲ ¡Tiempo cumplido!", 26f, naranja)
                    else crono(Herramientas.fin, true, 40f, naranja))
                botones(caja, listOf<Pair<CharSequence, () -> Unit>>(
                    (if (Herramientas.sonando) "Detener" else "Cancelar") to {
                        expandida = null; Herramientas.cancelarTemporizador(s.applicationContext)
                    }))
            }
            Tipo.CRONOMETRO -> if (Herramientas.hayCrono) {
                caja.addView(cronoPropio(40f))
                botones(caja, listOf<Pair<CharSequence, () -> Unit>>(
                    (if (Herramientas.corriendo) "Pausar" else "Seguir") to {
                        if (Herramientas.corriendo) Herramientas.pausarCrono() else Herramientas.iniciarCrono()
                        temporizar(plegar, 10000)
                    },
                    "Borrar" to { expandida = null; Herramientas.borrarCrono() }))
            } else aviso(tipo)?.let { tarjetaAviso(caja, it, contador(it, 24f)) }
            Tipo.GRABANDO -> {
                caja.addView(letras("🎙 Grabando nota de voz", 15f))
                caja.addView(crono(Grabadora.desde, false, 40f, rojo))
                botones(caja, listOf<Pair<CharSequence, () -> Unit>>("⏹ Detener y guardar" to {
                    expandida = null
                    s.stopService(Intent(s, Grabadora::class.java))
                    Unit
                }))
            }
            Tipo.USB -> {
                caja.addView(letras(if (usb == 2) "🔌 Transfiriendo archivos" else "🔌 Conectado a la PC", 18f))
                botones(caja, listOf<Pair<CharSequence, () -> Unit>>(
                    (if (usb == 2) "Cambiar modo USB" else "Transferir archivos") to {
                        expandida = null
                        s.abrirUsb()
                        s.refrescarIsla()
                    }))
            }
            Tipo.LINTERNA -> {
                caja.addView(letras("🔦 Linterna encendida", 18f, 0xFFFFD60A.toInt()))
                botones(caja, listOf<Pair<CharSequence, () -> Unit>>("Apagar" to { expandida = null; s.alternarLinterna() }))
            }
            else -> aviso(tipo)?.let {
                tarjetaAviso(caja, it, if (tipo == Tipo.LLAMADA &&
                    it.notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)) contador(it, 20f) else null)
            }
        }
        if (presentes.size > 1) caja.addView(letras(presentes.joinToString("  ") { if (it == tipo) "●" else "○" },
            11f, gris).apply { gravity = Gravity.CENTER }, dentro(), -2)
        caja.setOnTouchListener(object : View.OnTouchListener {
            var x0 = 0f
            var y0 = 0f
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                if (e.action == MotionEvent.ACTION_DOWN) { x0 = e.rawX; y0 = e.rawY }
                if (e.action == MotionEvent.ACTION_OUTSIDE) plegar.run()
                if (e.action == MotionEvent.ACTION_UP) {
                    val dx = e.rawX - x0
                    if (y0 - e.rawY > dp(20)) plegar.run()
                    else if (abs(dx) > dp(40)) {
                        val haciaCentro = dx * (s.resources.displayMetrics.widthPixels / 2 - x0) > 0
                        if (haciaCentro) plegar.run()
                        else expandir(presentes[(presentes.indexOf(tipo) + 1) % presentes.size])
                    }
                }
                return true
            }
        })
        return caja
    }

    /** Actividad de otra app: su texto, su barra de avance y sus propios botones. */
    private fun tarjetaAviso(caja: LinearLayout, n: StatusBarNotification, extra: View?) {
        val fila = filaAviso(n.packageName, titulo(n), cuerpo(n), imagenAviso(n))
        fila.setOnClickListener { abrirAviso(n) }
        extra?.let { fila.addView(it) }
        caja.addView(fila, dentro(), -2)
        val x = n.notification.extras
        val max = x.getInt(Notification.EXTRA_PROGRESS_MAX)
        if (max > 0) caja.addView(ProgressBar(s, null, android.R.attr.progressBarStyleHorizontal).apply {
            this.max = max
            progress = x.getInt(Notification.EXTRA_PROGRESS)
            progressTintList = ColorStateList.valueOf(color())
        }, dentro(), dp(18))
        val acciones = n.notification.actions?.filter { it.remoteInputs == null }?.take(3) ?: emptyList()
        if (acciones.isNotEmpty()) botones(caja, acciones.map { a ->
            (a.title ?: "") to { runCatching { a.actionIntent.send() }; Unit }
        })
    }

    private fun duracion() = musica?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
    private fun minutos(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

    private val avance = object : Runnable {
        override fun run() {
            if (expandida != Tipo.MUSICA) return
            val total = duracion()
            if (total <= 0) return
            val ahora = posicion().coerceIn(0, total)
            if (!arrastrandoBarra) barra?.progress = (ahora * 1000 / total).toInt()
            antes?.text = minutos(ahora)
            despues?.text = "-" + minutos(total - ahora)
            reloj.postDelayed(this, 1000)
        }
    }
}
