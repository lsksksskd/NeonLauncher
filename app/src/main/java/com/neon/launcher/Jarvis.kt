package com.neon.launcher

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.view.WindowManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*
import java.util.Locale

/** Núcleo animado: anillos que giran y laten con la voz. */
class Nucleo(c: Context) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val caja = RectF()
    var nivel = 0f
    var activo = false

    override fun onDraw(g: Canvas) {
        val t = SystemClock.uptimeMillis() / 1000f
        val x = width / 2f
        val y = height / 2f
        val r = minOf(x, y) * 0.8f
        val pulso = 1f + (if (activo) nivel * 0.2f else 0.03f * kotlin.math.sin(t * 2))
        p.style = Paint.Style.FILL
        p.color = 0x3300F0FF
        g.drawCircle(x, y, r * 0.45f * pulso, p)
        p.color = 0xFF00F0FF.toInt()
        g.drawCircle(x, y, r * 0.22f * pulso, p)
        p.style = Paint.Style.STROKE
        listOf(0.62f, 0.8f, 1f).forEachIndexed { i, tam ->
            val radio = r * tam * pulso
            p.strokeWidth = r * 0.035f
            p.alpha = 230 - i * 60
            caja.set(x - radio, y - radio, x + radio, y + radio)
            val giro = t * (if (i % 2 == 0) 60 else -45) * (if (activo) 2.5f else 1f)
            repeat(3) { g.drawArc(caja, giro + it * 120f, 70f - i * 10, false, p) }
        }
        postInvalidateOnAnimation()
    }
}

class Jarvis : Activity() {
    private lateinit var nucleo: Nucleo
    private lateinit var dicho: TextView
    private lateinit var respuesta: TextView
    private lateinit var botonCerebro: TextView
    private var oido: SpeechRecognizer? = null
    private var voz: TextToSpeech? = null
    private var vozLista = false
    private var pendiente: String? = null
    private var sinConexionPropio = Build.VERSION.SDK_INT >= 31
    private val reloj = Handler(Looper.getMainLooper())

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun letras(t: String, tam: Float, color: Int) = TextView(this).apply {
        text = t
        textSize = tam
        setTextColor(color)
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }

    private fun borde() = GradientDrawable().apply {
        setColor(0xFF100C24.toInt())
        cornerRadius = dp(24).toFloat()
        setStroke(dp(1), 0xFF00F0FF.toInt())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pantalla = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(0xF2060312.toInt())
            setPadding(dp(20), dp(48), dp(20), dp(20))
            fitsSystemWindows = false
        }
        pantalla.addView(letras("J A R V I S", 18f, 0xFF00F0FF.toInt()))
        nucleo = Nucleo(this)
        pantalla.addView(nucleo, LinearLayout.LayoutParams(dp(220), dp(220)))
        nucleo.setOnClickListener { escuchar() }
        dicho = letras("", 15f, 0xFF9999AA.toInt())
        respuesta = letras("A sus órdenes, señor.", 20f, Color.WHITE)
        val texto = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texto.addView(dicho)
        texto.addView(respuesta)
        pantalla.addView(ScrollView(this).apply { addView(texto) }, LinearLayout.LayoutParams(-1, 0, 1f))

