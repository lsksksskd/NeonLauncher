package com.neon.launcher

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Lee un libro en voz alta, también con la pantalla apagada. Se presenta como un reproductor,
 * así la isla, el panel y los auriculares lo controlan.
 */
class Lector : Service() {
    companion object {
        var servicio: Lector? = null
        /** La pantalla de lectura se apunta aquí para repintarse. */
        var alCambiar: (() -> Unit)? = null
    }

    var nombre = ""
        private set
    var trozos = listOf<String>()
        private set
    var indice = 0
        private set
    var sonando = false
        private set
    /** Letra del trozo actual por la que va la voz, para reanudar ahí mismo. */
    private var desde = 0

    private val principal = Handler(Looper.getMainLooper())
    private var voz: TextToSpeech? = null
    private var lista = false
    private var generacion = 0
    private var fallos = 0
    private var reanudar = false
    private lateinit var sesion: MediaSession
    private lateinit var audio: AudioManager
    private lateinit var despierto: PowerManager.WakeLock

    private val atributos = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    private val foco by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(atributos)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ cambio ->
                if (cambio == AudioManager.AUDIOFOCUS_GAIN) { if (reanudar) seguir() }
                else if (sonando) {
                    val volver = cambio != AudioManager.AUDIOFOCUS_LOSS
                    pausar()
                    reanudar = volver
                }
            }, principal).build()
    }

    /** Se quitaron los auriculares. */
    private val ruido = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = pausar()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        servicio = this
        audio = getSystemService(AudioManager::class.java)
        despierto = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "neon:lector")
        sesion = MediaSession(this, "lector")
        sesion.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = seguir()
            override fun onPause() = pausar()
            override fun onSkipToNext() = ir(indice + 1)
            override fun onSkipToPrevious() = ir(indice - 1)
            override fun onStop() = pausar()
        })
        sesion.isActive = true
        registerReceiver(ruido, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        voz = TextToSpeech(this) { estado ->
            if (estado != TextToSpeech.SUCCESS) return@TextToSpeech
            voz?.language = Locale("es", "US")
            voz?.setAudioAttributes(atributos)
            voz?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) { principal.post { fallos = 0; anotar(id, 0) } }
                // Palabra por palabra, si la voz lo informa; si no, queda el inicio de la frase.
                override fun onRangeStart(id: String?, start: Int, end: Int, frame: Int) {
                    principal.post { anotar(id, start) }
                }
                override fun onDone(id: String?) { principal.post { avanzar(id) } }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    principal.post { if (++fallos > 3) pausar() else avanzar(id) }
                }
            })
            lista = true
            if (sonando) decir()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(4, nota(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        val libro = intent?.getStringExtra("libro")
        if (libro == null) stopSelf() else abrir(libro)
        return START_NOT_STICKY
    }

    private fun abrir(libro: String) {
        if (libro != nombre) {
            pausar()
            val archivo = Libros.archivo(this, libro)
            if (!archivo.exists()) return
            nombre = libro
            trozos = Libros.trozos(archivo.readText())
            indice = getSharedPreferences("lector", MODE_PRIVATE).getInt(libro, 0)
                .coerceIn(0, maxOf(0, trozos.size - 1))
            desde = getSharedPreferences("lector", MODE_PRIVATE).getInt("$libro@", 0)
        }
        seguir()
    }

    fun seguir() {
        if (trozos.isEmpty()) return
        reanudar = false
        if (audio.requestAudioFocus(foco) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        sonando = true
        fallos = 0
        if (!despierto.isHeld) despierto.acquire(4 * 3600_000L)
        decir()
        publicar()
    }

    fun pausar() {
        reanudar = false
        if (!sonando) return
        sonando = false
        generacion++
        voz?.stop()
        guardar()
        if (despierto.isHeld) despierto.release()
        publicar()
    }

    fun ir(destino: Int) {
        if (trozos.isEmpty()) return
        indice = destino.coerceIn(0, trozos.size - 1)
        desde = 0
        guardar()
        if (sonando) decir()
        publicar()
    }

    /** Vuelve a leer el trozo actual, por ejemplo al cambiar la velocidad. */
    fun releer() { if (sonando) decir() }

    private fun decir() {
        if (!lista) return
        val ajustes = getSharedPreferences("jarvis", MODE_PRIVATE)
        ajustes.getString("voz", null)?.let { elegida ->
            runCatching { voz?.voices?.firstOrNull { it.name == elegida }?.let { voz?.voice = it } }
        }
        voz?.setPitch(ajustes.getFloat("tono", 0.85f))
        voz?.setSpeechRate(getSharedPreferences("lector", MODE_PRIVATE).getFloat("_velocidad", 1f))
        generacion++
        val trozo = trozos[indice]
        if (desde !in trozo.indices) desde = 0
        // Una locución por frase: cada una sabe en qué letra del trozo empieza.
        val cortes = listOf(desde) + Regex("(?<=[.!?…])\\s+").findAll(trozo, desde)
            .map { it.range.last + 1 }.filter { it < trozo.length }.toList()
        cortes.forEachIndexed { n, inicio ->
            val fin = cortes.getOrElse(n + 1) { trozo.length }
            val ultima = if (n == cortes.lastIndex) 1 else 0
            voz?.speak(trozo.substring(inicio, fin), if (n == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                null, "$generacion:$inicio:$ultima")
        }
    }

    private fun anotar(id: String?, dentro: Int) {
        val partes = id?.split(":") ?: return
        if (sonando && partes[0] == "$generacion") desde = partes[1].toInt() + dentro
    }

    private fun avanzar(id: String?) {
        val partes = id?.split(":") ?: return
        if (!sonando || partes[0] != "$generacion" || partes[2] != "1") return
        desde = 0
        if (indice >= trozos.size - 1) {
            pausar()
            indice = 0
            desde = 0
            guardar()
            publicar()
            return
        }
        indice++
        guardar()
        decir()
        publicar()
    }

    private fun guardar() = getSharedPreferences("lector", MODE_PRIVATE).edit()
        .putInt(nombre, indice).putInt("$nombre@", desde).apply()

    private val portada by lazy {
        val b = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        getDrawable(R.drawable.logo)?.apply { setBounds(0, 0, 256, 256); draw(Canvas(b)) }
        b
    }

    private fun publicar() {
        sesion.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, nombre)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Parte ${indice + 1} de ${trozos.size}")
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, portada).build())
        sesion.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .setState(if (sonando) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f).build())
        getSystemService(NotificationManager::class.java).notify(4, nota())
        alCambiar?.invoke()
    }

    private fun nota(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("libro", "Lectura en voz alta", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, "libro")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(nombre.ifEmpty { "Lector" })
            .setContentIntent(PendingIntent.getActivity(this, 8, Intent(this, Lectura::class.java),
                PendingIntent.FLAG_IMMUTABLE))
            .setStyle(Notification.MediaStyle().setMediaSession(sesion.sessionToken))
            .build()
    }

    override fun onDestroy() {
        pausar()
        servicio = null
        unregisterReceiver(ruido)
        audio.abandonAudioFocusRequest(foco)
        sesion.release()
        voz?.shutdown()
        alCambiar?.invoke()
        super.onDestroy()
    }
}
