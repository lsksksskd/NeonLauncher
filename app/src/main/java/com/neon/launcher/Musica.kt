package com.neon.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.service.media.MediaBrowserService

/** Pide una canción concreta a la app de música sin abrirla. */
object Musica {
    private val apps = listOf(
        "app.morphe.android.apps.youtube.music", "app.revanced.android.apps.youtube.music",
        "com.google.android.apps.youtube.music", "com.spotify.music")

    private val principal = Handler(Looper.getMainLooper())
    private var navegador: MediaBrowser? = null

    private val orden = Regex("^(?:oye\\s+)?(?:jarvis[,\\s]+)?(?:pon|ponme|reproduce|reprodúceme|toca|tócame|" +
        "quiero (?:escuchar|oír|oir)|(?:busca|búscame)(?=.*(?:canci[oó]n|m[uú]sica|youtube|yt)))\\s+(.+)$",
        RegexOption.IGNORE_CASE)
    private val relleno = Regex("^(?:(?:la|una|el) )?(?:canci[oó]n|m[uú]sica|tema|canciones)(?: (?:de|del|llamada|que se llama))? ",
        RegexOption.IGNORE_CASE)
    private val cola = Regex("\\s+en (?:youtube|yt)(?: ?m[uú]si[ck])?$", RegexOption.IGNORE_CASE)
    private val otraCosa = Regex("temporizador|alarma|cron[oó]metro|linterna|volumen|brillo|modo |vibra|silencio|pausa|" +
        "^(?:la |el )?(?:siguiente|anterior)$", RegexOption.IGNORE_CASE)
    private val generico = Regex("^(?:(?:la|una|algo de|mi) )?(?:m[uú]sica|canci[oó]n|algo|play)$", RegexOption.IGNORE_CASE)

    /** El nombre pedido, o null si la frase no pide una canción concreta. */
    fun pedido(frase: String): String? {
        val resto = orden.find(frase.trim().trimEnd('.', '?', '!'))?.groupValues?.get(1)
            ?.replace(cola, "")?.trim() ?: return null
        if (generico.matches(resto) || otraCosa.containsMatchIn(resto)) return null
        return resto.replace(relleno, "").trim().ifEmpty { null }
    }

    private fun sesion(c: Context, paquete: String): MediaController? = runCatching {
        c.getSystemService(MediaSessionManager::class.java)
            .getActiveSessions(ComponentName(c, Escucha::class.java)).firstOrNull { it.packageName == paquete }
    }.getOrNull()

    private fun titulo(m: MediaController) = m.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()

    /** [fin] recibe si sonó y el texto para mostrar. */
    fun reproducir(contexto: Context, busqueda: String, fin: (Boolean, String) -> Unit) {
        val c = contexto.applicationContext
        val paquete = apps.firstOrNull { c.packageManager.getLaunchIntentForPackage(it) != null }
            ?: return fin(false, "No encuentro YT Music ni Spotify.")
        sesion(c, paquete)?.let { return pedir(it, busqueda, fin) }

        // La app está cerrada: se despierta su servicio de música, sin mostrarla.
        val servicio = c.packageManager.queryIntentServices(
            Intent(MediaBrowserService.SERVICE_INTERFACE).setPackage(paquete), 0).firstOrNull()?.serviceInfo
            ?: return fin(false, "Esa app no permite pedirle canciones en segundo plano.")
        var resuelto = false
        fun fallar() {
            if (resuelto) return
            resuelto = true
            fin(false, "La app de música no me dejó conectar en segundo plano. Ábrala una vez y repita la orden.")
        }
        navegador?.disconnect()
        navegador = MediaBrowser(c, ComponentName(servicio.packageName, servicio.name),
            object : MediaBrowser.ConnectionCallback() {
                override fun onConnected() {
                    val token = navegador?.sessionToken ?: return fallar()
                    if (resuelto) return
                    resuelto = true
                    pedir(MediaController(c, token), busqueda, fin)
                }
                override fun onConnectionFailed() = fallar()
            }, null).also { it.connect() }
        principal.postDelayed({ fallar() }, 6000)
    }

    private fun pedir(m: MediaController, busqueda: String, fin: (Boolean, String) -> Unit) {
        val antes = titulo(m)
        m.transportControls.playFromSearch(busqueda, Bundle().apply {
            putString(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            putString(android.app.SearchManager.QUERY, busqueda)
        })
        val palabras = busqueda.lowercase().split(" ").filter { it.length > 2 }
        // La búsqueda tarda según la conexión: se comprueba varias veces.
        fun comprobar(quedan: Int) {
            principal.postDelayed({
                val ahora = titulo(m)
                val autor = m.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
                val suena = m.playbackState?.state == PlaybackState.STATE_PLAYING
                val coincide = palabras.any { "$ahora $autor".lowercase().contains(it) }
                when {
                    suena && ahora.isNotEmpty() && (ahora != antes || coincide) -> fin(true, "Suena: $ahora · $autor")
                    quedan > 0 -> comprobar(quedan - 1)
                    else -> fin(false, "La app de música no cambió de canción con esa búsqueda.")
                }
            }, 1000)
        }
        comprobar(9)
    }
}
