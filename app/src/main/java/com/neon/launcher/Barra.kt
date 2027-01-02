package com.neon.launcher

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.Notification
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.*
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.widget.*
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.sqrt

/**
 * Dibuja encima de la barra de estado: la isla y las zonas que, al deslizar hacia abajo,
 * abren el panel neón en lugar del de Android.
 */
class Barra : AccessibilityService() {
    companion object {
        var instancia: Barra? = null
        private const val BLUETOOTH_BATERIA = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
    }

    private lateinit var ventanas: WindowManager
    private var isla: Isla? = null
    private val zonas = mutableListOf<View>()
    private var panel: View? = null
    private var linterna = false

    private val pantalla = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            montar()
            if (i.action == Intent.ACTION_USER_PRESENT && permitido()) isla?.mostrar("🔓", "Desbloqueado")
        }
    }
    private val estadoLinterna = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            linterna = enabled
            isla?.linterna = enabled
            refrescarIsla()
        }
    }
    private val camarasEnUso = mutableSetOf<String>()
    private val usoCamara = object : CameraManager.AvailabilityCallback() {
        override fun onCameraUnavailable(cameraId: String) { camarasEnUso.add(cameraId); privacidad() }
        override fun onCameraAvailable(cameraId: String) { camarasEnUso.remove(cameraId); privacidad() }
    }
    private val usoMicrofono = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
            isla?.microfono = !configs.isNullOrEmpty()
            refrescarIsla()
        }
    }
    private fun privacidad() {
        isla?.camara = camarasEnUso.isNotEmpty()
        refrescarIsla()
    }
    private fun nivelBateria() = getSystemService(BatteryManager::class.java)
        .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    private fun nombre(i: Intent): String? {
        @Suppress("DEPRECATION")
        val equipo = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
        return runCatching { equipo?.name }.getOrNull()
    }

    private var usb = 0
    private val cable = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            // "connected" solo es verdadero con una PC, no con un cargador.
            usb = if (!i.getBooleanExtra("connected", false)) 0 else if (i.getBooleanExtra("mtp", false)) 2 else 1
            isla?.estadoUsb(usb)
        }
    }

    /** Android no deja cambiar el modo USB desde una app: se abre su ventana de elección. */
    fun abrirUsb() {
        val intentos = listOf(
            Intent().setClassName("com.android.settings", "com.android.settings.Settings\$UsbDetailsActivity"),
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
            Intent(Settings.ACTION_SETTINGS))
        intentos.any { runCatching { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
    }

    private val sistema = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (isInitialStickyBroadcast || !permitido() || panel != null) return
            when (i.action) {
                Intent.ACTION_POWER_CONNECTED -> isla?.mostrar("⚡", "Cargando ${nivelBateria()} %")
                Intent.ACTION_POWER_DISCONNECTED -> isla?.mostrar("🔋", "${nivelBateria()} %")
                Intent.ACTION_BATTERY_LOW -> isla?.mostrar("🪫", "Batería baja ${nivelBateria()} %")
                AudioManager.RINGER_MODE_CHANGED_ACTION ->
                    when (getSystemService(AudioManager::class.java).ringerMode) {
                        AudioManager.RINGER_MODE_SILENT -> isla?.mostrar("🔕", "Silencio")
                        AudioManager.RINGER_MODE_VIBRATE -> isla?.mostrar("📳", "Vibrar")
                        else -> isla?.mostrar("🔔", "Sonido")
                    }
                Intent.ACTION_HEADSET_PLUG -> if (i.getIntExtra("state", 0) == 1) isla?.mostrar("🎧", "Conectados")
                BluetoothDevice.ACTION_ACL_CONNECTED -> isla?.mostrar("🎧", nombre(i) ?: "Conectado")
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> isla?.mostrar("🎧", "Desconectado")
                BLUETOOTH_BATERIA -> {
                    val nivel = i.getIntExtra("android.bluetooth.device.extra.BATTERY_LEVEL", -1)
                    if (nivel >= 0) isla?.mostrar("🎧", "${nombre(i) ?: ""} $nivel %")
                }
                BluetoothAdapter.ACTION_STATE_CHANGED ->
                    when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0)) {
                        BluetoothAdapter.STATE_ON -> isla?.mostrar("🔵", "Bluetooth activado")
                        BluetoothAdapter.STATE_OFF -> isla?.mostrar("⚪", "Bluetooth apagado")
                    }
            }
        }
    }

    /** Devuelve false si la isla no está montada. */
    fun avisarEnIsla(icono: String, texto: String, ms: Long): Boolean {
        val i = isla ?: return false
        i.mostrar(icono, texto, ms)
        return true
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
        val filtro = IntentFilter().apply {
            listOf(Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED, Intent.ACTION_BATTERY_LOW,
                AudioManager.RINGER_MODE_CHANGED_ACTION, Intent.ACTION_HEADSET_PLUG,
                BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED,
                BluetoothAdapter.ACTION_STATE_CHANGED, BLUETOOTH_BATERIA).forEach { addAction(it) }
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(sistema, filtro, Context.RECEIVER_EXPORTED)
        else registerReceiver(sistema, filtro)
        val filtroUsb = IntentFilter("android.hardware.usb.action.USB_STATE")
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(cable, filtroUsb, Context.RECEIVER_EXPORTED)
        else registerReceiver(cable, filtroUsb)
        getSystemService(CameraManager::class.java).registerAvailabilityCallback(usoCamara, null)
        getSystemService(AudioManager::class.java).registerAudioRecordingCallback(usoMicrofono, null)
        montar()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instancia === this) {
            instancia = null
            unregisterReceiver(pantalla)
            unregisterReceiver(sistema)
            unregisterReceiver(cable)
            getSystemService(CameraManager::class.java).unregisterTorchCallback(estadoLinterna)
            getSystemService(CameraManager::class.java).unregisterAvailabilityCallback(usoCamara)
            getSystemService(AudioManager::class.java).unregisterAudioRecordingCallback(usoMicrofono)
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
    /** Abre justo la conversación que generó el aviso. */
    fun abrirNotificacion(n: android.service.notification.StatusBarNotification) {
        val intento = n.notification.contentIntent
        val ok = intento != null && runCatching { intento.send() }.isSuccess
        if (!ok) packageManager.getLaunchIntentForPackage(n.packageName)?.let {
            runCatching { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        // Ya se abrió: el aviso no debe seguir ahí. Las actividades en curso se conservan.
        if (!n.isOngoing) Escucha.borrar(n)
    }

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
        soltarMusica()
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

    fun alternarLinterna() {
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
                "📡\nDatos" to { cerrarPanel(); datos.alternar() },
                "🎧\nBluetooth" to { lanzar(Settings.ACTION_BLUETOOTH_SETTINGS) }),
            listOf<Pair<String, () -> Unit>>(
                "☀️\nBrillo" to { mostrarBrillo() },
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

        cuerpo.addView(texto("🤖  Hablar con Jarvis", 15f, c).apply {
            background = cristal(c)
            setPadding(0, dp(14), 0, dp(14))
            setOnClickListener {
                cerrarPanel()
                runCatching { startActivity(Intent(this@Barra, Jarvis::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(4), dp(4), dp(4), 0) })

        if (usb > 0) cuerpo.addView(texto("🔌  USB: transferir archivos", 15f, c).apply {
            background = cristal(c)
            setPadding(0, dp(14), 0, dp(14))
            setOnClickListener { cerrarPanel(); abrirUsb() }
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(4), dp(4), dp(4), 0) })

        filaBrillo = brillo(c).also { cuerpo.addView(it) }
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

    private val datos by lazy { Datos(this) }
    fun alternarDatos() { datos.alternar() }
    private var filaBrillo: View? = null

    private fun mostrarBrillo() {
        if (!Settings.System.canWrite(this)) {
            cerrarPanel()
            Toast.makeText(this, "Activa el permiso para cambiar el brillo y vuelve", Toast.LENGTH_LONG).show()
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return
        }
        filaBrillo?.let { it.visibility = if (it.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
    }

    /** Deslizador de brillo, oculto hasta tocar "Brillo". */
    private fun brillo(c: Int): View {
        val id = resources.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
        val actual = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        // Algunos Xiaomi usan una escala mayor que 255.
        val maximo = maxOf(if (id > 0) resources.getInteger(id) else 255, actual, 255)
        val fila = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        fila.addView(texto("☀️", 18f))
        fila.addView(SeekBar(this).apply {
            max = 1000
            // Curva cuadrática: más precisión en los brillos bajos.
            progress = (sqrt(actual.toDouble() / maximo) * 1000).toInt()
            progressTintList = ColorStateList.valueOf(c)
            thumbTintList = ColorStateList.valueOf(c)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar?, v: Int, delUsuario: Boolean) {
                    if (!delUsuario) return
                    val p = v / 1000.0
                    runCatching {
                        Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                        Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS,
                            maxOf(1, (p * p * maximo).toInt()))
                    }
                }
                override fun onStartTrackingTouch(b: SeekBar?) {}
                override fun onStopTrackingTouch(b: SeekBar?) {}
            })
        }, LinearLayout.LayoutParams(0, dp(40), 1f))
        fila.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        return fila
    }

    private var seguida: MediaController? = null
    private var alCambiar: MediaController.Callback? = null

    private fun soltarMusica() {
        alCambiar?.let { seguida?.unregisterCallback(it) }
        alCambiar = null
        seguida = null
    }

    private fun musica(cuerpo: LinearLayout, c: Int) {
        val sesion = runCatching {
            getSystemService(MediaSessionManager::class.java)
                .getActiveSessions(ComponentName(this, Escucha::class.java)).firstOrNull()
        }.getOrNull() ?: return
        val tarjeta = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cristal(c)
            setPadding(dp(14), dp(12), dp(14), dp(6))
        }
        val arte = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val titulo = texto("", 16f)
        val artista = texto("", 13f, c)
        tarjeta.addView(arte, LinearLayout.LayoutParams(dp(110), dp(110)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        tarjeta.addView(titulo)
        tarjeta.addView(artista)
        val play = texto("", 26f, c)
        fun pintar() {
            val d = sesion.metadata
            arte.setImageBitmap(d?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: d?.getBitmap(MediaMetadata.METADATA_KEY_ART))
            titulo.text = d?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
            artista.text = d?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
            play.text = if (sesion.playbackState?.state == PlaybackState.STATE_PLAYING) "⏸︎" else "▶︎"
        }
        val botones = LinearLayout(this)
        val anterior = texto("⏮︎", 26f, c).apply { setOnClickListener { sesion.transportControls.skipToPrevious() } }
        val siguiente = texto("⏭︎", 26f, c).apply { setOnClickListener { sesion.transportControls.skipToNext() } }
        play.setOnClickListener {
            if (sesion.playbackState?.state == PlaybackState.STATE_PLAYING) sesion.transportControls.pause()
            else sesion.transportControls.play()
        }
        listOf(anterior, play, siguiente).forEach { botones.addView(it, LinearLayout.LayoutParams(0, dp(50), 1f)) }
        tarjeta.addView(botones)
        cuerpo.addView(tarjeta, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        soltarMusica()
        seguida = sesion
        alCambiar = object : MediaController.Callback() {
            override fun onMetadataChanged(metadata: MediaMetadata?) = pintar()
            override fun onPlaybackStateChanged(state: PlaybackState?) = pintar()
        }.also { sesion.registerCallback(it) }
        pintar()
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
            }
            tarjeta.deslizable({ Escucha.borrar(n); cuerpo.removeView(tarjeta) }) {
                cerrarPanel()
                abrirNotificacion(n)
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
            setOnClickListener { Escucha.historial.clear(); servicio?.cancelAllNotifications(); cerrarPanel() }
        })
    }
}
