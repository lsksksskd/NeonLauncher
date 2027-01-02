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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.Locale

/**
 * Espera a oír «Jarvis» con modelos pequeños (Vosk) dentro del teléfono y cumple la orden sin abrir pantallas.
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

    private val principal = Handler(Looper.getMainLooper())
    private var voz: TextToSpeech? = null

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
        if (voz == null) prepararVoz()
        if (!vivo) {
            vivo = true
            hilo = Thread {
                runCatching { escuchar() }.onFailure { avisar("⚠", "El oído falló: ${it.message}", 8000) }
                vivo = false
            }.also { it.start() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        vivo = false
        hilo?.join(1000)
        voz?.shutdown()
        voz = null
        super.onDestroy()
    }

    /** Los modelos viajan en el APK y Vosk necesita leerlos como archivos. */
    private fun modelo(nombre: String): File {
        val destino = File(filesDir, nombre)
        val listo = File(destino, ".listo")
        val version = packageManager.getPackageInfo(packageName, 0).longVersionCode.toString()
        if (listo.exists() && listo.readText() == version) return destino
        destino.deleteRecursively()
        fun copiar(ruta: String, a: File) {
            val dentro = assets.list(ruta).orEmpty()
            if (dentro.isEmpty()) assets.open(ruta).use { e -> a.outputStream().use { e.copyTo(it) } }
            else { a.mkdirs(); dentro.forEach { copiar("$ruta/$it", File(a, it)) } }
        }
        copiar(nombre, destino)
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
        // Uno pequeño en inglés reconoce «jarvis»; otro en español entiende la orden.
        val nombre = Model(modelo("despertar").absolutePath)
        val espanol = Model(modelo("ordenes").absolutePath)
        fun nuevoOyente() = Recognizer(nombre, 16000f,
            "[\"jarvis\", \"travis\", \"harvest\", \"java\", \"service\", \"charge\", \"jar\", \"car\", \"yes\", \"[unk]\"]").apply { setWords(true) }
        var oyente = nuevoOyente()
        var micro: AudioRecord? = null
        val bloque = ShortArray(3200)
        // Lo dicho desde la última pausa, para repasar la orden que vino junto al nombre.
        val frase = ArrayDeque<ShortArray>()
        var total = 0
        var descartado = 0
        var oidoEn = -1
        fun soltar() {
            micro?.let { runCatching { it.stop() }; it.release() }
            micro = null
        }
        fun reiniciar() {
            oyente.close()
            oyente = nuevoOyente()
            frase.clear()
            total = 0
            descartado = 0
            oidoEn = -1
        }
        try {
            while (vivo) {
                if (!puedeEscuchar(micro?.audioSessionId)) {
                    soltar()
                    if (total > 0) reiniciar()
                    Thread.sleep(500)
                    continue
                }
                val m = micro ?: AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 64000)
                    .also { micro = it; it.startRecording() }
                val n = m.read(bloque, 0, bloque.size)
                if (n <= 0) { soltar(); Thread.sleep(1000); continue }
                frase.addLast(bloque.copyOf(n))
                total += n
                while (total - descartado > 16000 * 12) descartado += frase.removeFirst().size
                val pausa = oyente.acceptWaveForm(bloque, n)
                if (!pausa && oidoEn < 0 && oyente.partialResult.contains("jarvis")) oidoEn = total
                // Con música de fondo puede no haber pausa: a los 6 segundos se corta igual.
                val largo = oidoEn >= 0 && total - oidoEn > 16000 * 6
                if (!pausa && !largo) continue
                val fin = finDeJarvis(if (pausa) oyente.result else oyente.finalResult)
                if (fin != null) {
                    val desde = (fin * 16000).toInt() - descartado - 1600
                    var orden = transcribir(espanol, unir(frase, desde))
                    if (orden.length < 3) {
                        vibrar()
                        avisar("🎙", "¿Señor?", 7000)
                        orden = dictado(espanol, m)
                    }
                    soltar()
                    if (orden.length >= 3) { ocupado = true; principal.post {
                        runCatching { cumplir(orden) }.onFailure { ocupado = false; avisar("⚠", "Falló: ${it.message}", 6000) }
                    } }
                    else avisar("🎙", "No le escuché", 2500)
                    Thread.sleep(1500)
                }
                reiniciar()
            }
        } finally {
            soltar()
            oyente.close()
            nombre.close()
            espanol.close()
        }
    }

    /** Segundo en que termina «jarvis», solo si fue lo primero que se dijo tras una pausa; si no, null. */
    private fun finDeJarvis(resultado: String): Double? {
        val palabras = JSONObject(resultado).optJSONArray("result") ?: return null
        val primera = palabras.optJSONObject(0) ?: return null
        if (primera.optString("word") != "jarvis" || primera.optDouble("conf") < 0.85) return null
        return primera.optDouble("end")
    }

    private fun unir(trozos: Collection<ShortArray>, desde: Int): ShortArray {
        val todo = ShortArray(trozos.sumOf { it.size })
        var i = 0
        trozos.forEach { it.copyInto(todo, i); i += it.size }
        return todo.copyOfRange(desde.coerceIn(0, todo.size), todo.size)
    }

    private val sobra = Regex("^(?:(?:jarvis|yarvis|harvis|yarbis|llarvis)\\s+)+")

    private fun texto(resultado: String) =
        JSONObject(resultado).optString("text").replace("[unk]", "").trim().replace(sobra, "").trim()

    private fun transcribir(m: Model, audio: ShortArray): String = Recognizer(m, 16000f).use { r ->
        val partes = mutableListOf<String>()
        var i = 0
        while (i < audio.size) {
            val trozo = audio.copyOfRange(i, minOf(i + 3200, audio.size))
            if (r.acceptWaveForm(trozo, trozo.size)) partes.add(texto(r.result))
            i += 3200
        }
        partes.add(texto(r.finalResult))
        partes.filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** Dijo solo «Jarvis»: se espera la orden hasta 7 segundos. */
    private fun dictado(m: Model, micro: AudioRecord): String = Recognizer(m, 16000f).use { r ->
        val bloque = ShortArray(3200)
        repeat(35) {
            val n = micro.read(bloque, 0, bloque.size)
            if (n > 0 && r.acceptWaveForm(bloque, n)) texto(r.result).let { if (it.length >= 3) return@use it }
        }
        texto(r.finalResult)
    }

    private fun vibrar() {
        runCatching { getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot(80, 200)) }
    }

    private fun avisar(icono: String, t: String, ms: Long) {
        principal.post {
            if (Barra.instancia?.avisarEnIsla(icono, t, ms) != true) Toast.makeText(this, t, Toast.LENGTH_LONG).show()
        }
    }

    /** Cumple la orden sin abrir la pantalla de Jarvis. Corre en el hilo principal. */
    private fun cumplir(orden: String) {
        vibrar()
        avisar("🎙", orden, 4000)
        Musica.pedido(orden)?.let { nombre ->
            ocupado = false
            return Musica.reproducir(this, nombre) { sono, t -> if (!sono) decir(t) }
        }
        val enLinea = getSharedPreferences("jarvis", MODE_PRIVATE).getBoolean("online", false)
        val r = if (enLinea && Web.esTema(orden)) null
            else runCatching { Cerebro(applicationContext).responder(orden) }.getOrNull()
        // Las preguntas largas necesitan la pantalla para mostrar la respuesta.
        if (r == null || r.paraModelo || (enLinea && r.desconocida)) {
            ocupado = false
            val abrir = Intent(this, Jarvis::class.java).putExtra("orden", orden).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { (Barra.instancia ?: this as Context).startActivity(abrir) }
            return
        }
        decir(r.texto)
        r.despues?.let { principal.postDelayed({ runCatching { it() } }, 1500) }
    }

    private fun decir(t: String) {
        avisar("🤖", t, 5000)
        val v = voz ?: run { ocupado = false; return }
        ocupado = true
        v.speak(t, TextToSpeech.QUEUE_FLUSH, null, "oido")
    }

    private fun prepararVoz() {
        voz = TextToSpeech(this) { estado ->
            val v = voz ?: return@TextToSpeech
            if (estado != TextToSpeech.SUCCESS) return@TextToSpeech
            val ajustes = getSharedPreferences("jarvis", MODE_PRIVATE)
            v.language = Locale("es", "US")
            ajustes.getString("voz", null)?.let { n -> runCatching { v.voices.firstOrNull { it.name == n }?.let { v.voice = it } } }
            v.setPitch(ajustes.getFloat("tono", 0.85f))
            v.setSpeechRate(ajustes.getFloat("velocidad", 1f))
            // Mientras habla no escucha, para no oírse a sí mismo.
            v.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { ocupado = false }
                @Deprecated("") override fun onError(id: String?) { ocupado = false }
            })
        }
    }
}