        val campo = EditText(this).apply {
            hint = "O escriba su orden…"
            setHintTextColor(0x88FFFFFF.toInt())
            setTextColor(Color.WHITE)
            background = borde()
            setPadding(dp(18), dp(12), dp(18), dp(12))
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { v, _, _ ->
                val orden = v.text.toString()
                v.text = ""
                if (orden.isNotBlank()) { oido?.cancel(); Oido.ocupado = false; nucleo.activo = false; atender(orden) }
                true
            }
        }
        pantalla.addView(campo, LinearLayout.LayoutParams(-1, -2))
        botonCerebro = letras(if (Modelo.instalado(this)) "🧠 Cambiar cerebro" else "🧠 Instalar cerebro",
            13f, 0xFF9999AA.toInt())
        botonCerebro.setOnClickListener { instalarCerebro() }
        pantalla.addView(botonCerebro, LinearLayout.LayoutParams(-1, -2))
        pantalla.addView(letras("🗣 Cambiar voz", 13f, 0xFF00F0FF.toInt()).apply {
            setOnClickListener { elegirVoz() }
        }, LinearLayout.LayoutParams(-1, -2))
        pantalla.addView(letras("📖 Leer un libro", 13f, 0xFF00F0FF.toInt()).apply {
            setOnClickListener { startActivity(Intent(this@Jarvis, Lectura::class.java)); finish() }
        }, LinearLayout.LayoutParams(-1, -2))
        val online = letras("", 13f, 0xFF39FF14.toInt())
        fun pintarOnline() {
            online.text = if (ajustes.getBoolean("online", false)) "🌐 Modo online: encendido"
                else "✈ Modo online: apagado"
        }
        pintarOnline()
        online.setOnClickListener {
            ajustes.edit().putBoolean("online", !ajustes.getBoolean("online", false)).apply()
            pintarOnline()
        }
        pantalla.addView(online, LinearLayout.LayoutParams(-1, -2))
        val despertar = letras("", 13f, 0xFF00F0FF.toInt())
        fun pintarDespertar() {
            despertar.text = if (Oido.activado(this)) "👂 Decir «Jarvis»: encendido" else "👂 Decir «Jarvis»: apagado"
        }
        pintarDespertar()
        despertar.setOnClickListener {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            } else {
                ajustes.edit().putBoolean("despertar", !Oido.activado(this)).apply()
                Oido.asegurar(this)
                pintarDespertar()
            }
        }
        pantalla.addView(despertar, LinearLayout.LayoutParams(-1, -2))
        val botones = LinearLayout(this)
        listOf("🎙 Hablar" to { escuchar() }, "✕ Cerrar" to { finish() }).forEach { (nombre, accion) ->
            botones.addView(letras(nombre, 16f, 0xFF00F0FF.toInt()).apply {
                background = borde()
                setPadding(0, dp(14), 0, dp(14))
                setOnClickListener { accion() }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(4), dp(10), dp(4), 0) })
        }
        pantalla.addView(botones, LinearLayout.LayoutParams(-1, -2))
        setContentView(pantalla)

        voz = TextToSpeech(this) { estado ->
            if (estado == TextToSpeech.SUCCESS) {
                voz?.language = Locale("es", "US")
                aplicarVoz()
                vozLista = true
                pendiente?.let { decir(it) }
                pendiente = null
            }
        }
        val recibida = intent.getStringExtra("orden")
        if (recibida != null) reloj.post { atender(recibida) }
        else reloj.postDelayed({ if (hasWindowFocus()) escuchar() }, 400)
    }

    companion object {
        @Volatile var aLaVista = false
    }

    override fun onStart() {
        super.onStart()
        aLaVista = true
        Oido.asegurar(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("orden")?.let { oido?.cancel(); atender(it) }
    }

    private fun decir(t: String) {
        if (vozLista) voz?.speak(t, TextToSpeech.QUEUE_FLUSH, null, "jarvis") else pendiente = t
    }

    private fun atender(orden: String) {
        callar()
        dicho.text = "«$orden»"
        Musica.pedido(orden)?.let { return ponerCancion(it) }
        val enLinea = ajustes.getBoolean("online", false)
        if (enLinea && Web.esTema(orden)) return investigar(orden)
        val r = runCatching { Cerebro(applicationContext).responder(orden) }
            .getOrElse { Respuesta("No pude hacer eso.") }
        if (enLinea && r.desconocida) return investigar(orden)
        if (r.paraModelo) return pensar(orden)
        respuesta.text = r.texto
        decir(r.texto)
        val despues = r.despues ?: return
        // Se da tiempo a oír la respuesta y se cierra antes de actuar.
        reloj.postDelayed({
            despues()
            finish()
        }, 1500)
    }

    private val ajustes by lazy { getSharedPreferences("jarvis", Context.MODE_PRIVATE) }

    private fun aplicarVoz() {
        val elegida = ajustes.getString("voz", null)
        if (elegida != null) vocesEspanol().firstOrNull { it.name == elegida }?.let { voz?.voice = it }
        voz?.setPitch(ajustes.getFloat("tono", 0.85f))
        voz?.setSpeechRate(ajustes.getFloat("velocidad", 1f))
    }

    /** Solo las voces en español ya descargadas, que funcionan sin internet. */
    private fun vocesEspanol(): List<Voice> = runCatching {
        voz?.voices.orEmpty().filter {
            it.locale.language in listOf("es", "spa") && !it.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features
        }.sortedWith(compareBy({ it.locale.country }, { it.name }))
    }.getOrDefault(emptyList())

    private fun probar() {
        aplicarVoz()
        decir("A sus órdenes, señor. Así sueno ahora.")
    }

    private fun elegirVoz() {
        if (!vozLista) { respuesta.text = "La voz todavía se está cargando."; return }
        oido?.cancel()
        Oido.ocupado = false
        nucleo.activo = false
        val lista = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(0xFF060312.toInt())
        }
        fun titulo(t: String) = lista.addView(letras(t, 14f, 0xFF00F0FF.toInt()))
        fun opcion(t: String, accion: () -> Unit) = lista.addView(letras(t, 15f, Color.WHITE).apply {
            background = borde()
            setPadding(dp(8), dp(12), dp(8), dp(12))
            setOnClickListener { accion() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        // El tono va de 0.5 a 1.5 y la velocidad de 0.6 a 1.6.
        fun deslizador(clave: String, inicial: Float, minimo: Float): SeekBar {
            val b = SeekBar(this).apply {
                max = 100
                progress = ((ajustes.getFloat(clave, inicial) - minimo) * 100).toInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, v: Int, u: Boolean) {
                        if (u) ajustes.edit().putFloat(clave, minimo + v / 100f).apply()
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) = probar()
                })
            }
            lista.addView(b, LinearLayout.LayoutParams(-1, dp(40)))
            return b
        }

        titulo("Estilos")
        var tono: SeekBar? = null
        var velocidad: SeekBar? = null
        listOf(Triple("🎩 Mayordomo", 0.8f, 0.95f), Triple("🙂 Natural", 1f, 1f), Triple("🤖 Robot", 0.55f, 0.9f),
            Triple("🐻 Muy grave", 0.5f, 0.85f), Triple("⚡ Rápido", 1f, 1.35f), Triple("✨ Aguda", 1.35f, 1.05f))
            .forEach { (nombre, t, v) ->
                opcion(nombre) {
                    ajustes.edit().putFloat("tono", t).putFloat("velocidad", v).apply()
                    tono?.progress = ((t - 0.5f) * 100).toInt()
                    velocidad?.progress = ((v - 0.6f) * 100).toInt()
                    probar()
                }
            }
        titulo("Tono")
        tono = deslizador("tono", 0.85f, 0.5f)
        titulo("Velocidad")
        velocidad = deslizador("velocidad", 1f, 0.6f)

        val voces = vocesEspanol()
        titulo(if (voces.isEmpty()) "No hay voces en español descargadas" else "Voces (toque para escuchar)")
        voces.forEachIndexed { i, v ->
            opcion("Voz ${i + 1} · ${v.locale.getDisplayCountry(Locale("es")).ifEmpty { "Español" }}") {
                ajustes.edit().putString("voz", v.name).apply()
                probar()
            }
        }
        opcion("⬇ Descargar más voces") {
            runCatching { startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }
        }

        AlertDialog.Builder(this)
            .setTitle("Voz de Jarvis")
            .setView(ScrollView(this).apply { addView(lista) })
            .setPositiveButton("Listo", null)
            .show()
    }

    /** Cambia con cada orden nueva o al volver a escuchar: la respuesta anterior deja de leerse. */
    private var turno = 0

    private fun callar() {
        turno++
        voz?.stop()
    }

    // Fin de frase, o una coma cuando el trozo ya es largo.
    private val finFrase = Regex("[.!?;:](?=\\s)|\\n")
    private val pausa = Regex(",(?=\\s)")

    private fun encolar(t: String) {
        val limpio = t.replace(Regex("[*#`_]"), "").trim()
        if (limpio.any { it.isLetterOrDigit() }) voz?.speak(limpio, TextToSpeech.QUEUE_ADD, null, "jarvis")
    }

    private fun ponerCancion(nombre: String) {
        val mio = turno
        respuesta.text = "Buscando $nombre…"
        Musica.reproducir(this, nombre) { sono, texto ->
            if (isDestroyed || mio != turno) return@reproducir
            respuesta.text = texto
            // Si ya suena, no se habla encima de la canción.
            if (!sono) decir(texto)
        }
    }

    private fun investigar(orden: String) {
        val mio = turno
        respuesta.text = "Buscando en internet…"
        nucleo.activo = true
        kotlin.concurrent.thread {
            val h = Web.resolver(applicationContext, orden)
            reloj.post {
                if (isDestroyed || mio != turno) return@post
                nucleo.activo = false
                val pie = if (h.fuentes.isEmpty()) "" else "\n\nFuentes: " + h.fuentes.joinToString(", ")
                if (h.directo || !Modelo.instalado(this)) {
                    val t = if (h.directo) h.texto else h.respaldo
                    respuesta.text = t + pie
                    decir(t)
                } else {
                    // Charla nueva para que quepan los resultados.
                    Modelo.olvidar()
                    pensar("Resultados de internet de hoy ${java.time.LocalDate.now()}:\n${h.texto}\n" +
                        "Con esos resultados responde breve y en español: $orden", pie)
                }
            }
        }
    }

    private fun pensar(orden: String, pie: String = "") {
        if (Modelo.ocupado) { respuesta.text = "Un momento, sigo pensando."; return }
        callar()
        val mio = turno
        var leido = 0
        respuesta.text = "Pensando…"
        nucleo.activo = true
        Modelo.preguntar(this, orden, { parcial ->
            if (isDestroyed) return@preguntar
            respuesta.text = parcial
            // La voz va leyendo cada frase apenas se completa.
            if (mio != turno || !vozLista || parcial.length <= leido) return@preguntar
            val nuevo = parcial.substring(leido)
            val corte = finFrase.findAll(nuevo).lastOrNull()?.range?.last
                ?: pausa.findAll(nuevo).lastOrNull()?.range?.last?.takeIf { it > 40 }
                ?: return@preguntar
            encolar(nuevo.substring(0, corte + 1))
            leido += corte + 1
        }) { final ->
            if (isDestroyed) return@preguntar
            nucleo.activo = false
            val texto = final?.takeIf { it.isNotBlank() }
            if (texto != null) respuesta.text = texto
            else if (leido == 0) respuesta.text = "No pude pensar eso.\n\n${Modelo.ultimoError}"
            if (mio != turno) return@preguntar
            if (texto == null && leido == 0) { decir("No pude pensar eso."); return@preguntar }
            if (!vozLista) { decir(respuesta.text.toString()); respuesta.append(pie); return@preguntar }
            // Lo que faltaba por leer. El texto final puede venir sin espacios en los bordes.
            val completo = respuesta.text.toString()
            if (texto != null || leido == 0) encolar(completo.drop(leido.coerceAtMost(completo.length)))
            respuesta.append(pie)
        }
    }

    private fun instalarCerebro() {
        AlertDialog.Builder(this)
            .setTitle("Cerebro de Jarvis")
            .setMessage("1. Descargue el modelo (unos 1,6 GB, mejor con Wi-Fi).\n2. Vuelva aquí y elija el " +
                "archivo descargado.\nNecesita unos 4 GB libres mientras se instala.")
            .setPositiveButton("Elegir archivo") { _, _ ->
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 2)
            }
            .setNeutralButton("Descargar") { _, _ ->
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Modelo.DESCARGA))) }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    override fun onActivityResult(codigo: Int, resultado: Int, datos: Intent?) {
        val uri = datos?.data
        if (codigo != 2 || resultado != RESULT_OK || uri == null) return
        oido?.cancel()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        respuesta.text = "Instalando cerebro… no cierre esta pantalla."
        Modelo.importar(this, uri, { respuesta.text = it }) { bien ->
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            respuesta.text = if (bien) "Cerebro instalado. Pregúnteme lo que quiera, señor. Ya puede borrar la descarga."
                else "No pude instalarlo. Revise el archivo y el espacio libre."
            botonCerebro.text = if (Modelo.instalado(this)) "🧠 Cambiar cerebro" else "🧠 Instalar cerebro"
        }
    }

    private fun escuchar() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            return requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        callar()
        Oido.ocupado = true
        oido?.destroy()
        oido = null
        val propio = sinConexionPropio && Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
        oido = if (propio && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            else if (SpeechRecognizer.isRecognitionAvailable(this)) SpeechRecognizer.createSpeechRecognizer(this) else null
        val r = oido ?: run { Oido.ocupado = false; respuesta.text = "Este teléfono no tiene reconocimiento de voz. Escriba su orden."; return }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { nucleo.activo = true; dicho.text = "Escuchando…" }
            override fun onRmsChanged(rmsdB: Float) { nucleo.nivel = (rmsdB / 10f).coerceIn(0f, 1f) }
            override fun onPartialResults(parcial: Bundle) {
                parcial.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    ?.takeIf { it.isNotBlank() }?.let { dicho.text = it }
            }
            override fun onResults(resultados: Bundle) {
                nucleo.activo = false
                Oido.ocupado = false
                resultados.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { atender(it) }
            }
            override fun onError(error: Int) {
                nucleo.activo = false
                Oido.ocupado = false
                if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    dicho.text = "No le escuché. Toque el núcleo para repetir."
                } else if (propio) {
                    // El motor del teléfono no tiene español: se prueba con el de siempre.
                    sinConexionPropio = false
                    reloj.post { escuchar() }
                } else {
                    dicho.text = "Voz no disponible (error $error). Descargue el español sin conexión o escriba."
                }
            }
            override fun onBeginningOfSpeech() {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { nucleo.activo = false }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-US")
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true))
    }

    override fun onRequestPermissionsResult(codigo: Int, permisos: Array<out String>, resultados: IntArray) {
        if (resultados.firstOrNull() == PackageManager.PERMISSION_GRANTED) escuchar()
        else respuesta.text = "Sin micrófono no puedo oírle, pero puede escribir."
    }

    override fun onStop() {
        aLaVista = false
        Oido.ocupado = false
        super.onStop()
        callar()
        oido?.cancel()
        nucleo.activo = false
    }

    override fun onDestroy() {
        reloj.removeCallbacksAndMessages(null)
        oido?.destroy()
        voz?.shutdown()
        super.onDestroy()
    }
}
