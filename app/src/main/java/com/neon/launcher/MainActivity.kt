package com.neon.launcher

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.*
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.service.media.MediaBrowserService
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.*
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

private class Momento(val id: String, val saludo: String, val titulo: String, val c1: Int, val c2: Int, val sugeridas: List<String>)
private class App(val nombre: String, val comp: ComponentName, val icono: Drawable)

class MainActivity : Activity() {
    private val manana = Momento("manana", "Buenos días", "PARA EMPEZAR", 0xFF00F0FF.toInt(), 0xFF3A6BFF.toInt(), listOf(
        "com.whatsapp", "com.google.android.gm", "com.google.android.calendar", "com.xiaomi.calendar",
        "com.google.android.apps.maps", "com.android.chrome", "com.google.android.deskclock", "com.android.deskclock",
        "com.miui.weather2", "com.facebook.katana", "com.spotify.music", "com.miui.notes"))
    private val tarde = Momento("tarde", "Buenas tardes", "TU TARDE", 0xFFFF2BD6.toInt(), 0xFFFF8A00.toInt(), listOf(
        "com.whatsapp", "com.zhiliaoapp.musically", "com.instagram.android", "com.facebook.katana",
        "com.spotify.music", "com.android.chrome", "org.telegram.messenger", "com.google.android.youtube",
        "com.miui.gallery", "com.google.android.apps.photos", "com.android.camera", "com.miui.calculator"))
    private val noche = Momento("noche", "Buenas noches", "MODO NOCHE", 0xFF39FF14.toInt(), 0xFF8A5CFF.toInt(), listOf(
        "com.google.android.youtube", "com.netflix.mediaclient", "com.discord", "com.dts.freefireth",
        "com.mobile.legends", "com.roblox.client", "com.zhiliaoapp.musically", "com.spotify.music",
        "com.tencent.ig", "com.supercell.clashroyale", "com.google.android.deskclock", "com.android.deskclock",
        "com.instagram.android", "com.miui.gallery"))
    private val dockSugeridas = listOf(
        listOf("com.google.android.dialer", "com.android.contacts", "com.android.dialer"),
        listOf("com.whatsapp", "com.google.android.apps.messaging", "com.android.mms"),
        listOf("com.android.chrome", "com.mi.globalbrowser"),
        listOf("com.android.camera", "com.google.android.GoogleCamera"))

    private var lista: List<App>? = null
    private var momentoActual: Momento? = null
    private var cajon: View? = null
    private var reloj: TextView? = null
    private var fecha: TextView? = null
    private var bateria: TextView? = null
    private var nivel = 0
    private var botonIsla = false
    private var progreso: SeekBar? = null
    private var letra: TextView? = null
    private var antes: TextView? = null
    private var despues: TextView? = null
    private var ecualizador: Ecualizador? = null
    private var arrastrando = false
    private var linternaEncendida = false
    private var botonLinterna: TextView? = null
    private var sesion: MediaController? = null
    private var titulo: TextView? = null
    private var artista: TextView? = null
    private var caratula: ImageView? = null
    private var x0 = 0f
    private var y0 = 0f
    private lateinit var raiz: FrameLayout

