package com.neon.launcher

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File

/**
 * Espera a oír «Jarvis» con un modelo pequeño (Vosk) dentro del teléfono y abre el asistente.
 * No guarda ni envía audio. Descansa con la pantalla apagada o bloqueada y si otra app usa el micrófono.
 */
class Oido : Service() {
    companion object {
        /** Jarvis está usando el micrófono. */
        @Volatile var ocupado = false

        fun activado(c: Context) = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE).getBoolean("despertar", false)

        /** Se llama con una pantalla de la app a la vista: Android no deja abrir el micrófono desde el fondo. */
        fun asegurar(c: Context) {
            val servicio = Intent(c, Oido::class.java)
            if (activado(c) && c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                runCatching { c.startForegroundService(servicio) }
            else c.stopService(servicio)
        }
    }

    @Volatile private var vivo = false
    private var hilo: Thread? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val avisos = getSystemService(NotificationManager::class.java)
        avisos.createNotificationChannel(NotificationChannel("oido", "Palabra «Jarvis»", NotificationManager.IMPORTANCE_LOW))
        val aviso = Notification.Builder(this, "oido").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Diga «Jarvis»").setOngoing(true).build()
        if (runCatching { startForeground(41, aviso, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }.isFailure) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!vivo) {
            vivo = true
            hilo = Thread { runCatching { escuchar() }; vivo = false }.also { it.start() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        vivo = false
        hilo?.join(1000)
        super.onDestroy()
    }

    /** El modelo viaja en el APK y Vosk necesita leerlo como archivos. */
    private fun modelo(): File {
        val destino = File(filesDir, "despertar")
        val listo = File(destino, ".listo")
        val version = packageManager.getPackageInfo(packageName, 0).longVersionCode.toString()
        if (listo.exists() && listo.readText() == version) return destino
        destino.deleteRecursively()
        fun copiar(ruta: String, a: File) {
            val dentro = assets.list(ruta).orEmpty()
            if (dentro.isEmpty()) assets.open(ruta).use { e -> a.outputStream().use { e.copyTo(it) } }
            else { a.mkdirs(); dentro.forEach { copiar("$ruta/$it", File(a, it)) } }
        }
        copiar("despertar", destino)
        listo.writeText(version)
        return destino
    }

    private fun puedeEscuchar(propio: Int?): Boolean {
        val audio = getSystemService(AudioManager::class.java)
        return !ocupado && getSystemService(PowerManager::class.java).isInteractive &&
            !getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
            audio.mode == AudioManager.MODE_NORMAL &&
            audio.activeRecordingConfigurations.none { it.clientAudioSessionId != propio }
    }

    @SuppressLint("MissingPermission")
    private fun escuchar() {
        val modelo = Model(modelo().absolutePath)
        // Solo distingue «jarvis» del resto.
        val oyente = Recognizer(modelo, 16000f, "[\"jarvis\", \"[unk]\"]")
        oyente.setWords(true)
        var micro: AudioRecord? = null
        val bloque = ShortArray(3200)
        fun soltar() {
            micro?.let { runCatching { it.stop() }; it.release() }
            micro = null
        }
        try {
            while (vivo) {
                if (!puedeEscuchar(micro?.audioSessionId)) {
                    soltar()
                    oyente.reset()
                    Thread.sleep(500)
                    continue
                }
                val m = micro ?: AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 32000)
                    .also { micro = it; it.startRecording() }
                val n = m.read(bloque, 0, bloque.size)
                if (n <= 0) { soltar(); Thread.sleep(1000); continue }
                if (oyente.acceptWaveForm(bloque, n) && esJarvis(oyente.result)) {
                    soltar()
                    oyente.reset()
                    despertar()
                    // Tiempo para que Jarvis tome el micrófono.
                    Thread.sleep(3000)
                }
            }
        } finally {
            soltar()
            oyente.close()
            modelo.close()
        }
    }

    private fun esJarvis(resultado: String): Boolean {
        val palabras = JSONObject(resultado).optJSONArray("result") ?: return false
        return (0 until palabras.length()).map { palabras.getJSONObject(it) }
            .any { it.optString("word") == "jarvis" && it.optDouble("conf") > 0.75 }
    }

    private fun despertar() {
        ocupado = true
        getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot(80, 200))
        val abrir = Intent(this, Jarvis::class.java).putExtra("despertado", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // El servicio de accesibilidad puede abrir pantallas aunque la app esté detrás.
        val abierto = runCatching { (Barra.instancia ?: this as Context).startActivity(abrir) }.isSuccess
        // Si Android no la deja abrir, se vuelve a escuchar solo.
        android.os.Handler(mainLooper).postDelayed({ if (!Jarvis.aLaVista) ocupado = false }, 2500)
        if (!abierto) ocupado = false
    }
}
