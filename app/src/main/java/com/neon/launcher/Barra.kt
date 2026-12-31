package com.neon.launcher

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.Notification
import android.content.*
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.text.TextUtils
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.widget.*
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Dibuja encima de la barra de estado: la isla y las zonas que, al deslizar hacia abajo,
 * abren el panel neón en lugar del de Android.
 */
class Barra : AccessibilityService() {
    companion object { var instancia: Barra? = null }

    private lateinit var ventanas: WindowManager
    private var isla: Isla? = null
    private val zonas = mutableListOf<View>()
    private var panel: View? = null
    private var linterna = false

    private val pantalla = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = montar()
    }
    private val estadoLinterna = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) { linterna = enabled }
    }

    override fun onServiceConnected() {
        instancia = this
        ventanas = getSystemService(WindowManager::class.java)
        isla = Isla(this)
        registerReceiver(pantalla, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        getSystemService(CameraManager::class.java).registerTorchCallback(estadoLinterna, null)
        montar()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instancia === this) {
            instancia = null
            unregisterReceiver(pantalla)
            getSystemService(CameraManager::class.java).unregisterTorchCallback(estadoLinterna)
            desmontar()
        }
        return false
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        montar()
    }

    fun avisar(n: android.service.notification.StatusBarNotification) { if (permitido()) isla?.avisar(n) }
    fun refrescarIsla() { if (permitido() && panel == null) isla?.refrescar() }

    /** Nada en la pantalla de bloqueo ni en horizontal (juegos y videos). */
    private fun permitido(): Boolean {
        val bloqueo = getSystemService(KeyguardManager::class.java)
        return !bloqueo.isKeyguardLocked && resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
    }

    fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    fun altoBarra(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(32)
    }
    fun color() = when (LocalTime.now().hour) {
        in 5..11 -> 0xFF00F0FF.toInt()
        in 12..18 -> 0xFFFF2BD6.toInt()
        else -> 0xFF39FF14.toInt()
    }

    fun parametros(ancho: Int, alto: Int, gravedad: Int, extra: Int) = WindowManager.LayoutParams(
        ancho, alto, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or extra,
        PixelFormat.TRANSLUCENT).apply {
        gravity = gravedad
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    private fun montar() {
        desmontar()
        if (!permitido()) return
        // Todo el ancho de la barra: ningún deslizamiento desde arriba llega al panel de Android.
        val zona = View(this)
        bajarAbrePanel(zona)
        ventanas.addView(zona, parametros(-1, altoBarra() + dp(6), Gravity.TOP,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE))
        zonas.add(zona)
        isla?.refrescar()
    }

    /** Arrastrar hacia abajo sobre la vista abre el panel; un toque normal sigue funcionando. */
    fun bajarAbrePanel(vista: View) {
        vista.isClickable = true
        var y0 = 0f
        vista.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) y0 = e.rawY
            if (e.action == MotionEvent.ACTION_MOVE && e.rawY - y0 > dp(20)) abrirPanel()
            false
        }
    }

    private fun desmontar() {
        cerrarPanel(false)
        zonas.forEach { runCatching { ventanas.removeView(it) } }
        zonas.clear()
        isla?.quitar()
    }

    private fun cerrarPanel(volver: Boolean = true) {
        val v = panel ?: return
        panel = null
        runCatching { ventanas.removeView(v) }
        if (volver) isla?.refrescar()
    }

    private fun texto(t: CharSequence, tam: Float, c: Int = Color.WHITE) = TextView(this).apply {
        text = t
        textSize = tam
        setTextColor(c)
        gravity = Gravity.CENTER
    }

    private fun cristal(borde: Int) = GradientDrawable().apply {
        setColor(0xFF100C24.toInt())
        cornerRadius = dp(20).toFloat()
        setStroke(dp(1), borde)
    }

    private fun lanzar(accion: String) {
        cerrarPanel()
        runCatching { startActivity(Intent(accion).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private fun alternarLinterna() {
        val camaras = getSystemService(CameraManager::class.java)
        runCatching {
            val id = camaras.cameraIdList.first {
                camaras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            camaras.setTorchMode(id, !linterna)
        }
    }

    fun abrirPanel() {
        if (panel != null || !permitido()) return
        val c = color()
        val cuerpo = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), altoBarra() + dp(12), dp(16), dp(40))
        }
        cuerpo.addView(texto(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")), 52f, c))

        listOf(
            listOf<Pair<String, () -> Unit>>(
                "🔦\nLinterna" to { alternarLinterna() },
                "📶\nWi-Fi" to { lanzar(Settings.Panel.ACTION_WIFI) },
                "🌐\nInternet" to { lanzar(Settings.Panel.ACTION_INTERNET_CONNECTIVITY) },
                "🎧\nBluetooth" to { lanzar(Settings.ACTION_BLUETOOTH_SETTINGS) }),
            listOf<Pair<String, () -> Unit>>(
                "☀️\nBrillo" to { lanzar(Settings.ACTION_DISPLAY_SETTINGS) },
                "⚙️\nAjustes" to { lanzar(Settings.ACTION_SETTINGS) },
                "🔒\nBloquear" to { cerrarPanel(); performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) },
                "📱\nAndroid" to { cerrarPanel(); performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS) })
        ).forEach { grupo ->
            val linea = LinearLayout(this)
            grupo.forEach { (nombre, accion) ->
                linea.addView(texto(nombre, 12f).apply {
                    background = cristal(c)
                    setPadding(0, dp(14), 0, dp(14))
                    setOnClickListener { accion() }
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            }
            cuerpo.addView(linea)
        }

        val audio = getSystemService(AudioManager::class.java)
        cuerpo.addView(SeekBar(this).apply {
            max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            progress = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            progressTintList = ColorStateList.valueOf(c)
            thumbTintList = ColorStateList.valueOf(c)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar?, v: Int, delUsuario: Boolean) {
                    if (delUsuario) runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) }
                }
                override fun onStartTrackingTouch(b: SeekBar?) {}
                override fun onStopTrackingTouch(b: SeekBar?) {}
            })
        }, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(12) })

        musica(cuerpo, c)
        notificaciones(cuerpo, c)
        cuerpo.addView(texto("✕ Cerrar", 16f, c).apply {
            setPadding(0, dp(24), 0, dp(12))
            setOnClickListener { cerrarPanel() }
        })

        val capa = object : ScrollView(this) {
            override fun dispatchKeyEvent(e: KeyEvent): Boolean {
                if (e.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e)
                if (e.action == KeyEvent.ACTION_UP) cerrarPanel()
                return true
            }
        }
        capa.setBackgroundColor(0xFF060312.toInt())
        capa.addView(cuerpo)
        isla?.quitar()
        ventanas.addView(capa, parametros(-1, -1, Gravity.TOP, 0))
        panel = capa
        capa.translationY = -dp(300).toFloat()
        capa.alpha = 0f
        capa.animate().translationY(0f).alpha(1f).setDuration(220).start()
    }

    private fun musica(cuerpo: LinearLayout, c: Int) {
        val sesion = runCatching {
            getSystemService(MediaSessionManager::class.java)
                .getActiveSessions(ComponentName(this, Escucha::class.java)).firstOrNull()
        }.getOrNull() ?: return
        val datos = sesion.metadata ?: return
        val tarjeta = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cristal(c)
            setPadding(dp(14), dp(12), dp(14), dp(6))
        }
        tarjeta.addView(texto(datos.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "", 16f))
        tarjeta.addView(texto(datos.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "", 13f, c))
        val botones = LinearLayout(this)
        var sonando = sesion.playbackState?.state == PlaybackState.STATE_PLAYING
        listOf("⏮︎", "⏯︎", "⏭︎").forEachIndexed { n, simbolo ->
            botones.addView(texto(simbolo, 26f, c).apply {
                setOnClickListener {
                    when (n) {
                        0 -> sesion.transportControls.skipToPrevious()
                        2 -> sesion.transportControls.skipToNext()
                        else -> {
                            if (sonando) sesion.transportControls.pause() else sesion.transportControls.play()
                            sonando = !sonando
                        }
                    }
                }
            }, LinearLayout.LayoutParams(0, dp(50), 1f))
        }
        tarjeta.addView(botones)
        cuerpo.addView(tarjeta, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }

    private fun notificaciones(cuerpo: LinearLayout, c: Int) {
        val servicio = Escucha.instancia
        val lista = runCatching { servicio?.activeNotifications?.filter { Escucha.visible(it) } }.getOrNull()
            ?.sortedByDescending { it.postTime }
        if (lista.isNullOrEmpty()) {
            cuerpo.addView(texto(if (servicio == null) "Activa el acceso a notificaciones desde el launcher"
                else "Sin notificaciones", 13f, 0x99FFFFFF.toInt()).apply { setPadding(0, dp(20), 0, 0) })
            return
        }
        lista.forEach { n ->
            val x = n.notification.extras
            val tarjeta = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = cristal(c)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setOnClickListener {
                    cerrarPanel()
                    runCatching { n.notification.contentIntent?.send() }
                }
            }
            tarjeta.addView(ImageView(this).apply {
                setImageDrawable(runCatching { packageManager.getApplicationIcon(n.packageName) }.getOrNull())
            }, dp(34), dp(34))
            val columna = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            listOf(Notification.EXTRA_TITLE to 14f, Notification.EXTRA_TEXT to 12f).forEach { (dato, tam) ->
                columna.addView(texto(x.getCharSequence(dato) ?: "", tam).apply {
                    gravity = Gravity.START
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            tarjeta.addView(columna, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
            cuerpo.addView(tarjeta, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        cuerpo.addView(texto("Limpiar todo", 14f, c).apply {
            setPadding(0, dp(16), 0, 0)
            setOnClickListener { servicio?.cancelAllNotifications(); cerrarPanel() }
        })
    }
}