    private val hora = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_BATTERY_CHANGED) {
                nivel = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            }
            actualizar()
        }
    }
    private val paquetes = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { lista = null; pintar() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        raiz = FrameLayout(this)
        setContentView(raiz)
        registerReceiver(paquetes, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })
        pintar()
    }

    override fun onDestroy() { navegador?.disconnect(); unregisterReceiver(paquetes); super.onDestroy() }

    override fun onStart() {
        Oido.asegurar(this)
        super.onStart()
        if (botonIsla != (Barra.instancia == null)) pintar()
        AnoNuevo.programar(this)
        getSystemService(CameraManager::class.java).registerTorchCallback(estadoLinterna, null)
        registerReceiver(hora, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        })
        actualizar()
        if (tieneAcceso()) {
            val gestor = getSystemService(MediaSessionManager::class.java)
            gestor.addOnActiveSessionsChangedListener(cambioSesiones, escucha())
            elegirSesion(gestor.getActiveSessions(escucha()))
        } else {
            mostrarCancion()
        }
    }

    override fun onStop() {
        unregisterReceiver(hora)
        getSystemService(MediaSessionManager::class.java).removeOnActiveSessionsChangedListener(cambioSesiones)
        seguir(null)
        raiz.removeCallbacks(avance)
        raiz.removeCallbacks(versos)
        getSystemService(CameraManager::class.java).unregisterTorchCallback(estadoLinterna)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); cerrarCajon() }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = cerrarCajon()

    private fun momento() = when (LocalTime.now().hour) {
        in 5..11 -> manana
        in 12..18 -> tarde
        else -> noche
    }

    private fun actualizar() {
        if (momento() !== momentoActual) { pintar(); return }
        val es = Locale("es")
        reloj?.text = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        val hoy = LocalDate.now()
        fecha?.text = if (hoy.monthValue == 12 && hoy.dayOfMonth == 31) {
            val faltan = java.time.Duration.between(java.time.LocalDateTime.now(), hoy.plusDays(1).atStartOfDay()).toMinutes() + 1
            "✨ FALTAN ${faltan / 60} H ${faltan % 60} MIN PARA ${hoy.year + 1}"
        } else hoy.format(DateTimeFormatter.ofPattern("EEEE d 'de' MMMM", es)).uppercase(es)
        bateria?.text = "⚡ $nivel %"
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun alfa(color: Int, a: Int) = (color and 0x00FFFFFF) or (a shl 24)

    private fun texto(t: String, tam: Float, color: Int = Color.WHITE) = TextView(this).apply {
        text = t
        textSize = tam
        setTextColor(color)
        gravity = Gravity.CENTER
        includeFontPadding = false
    }

    private fun cristal(borde: Int, radio: Int) = GradientDrawable().apply {
        setColor(0xE00D0A1F.toInt())
        cornerRadius = dp(radio).toFloat()
        setStroke(dp(1), alfa(borde, 150))
    }

    private fun apps(): List<App> = lista ?: packageManager
        .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .filter { it.activityInfo.packageName != packageName }
        .map {
            App(it.loadLabel(packageManager).toString(),
                ComponentName(it.activityInfo.packageName, it.activityInfo.name),
                it.loadIcon(packageManager))
        }
        .sortedBy { it.nombre.lowercase() }
        .also { lista = it }

    private fun guardadas() = getSharedPreferences("apps", MODE_PRIVATE)
    private fun buscar(comp: String?) = comp?.let { c -> apps().firstOrNull { it.comp.flattenToString() == c } }
    private fun porPaquete(p: String) = apps().firstOrNull { it.comp.packageName == p }

    private fun pintar() {
        val m = momento()
        momentoActual = m
        cajon = null
        raiz.removeAllViews()
        raiz.addView(Fondo(this, m.c1, m.c2), -1, -1)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(14))
        }
        raiz.addView(col, -1, -1)

        // Cabecera
        fecha = texto("", 12f, m.c1).apply { letterSpacing = 0.2f }
        // Mantener pulsada la cuenta regresiva prueba la canción de Año Nuevo.
        fecha?.setOnLongClickListener {
            Toast.makeText(this, "Probando la canción de Año Nuevo…", Toast.LENGTH_SHORT).show()
            AnoNuevo.tocar(applicationContext)
            true
        }
        col.addView(fecha)
        reloj = texto("", 88f).apply {
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
            setShadowLayer(dp(14).toFloat(), 0f, 0f, m.c1)
        }
        reloj?.setOnClickListener { celebrar() }
        col.addView(reloj, -1, -2)
        val fila = LinearLayout(this).apply { gravity = Gravity.CENTER }
        val hoy = LocalDate.now()
        val anoNuevo = hoy.dayOfYear == 1
        fila.addView(texto(if (anoNuevo) "¡Feliz ${hoy.year}!" else m.saludo, 16f))
        bateria = texto("", 13f, m.c1).apply {
            background = cristal(m.c1, 20)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        fila.addView(bateria, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) })
        // Linterna
        val linterna = texto("🔦", 14f).apply {
            background = cristal(m.c1, 20)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { alternarLinterna() }
        }
        botonLinterna = linterna
        pintarLinterna()
        fila.addView(linterna, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        // Mientras falte el permiso, un botón visible para activar la isla y la barra
        botonIsla = Barra.instancia == null
        if (botonIsla) fila.addView(texto("🏝️ Activar", 13f, m.c1).apply {
            background = cristal(m.c1, 20)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { ajustes(Settings.ACTION_ACCESSIBILITY_SETTINGS) }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        col.addView(fila)

        // Karaoke: verso anterior, actual (grande) y siguiente
        val karaoke = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), 0)
        }
        fun renglon(tam: Float, lineas: Int) = texto("", tam).apply {
            maxLines = lineas
            ellipsize = TextUtils.TruncateAt.END
        }
        antes = renglon(14f, 1).apply { alpha = 0.4f }
        letra = renglon(22f, 2).apply {
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(dp(12).toFloat(), 0f, 0f, m.c1)
        }
        despues = renglon(14f, 1).apply { alpha = 0.55f }
        karaoke.addView(antes, -1, -2)
        karaoke.addView(letra, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(8) })
        karaoke.addView(despues, -1, -2)
        col.addView(karaoke, LinearLayout.LayoutParams(-1, 0, 1f))

        // Panel con las apps del momento
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cristal(m.c2, 28)
            setPadding(dp(6), dp(14), dp(6), dp(8))
        }
        panel.addView(texto(m.titulo, 11f, m.c1).apply { letterSpacing = 0.3f })

        // Huecos sin elegir: se rellenan con las apps sugeridas que estén instaladas.
        val elegidas = (0..7).map { buscar(guardadas().getString("${m.id}_$it", null)) }
        val enDock = dockSugeridas.indices.map { n -> appDock(n)?.comp?.packageName }
        val usadas = apps()
            .filter { guardadas().getInt(claveUso(m, it.comp), 0) >= 3 && it.comp.packageName !in enDock }
            .sortedByDescending { guardadas().getInt(claveUso(m, it.comp), 0) }
        val libres = ArrayDeque((usadas + m.sugeridas.mapNotNull { porPaquete(it) }).distinct().filter { it !in elegidas })
        val huecos = elegidas.map { it ?: libres.removeFirstOrNull() }
        for (f in 0..1) {
            val linea = LinearLayout(this)
            for (c in 0..3) {
                val n = f * 4 + c
                val celda = celda(huecos[n], "${m.id}_$n", m, true)
                celda.scaleX = 0f
                celda.scaleY = 0f
                celda.animate().scaleX(1f).scaleY(1f).setStartDelay(n * 35L).setDuration(350)
                    .setInterpolator(OvershootInterpolator()).start()
                linea.addView(celda, LinearLayout.LayoutParams(0, -2, 1f))
            }
            panel.addView(linea, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        // Música
        val musica = LinearLayout(this).apply {
            background = cristal(m.c1, 22)
            gravity = Gravity.CENTER
        }
        val reproductor = reproductor()
        val elegir = { elegir("musica") }
        val logo = FrameLayout(this).apply {
            val vista = reproductor?.let { icono(it, 36) } ?: texto("♫", 22f, m.c1)
            addView(vista, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
            setOnClickListener { if (reproductor != null) abrir(reproductor.comp) else elegir() }
            setOnLongClickListener { elegir(); true }
        }
        musica.addView(logo, LinearLayout.LayoutParams(0, dp(52), 1f))
        listOf<Pair<String, () -> Unit>>(
            "⏮︎" to { sesion?.transportControls?.skipToPrevious() ?: tecla(KeyEvent.KEYCODE_MEDIA_PREVIOUS) },
            "⏯︎" to { reproducir() },
            "⏭︎" to { sesion?.transportControls?.skipToNext() ?: tecla(KeyEvent.KEYCODE_MEDIA_NEXT) }).forEach { (s, accion) ->
            val b = texto(s, 22f, m.c1)
            b.background = RippleDrawable(ColorStateList.valueOf(alfa(m.c1, 80)), null,
                android.graphics.drawable.ColorDrawable(Color.WHITE))
            b.setOnClickListener { accion() }
            musica.addView(b, LinearLayout.LayoutParams(0, dp(52), 1f))
        }
        // Canción que suena: carátula, título y artista
        val ficha = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(4))
            setOnClickListener {
                if (!tieneAcceso()) pedirAcceso() else reproductor()?.let { abrir(it.comp) }
            }
        }
        caratula = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true
            background = cristal(m.c1, 10) }
        ficha.addView(caratula, LinearLayout.LayoutParams(dp(44), dp(44)))
        val letras = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titulo = texto("", 15f).apply {
            gravity = Gravity.START
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSelected = true
        }
        artista = texto("", 12f, m.c1).apply {
            gravity = Gravity.START
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        letras.addView(titulo, -1, -2)
        letras.addView(artista, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        ficha.addView(letras, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
        ecualizador = Ecualizador(this, m.c1)
        ficha.addView(ecualizador, LinearLayout.LayoutParams(dp(24), dp(22)).apply { marginStart = dp(10) })
        progreso = SeekBar(this).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(m.c1)
            thumbTintList = ColorStateList.valueOf(m.c1)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar?, v: Int, delUsuario: Boolean) {}
                override fun onStartTrackingTouch(b: SeekBar?) { arrastrando = true }
                override fun onStopTrackingTouch(b: SeekBar) {
                    arrastrando = false
                    val total = duracion()
                    if (total > 0) sesion?.transportControls?.seekTo(total * b.progress / 1000)
                }
            })
        }
        val tarjeta = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cristal(m.c1, 22)
        }
        musica.background = null
        tarjeta.addView(ficha, -1, -2)
        tarjeta.addView(progreso, -1, dp(24))
        tarjeta.addView(musica, -1, -2)
        col.addView(tarjeta, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        col.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        // Dock
        val dock = LinearLayout(this).apply {
            background = cristal(m.c2, 30)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        dockSugeridas.indices.forEach { n ->
            dock.addView(celda(appDock(n), "dock_$n", m, false), LinearLayout.LayoutParams(0, -2, 1f))
        }
        val todas = texto("⠿", 30f, m.c1).apply {
            background = cristal(m.c1, 18)
            setOnClickListener { abrirCajon() }
        }
        val envoltorio = FrameLayout(this)
        envoltorio.addView(todas, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.CENTER))
        dock.addView(envoltorio, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(dock, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        mostrarCancion()
        actualizar()
        if (anoNuevo) celebrar()
    }


    private fun icono(app: App, tam: Int) = ImageView(this).apply {
        setImageDrawable(app.icono.constantState?.newDrawable()?.mutate() ?: app.icono)
        layoutParams = LinearLayout.LayoutParams(dp(tam), dp(tam))
    }

    /** Icono de app con nombre. Mantener pulsado cambia la app del hueco. */
    private fun celda(app: App?, clave: String?, m: Momento, conNombre: Boolean): LinearLayout {
        val caja = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(4), dp(2), dp(4))
        }
        if (app == null) {
            caja.addView(texto("+", 26f, m.c1).apply { background = cristal(m.c1, 18) },
                LinearLayout.LayoutParams(dp(54), dp(54)))
        } else {
            caja.addView(icono(app, 54))
        }
        if (conNombre) {
            caja.addView(texto(app?.nombre ?: "Añadir", 11f).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }
        caja.setOnClickListener {
            if (app != null) abrir(app.comp) else if (clave != null) elegir(clave)
        }
        if (clave != null) caja.setOnLongClickListener { elegir(clave); true }
        return caja
    }

    private fun abrirCajon() {
        if (cajon != null) return
        val m = momento()
        val capa = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF5060312.toInt())
            setPadding(dp(14), dp(20), dp(14), 0)
            isClickable = true
        }
        val buscador = EditText(this).apply {
            hint = "Buscar apps…"
            setHintTextColor(0x80FFFFFF.toInt())
            setTextColor(Color.WHITE)
            isSingleLine = true
            background = cristal(m.c1, 24)
            setPadding(dp(20), dp(14), dp(20), dp(14))
        }
        capa.addView(buscador, -1, -2)
        var visibles = apps()
        val rejilla = GridView(this).apply {
            numColumns = 4
            verticalSpacing = dp(14)
            isVerticalScrollBarEnabled = false
            setPadding(0, dp(18), 0, dp(18))
            clipToPadding = false
        }
        val adaptador = object : BaseAdapter() {
            override fun getCount() = visibles.size
            override fun getItem(p: Int) = visibles[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, v: View?, parent: ViewGroup): View {
                // Sin listeners propios: el toque lo gestiona la rejilla.
                val caja = celda(visibles[p], null, m, true)
                caja.setOnClickListener(null)
                caja.isClickable = false
                return caja
            }
        }
        rejilla.adapter = adaptador
        rejilla.setOnItemClickListener { _, _, p, _ -> abrir(visibles[p].comp) }
        rejilla.setOnItemLongClickListener { _, _, p, _ -> opciones(visibles[p]); true }
        buscador.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                visibles = apps().filter { it.nombre.contains(s.toString().trim(), ignoreCase = true) }
                adaptador.notifyDataSetChanged()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        capa.addView(rejilla, LinearLayout.LayoutParams(-1, 0, 1f))
        raiz.addView(capa, -1, -1)
        capa.translationY = raiz.height.toFloat()
        capa.animate().translationY(0f).setDuration(260).start()
        cajon = capa
    }

    private fun cerrarCajon() {
        val capa = cajon ?: return
        cajon = null
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(capa.windowToken, 0)
        val destino = if (capa is ScrollView) -raiz.height.toFloat() else raiz.height.toFloat()
        capa.animate().translationY(destino).setDuration(220)
            .withEndAction { raiz.removeView(capa) }.start()
    }

    private fun elegir(clave: String) {
        val todas = apps()
        val adaptador = object : ArrayAdapter<App>(this, 0, todas) {
            override fun getView(p: Int, v: View?, parent: ViewGroup): View = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(20), dp(10), dp(20), dp(10))
                addView(icono(todas[p], 40))
                addView(texto(todas[p].nombre, 16f).apply { setPadding(dp(16), 0, 0, 0) })
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Elige una app")
            .setAdapter(adaptador) { _, n ->
                guardadas().edit().putString(clave, todas[n].comp.flattenToString()).apply()
                pintar()
            }
            .show()
    }

    private fun appDock(n: Int) =
        buscar(guardadas().getString("dock_$n", null)) ?: dockSugeridas[n].firstNotNullOfOrNull { porPaquete(it) }

    private fun claveUso(m: Momento, comp: ComponentName) = "uso_${m.id}_${comp.flattenToString()}"

    private fun celebrar() {
        if ((0 until raiz.childCount).none { raiz.getChildAt(it) is Fuegos }) raiz.addView(Fuegos(this), -1, -1)
    }

    private fun alternarLinterna() {
        val camaras = getSystemService(CameraManager::class.java)
        runCatching {
            val id = camaras.cameraIdList.first {
                camaras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            camaras.setTorchMode(id, !linternaEncendida)
        }.onFailure { Toast.makeText(this, "No se pudo usar la linterna", Toast.LENGTH_SHORT).show() }
    }

    private fun pintarLinterna() {
        val color = momento().c1
        botonLinterna?.background = cristal(color, 20).apply { if (linternaEncendida) setColor(alfa(color, 150)) }
    }

    private val estadoLinterna = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            linternaEncendida = enabled
            pintarLinterna()
        }
    }

    private fun abrir(comp: ComponentName) {
        val clave = claveUso(momento(), comp)
        guardadas().edit().putInt(clave, guardadas().getInt(clave, 0) + 1).apply()
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(comp).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(i) }
            .onFailure { Toast.makeText(this, "No se pudo abrir", Toast.LENGTH_SHORT).show() }
    }

    /** La app de música elegida o, si no, la primera conocida que esté instalada. */
    private fun reproductor(): App? = buscar(guardadas().getString("musica", null)) ?: listOf(
        "app.morphe.android.apps.youtube.music", "app.revanced.android.apps.youtube.music",
        "com.google.android.apps.youtube.music", "com.spotify.music", "com.miui.player"
    ).firstNotNullOfOrNull { porPaquete(it) }

    private var navegador: MediaBrowser? = null

    private fun reproducir() {
        val audio = getSystemService(AudioManager::class.java)
        val app = reproductor()
        val actual = sesion
        if (actual != null && actual.playbackState?.state == PlaybackState.STATE_PLAYING) {
            actual.transportControls.pause()
            return
        }
        if (actual != null) actual.transportControls.play()
        else if (audio.isMusicActive) { tecla(KeyEvent.KEYCODE_MEDIA_PAUSE); return }
        else if (app == null) { elegir("musica"); return }
        else despertar(app)

        // Si nada arrancó, se prueba la otra vía; nunca se abre la app.
        raiz.postDelayed({ if (!audio.isMusicActive && app != null) botonMultimedia(app) }, 2500)
        raiz.postDelayed({
            if (!audio.isMusicActive) Toast.makeText(this,
                "La app no arrancó en segundo plano. Toca su icono para abrirla.", Toast.LENGTH_LONG).show()
        }, 6000)
    }

    /** Conecta con el servicio de música de la app (sin mostrarla) y le pide play. */
    private fun despertar(app: App) {
        val servicio = packageManager.queryIntentServices(
            Intent(MediaBrowserService.SERVICE_INTERFACE).setPackage(app.comp.packageName), 0)
            .firstOrNull()?.serviceInfo ?: return botonMultimedia(app)
        navegador?.disconnect()
        navegador = MediaBrowser(this, ComponentName(servicio.packageName, servicio.name),
            object : MediaBrowser.ConnectionCallback() {
                override fun onConnected() {
                    val token = navegador?.sessionToken ?: return
                    MediaController(this@MainActivity, token).transportControls.play()
                }
                override fun onConnectionFailed() = botonMultimedia(app)
            }, null).also { it.connect() }
    }

    /** Envía "play" directamente al receptor de botones multimedia de la app. */
    private fun botonMultimedia(app: App) {
        val receptor = packageManager.queryBroadcastReceivers(
            Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(app.comp.packageName), 0)
            .firstOrNull()?.activityInfo ?: return
        for (accion in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            sendBroadcast(Intent(Intent.ACTION_MEDIA_BUTTON)
                .setComponent(ComponentName(receptor.packageName, receptor.name))
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND or Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(accion, KeyEvent.KEYCODE_MEDIA_PLAY)))
        }
    }

    private fun escucha() = ComponentName(this, Escucha::class.java)
    private fun tieneAcceso() =
        getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(escucha())

    private fun pedirAcceso() {
        runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
    }

    private val cambioCancion = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = mostrarCancion()
        override fun onPlaybackStateChanged(state: PlaybackState?) = mostrarCancion()
        override fun onSessionDestroyed() { seguir(null) }
    }
    private val cambioSesiones = MediaSessionManager.OnActiveSessionsChangedListener { elegirSesion(it) }

    /** Prefiere la app de música elegida; si no tiene sesión, la que esté sonando. */
    private fun elegirSesion(sesiones: List<MediaController>?) {
        val preferida = reproductor()?.comp?.packageName
        seguir(sesiones?.firstOrNull { it.packageName == preferida }
            ?: sesiones?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING })
    }

    private fun seguir(nueva: MediaController?) {
        sesion?.unregisterCallback(cambioCancion)
        sesion = nueva
        nueva?.registerCallback(cambioCancion)
        mostrarCancion()
    }

    private fun mostrarCancion() {
        val datos = sesion?.metadata
        val nombre = datos?.getString(MediaMetadata.METADATA_KEY_TITLE)
        val arte = datos?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: datos?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        titulo?.text = when {
            !tieneAcceso() -> "Toca para ver la canción"
            nombre != null -> nombre.replace(Regex("""\s*[(\[].*?[)\]]"""), "").ifBlank { nombre }
            else -> "Nada sonando"
        }
        titulo?.isSelected = true
        artista?.text = if (!tieneAcceso()) "Activa el acceso a Neon Launcher"
            else datos?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: reproductor()?.nombre ?: ""
        caratula?.setImageBitmap(arte)
        ecualizador?.activo = sesion?.playbackState?.state == PlaybackState.STATE_PLAYING
        raiz.removeCallbacks(avance)
        avance.run()
        raiz.removeCallbacks(versos)
        versos.run()
    }

    private fun posicion(estado: PlaybackState): Long {
        val extra = if (estado.state == PlaybackState.STATE_PLAYING)
            ((SystemClock.elapsedRealtime() - estado.lastPositionUpdateTime) * estado.playbackSpeed).toLong() else 0L
        return estado.position + extra
    }

    private fun verso(previo: String, actual: String, siguiente: String) {
        antes?.text = previo
        despues?.text = siguiente
        val vista = letra ?: return
        if (vista.text.toString() == actual) return
        vista.text = actual
        vista.alpha = 0f
        vista.translationY = dp(14).toFloat()
        vista.animate().alpha(1f).translationY(0f).setDuration(220).start()
    }

    /** Muestra en el centro el verso que suena. */
    private val versos = object : Runnable {
        override fun run() {
            val datos = sesion?.metadata
            val estado = sesion?.playbackState
            val nombre = datos?.getString(MediaMetadata.METADATA_KEY_TITLE)
            val autor = datos?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            if (sesion?.packageName == packageName) { verso("", "", "📖 Leyendo en voz alta"); return }
            if (nombre == null || autor == null || estado == null) { verso("", "", "♫ Dale play y aquí verás la letra"); return }
            val lineas = Letras.obtener(nombre, autor, duracion()) { mostrarCancion() }
            val i = lineas?.indexOfLast { it.ms <= posicion(estado) + 200 } ?: -1
            fun en(n: Int) = lineas?.getOrNull(n)?.texto?.ifEmpty { "♪" } ?: ""
            when {
                lineas == null -> verso("", "…", "")
                lineas.isEmpty() -> verso("", "", "Sin letra para esta canción")
                else -> verso(en(i - 1), if (i < 0) "♪" else en(i), en(i + 1))
            }
            if (estado.state == PlaybackState.STATE_PLAYING) raiz.postDelayed(this, 250)
        }
    }

    private fun duracion() = sesion?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L

    private val avance = object : Runnable {
        override fun run() {
            val estado = sesion?.playbackState
            val total = duracion()
            progreso?.visibility = if (total > 0) View.VISIBLE else View.GONE
            if (estado == null || total <= 0) return
            val sonando = estado.state == PlaybackState.STATE_PLAYING
            if (!arrastrando) progreso?.progress = (posicion(estado).coerceIn(0, total) * 1000 / total).toInt()
            if (sonando) raiz.postDelayed(this, 1000)
        }
    }

    private fun tecla(codigo: Int) {
        val audio = getSystemService(AudioManager::class.java)
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, codigo))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, codigo))
    }

    private fun opciones(app: App) {
        val paquete = android.net.Uri.parse("package:${app.comp.packageName}")
        AlertDialog.Builder(this)
            .setTitle(app.nombre)
            .setItems(arrayOf("Desinstalar", "Información de la app")) { _, n ->
                val accion = if (n == 0) Intent.ACTION_DELETE else Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                runCatching { startActivity(Intent(accion, paquete)) }
                    .onFailure { Toast.makeText(this, "Android no lo permite", Toast.LENGTH_SHORT).show() }
            }
            .show()
    }

    private fun ajustes(accion: String, conPaquete: Boolean = false) {
        val i = Intent(accion)
        if (conPaquete) i.data = android.net.Uri.parse("package:$packageName")
        runCatching { startActivity(i) }
            .onFailure { Toast.makeText(this, "No disponible en este teléfono", Toast.LENGTH_SHORT).show() }
    }

    /** Panel neón propio: accesos, volumen y notificaciones. */
    private fun abrirPanel() {
        if (cajon != null) return
        val m = momento()
        val cuerpo = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(30))
        }
        val cabecera = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        cabecera.addView(texto("Panel", 24f, m.c1).apply { gravity = Gravity.START },
            LinearLayout.LayoutParams(0, -2, 1f))
        cabecera.addView(texto("✕", 24f).apply { setPadding(dp(14), dp(8), dp(8), dp(8)); setOnClickListener { cerrarCajon() } })
        cuerpo.addView(cabecera)

        val accesos = listOf<Pair<String, () -> Unit>>(
            "🔦\nLinterna" to { alternarLinterna() },
            "📶\nWi-Fi" to { ajustes(Settings.Panel.ACTION_WIFI) },
            "📡\nDatos" to { ajustes(Settings.ACTION_DATA_ROAMING_SETTINGS) },
            "🎧\nBluetooth" to { ajustes(Settings.ACTION_BLUETOOTH_SETTINGS) },
            "☀️\nBrillo" to { ajustes(Settings.ACTION_DISPLAY_SETTINGS) },
            "⚙️\nAjustes" to { ajustes(Settings.ACTION_SETTINGS) },
            "🏝️\nIsla" to { ajustes(Settings.ACTION_ACCESSIBILITY_SETTINGS) },
            "🔔\nAcceso" to { pedirAcceso() })
        accesos.chunked(4).forEach { grupo ->
            val linea = LinearLayout(this)
            grupo.forEach { (nombre, accion) ->
                linea.addView(texto(nombre, 12f).apply {
                    background = cristal(m.c1, 20)
                    setPadding(0, dp(14), 0, dp(14))
                    setLineSpacing(dp(6).toFloat(), 1f)
                    setOnClickListener { accion() }
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            }
            cuerpo.addView(linea, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }

        val audio = getSystemService(AudioManager::class.java)
        cuerpo.addView(texto("Volumen", 12f, m.c1), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        cuerpo.addView(SeekBar(this).apply {
            max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            progress = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            progressTintList = ColorStateList.valueOf(m.c1)
            thumbTintList = ColorStateList.valueOf(m.c1)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar?, v: Int, delUsuario: Boolean) {
                    if (delUsuario) runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) }
                }
                override fun onStartTrackingTouch(b: SeekBar?) {}
                override fun onStopTrackingTouch(b: SeekBar?) {}
            })
        }, -1, dp(36))

        val avisos = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun llenar() {
            avisos.removeAllViews()
            val servicio = Escucha.instancia
            val lista = runCatching { servicio?.activeNotifications?.filter { Escucha.visible(it) } }.getOrNull()
                ?.sortedByDescending { it.postTime }
            if (lista.isNullOrEmpty()) {
                avisos.addView(texto(if (servicio == null) "Toca 🔔 Acceso para ver tus notificaciones"
                    else "Sin notificaciones", 13f).apply { alpha = 0.6f; setPadding(0, dp(20), 0, 0) })
                return
            }
            lista.forEach { n ->
                val x = n.notification.extras
                val tarjeta = LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    background = cristal(m.c2, 18)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    setOnClickListener {
                        runCatching { n.notification.contentIntent?.send() }
                        cerrarCajon()
                    }
                }
                tarjeta.addView(ImageView(this).apply {
                    setImageDrawable(porPaquete(n.packageName)?.icono?.constantState?.newDrawable())
                }, dp(34), dp(34))
                val columna = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                columna.addView(texto(x.getCharSequence("android.title").toString(), 14f).apply {
                    gravity = Gravity.START; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                })
                columna.addView(texto(x.getCharSequence("android.text")?.toString() ?: "", 12f).apply {
                    gravity = Gravity.START; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; alpha = 0.7f
                })
                tarjeta.addView(columna, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
                avisos.addView(tarjeta, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            }
            avisos.addView(texto("Limpiar todo", 14f, m.c1).apply {
                setPadding(0, dp(16), 0, dp(8))
                setOnClickListener { servicio?.cancelAllNotifications(); postDelayed({ llenar() }, 400) }
            })
        }
        llenar()
        cuerpo.addView(avisos, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        val capa = ScrollView(this).apply {
            setBackgroundColor(0xF5060312.toInt())
            isClickable = true
            addView(cuerpo)
        }
        raiz.addView(capa, -1, -1)
        capa.translationY = -raiz.height.toFloat()
        capa.animate().translationY(0f).setDuration(260).start()
        cajon = capa
    }

    // Deslizar arriba abre el cajón; abajo, el panel.
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_DOWN) { x0 = e.x; y0 = e.y }
        if (e.action == MotionEvent.ACTION_UP && cajon == null) {
            val dy = e.y - y0
            if (abs(dy) > dp(70) && abs(dy) > abs(e.x - x0)) {
                val cancelar = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancelar)
                cancelar.recycle()
                if (dy < 0) abrirCajon() else Barra.instancia?.abrirPanel() ?: abrirPanel()
                return true
            }
        }
        return super.dispatchTouchEvent(e)
    }
}
