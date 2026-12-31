package com.neon.launcher

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.*
import android.provider.MediaStore
import android.widget.Toast

/** Temporizador y cronómetro propios de la isla. */
object Herramientas {
    private val reloj = Handler(Looper.getMainLooper())

    /** Momento (elapsedRealtime) en que termina el temporizador; 0 si no hay. */
    var fin = 0L
        private set
    private var alarma: Ringtone? = null
    val sonando get() = alarma != null

    var inicio = 0L
        private set
    var guardado = 0L
        private set
    val hayCrono get() = inicio > 0 || guardado > 0
    val corriendo get() = inicio > 0
    fun transcurrido() = guardado + if (corriendo) SystemClock.elapsedRealtime() - inicio else 0L

    fun iniciarCrono() { if (!corriendo) inicio = SystemClock.elapsedRealtime(); refrescar() }
    fun pausarCrono() { guardado = transcurrido(); inicio = 0; refrescar() }
    fun borrarCrono() { inicio = 0; guardado = 0; refrescar() }

    private fun aviso(c: Context) = PendingIntent.getBroadcast(c, 7, Intent(c, FinTemporizador::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun temporizador(c: Context, minutos: Int) {
        fin = SystemClock.elapsedRealtime() + minutos * 60_000L
        runCatching {
            c.getSystemService(AlarmManager::class.java)
                .setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, fin, aviso(c))
        }
        refrescar()
    }

    fun cancelarTemporizador(c: Context) {
        fin = 0
        alarma?.stop()
        alarma = null
        c.getSystemService(AlarmManager::class.java).cancel(aviso(c))
        refrescar()
    }

    fun sonar(c: Context) {
        fin = 0
        alarma = RingtoneManager.getRingtone(c, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
        alarma?.play()
        reloj.postDelayed({ if (sonando) cancelarTemporizador(c) }, 60_000)
        refrescar()
    }

    fun refrescar() { Barra.instancia?.refrescarIsla() }
}

class FinTemporizador : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = Herramientas.sonar(c.applicationContext)
}

/** Notas de voz: graba en Música/NotasNeon mientras la isla muestra el tiempo. */
class Grabadora : Service() {
    companion object {
        var desde = 0L
            private set
    }

    private var grabador: MediaRecorder? = null
    private var archivo: ParcelFileDescriptor? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (grabador != null) return START_NOT_STICKY
        val canal = NotificationChannel("voz", "Notas de voz", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(canal)
        val nota = Notification.Builder(this, "voz").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Grabando nota de voz").build()
        runCatching {
            startForeground(3, nota, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            val datos = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "nota-${System.currentTimeMillis()}.m4a")
                put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Music/NotasNeon")
            }
            val uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, datos)!!
            archivo = contentResolver.openFileDescriptor(uri, "w")
            @Suppress("DEPRECATION")
            val g = MediaRecorder()
            g.setAudioSource(MediaRecorder.AudioSource.MIC)
            g.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            g.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            g.setAudioEncodingBitRate(128000)
            g.setAudioSamplingRate(44100)
            g.setOutputFile(archivo!!.fileDescriptor)
            g.prepare()
            g.start()
            grabador = g
            desde = SystemClock.elapsedRealtime()
        }.onFailure {
            Toast.makeText(this, "No se pudo grabar", Toast.LENGTH_SHORT).show()
            stopSelf()
        }
        Herramientas.refrescar()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        val guardada = grabador != null && runCatching { grabador?.stop() }.isSuccess
        grabador?.release()
        grabador = null
        archivo?.close()
        archivo = null
        desde = 0
        if (guardada) Toast.makeText(this, "Nota guardada en Música/NotasNeon", Toast.LENGTH_LONG).show()
        Herramientas.refrescar()
    }
}

/** Ventana invisible: Android solo deja pedir permisos y empezar a grabar desde una actividad. */
class Puente : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val permiso = if (intent.getStringExtra("que") == "bluetooth") {
            if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT else null
        } else Manifest.permission.RECORD_AUDIO
        if (permiso == null || checkSelfPermission(permiso) == PackageManager.PERMISSION_GRANTED) seguir()
        else requestPermissions(arrayOf(permiso), 1)
    }

    override fun onRequestPermissionsResult(codigo: Int, permisos: Array<out String>, resultados: IntArray) {
        if (resultados.firstOrNull() == PackageManager.PERMISSION_GRANTED) seguir() else finish()
    }

    private var hecho = false
    private var listo = false

    private fun seguir() {
        listo = true
        if (hasWindowFocus()) actuar()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && listo) actuar()
    }

    private fun actuar() {
        if (hecho) return
        hecho = true
        if (intent.getStringExtra("que") == "grabar") startForegroundService(Intent(this, Grabadora::class.java))
        Herramientas.refrescar()
        finish()
    }
}
