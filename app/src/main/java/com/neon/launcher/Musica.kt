package com.neon.launcher

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.service.media.MediaBrowserService
import android.widget.Toast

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
        // YT Music y sus versiones ignoran la búsqueda por intent: se les da el enlace exacto.
        if (paquete != "com.spotify.music") return porEnlace(c, paquete, busqueda, fin)
        val plan = { abrirYVolver(c, paquete, busqueda, fin) }
        sesion(c, paquete)?.let { return pedir(it, busqueda, plan, fin) }

        // La app está cerrada: se despierta su servicio de música, sin mostrarla.
        val servicio = c.packageManager.queryIntentServices(
            Intent(MediaBrowserService.SERVICE_INTERFACE).setPackage(paquete), 0).firstOrNull()?.serviceInfo
            ?: return plan()
        var resuelto = false
        fun fallar() {
            if (resuelto) return
            resuelto = true
            plan()
        }
        navegador?.disconnect()
        navegador = MediaBrowser(c, ComponentName(servicio.packageName, servicio.name),
            object : MediaBrowser.ConnectionCallback() {
                override fun onConnected() {
                    val token = navegador?.sessionToken ?: return fallar()
                    if (resuelto) return
                    resuelto = true
                    pedir(MediaController(c, token), busqueda, plan, fin)
                }
                override fun onConnectionFailed() = fallar()
            }, null).also { it.connect() }
        principal.postDelayed({ fallar() }, 6000)
    }

    private fun porEnlace(c: Context, paquete: String, busqueda: String, fin: (Boolean, String) -> Unit) {
        kotlin.concurrent.thread {
            val hallada = runCatching { Buscador.buscar(busqueda) }
            principal.post {
                val cancion = hallada.getOrNull()
                if (cancion == null) {
                    fin(false, if (hallada.isFailure) "No pude buscar la canción. Revise su internet."
                        else "No encontré esa canción.")
                    return@post
                }
                enSegundoPlano(c, paquete, cancion) { sono ->
                    if (sono != null) fin(true, sono)
                    else abrirTapado(c, paquete, busqueda, cancion, fin)
                }
            }
        }
    }

    /** Pide la canción a la sesión de la app sin mostrarla. [listo] recibe null si no hizo caso. */
    private fun enSegundoPlano(c: Context, paquete: String, cancion: Cancion, listo: (String?) -> Unit) {
        val m = sesion(c, paquete) ?: return listo(null)
        if (cancion.titulo.isEmpty()) return listo(null)
        m.transportControls.playFromUri(enlace(cancion), Bundle())
        fun comprobar(quedan: Int) {
            principal.postDelayed({
                val suena = m.playbackState?.state == PlaybackState.STATE_PLAYING
                val autor = m.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
                when {
                    suena && titulo(m).equals(cancion.titulo, ignoreCase = true) -> listo("Suena: ${titulo(m)} · $autor")
                    quedan > 0 -> comprobar(quedan - 1)
                    else -> listo(null)
                }
            }, 500)
        }
        comprobar(4)
    }

    private fun enlace(cancion: Cancion) = Uri.parse("https://music.youtube.com/watch?v=${cancion.id}")

    /** La app tiene que abrirse para cargar el enlace: se hace detrás de un telón. */
    private fun abrirTapado(c: Context, paquete: String, busqueda: String, cancion: Cancion,
                            fin: (Boolean, String) -> Unit) {
        val antes = sesion(c, paquete)?.let { titulo(it) }.orEmpty()
        Telon.bajar(cancion.titulo.ifEmpty { busqueda })
        val intento = Intent(Intent.ACTION_VIEW, enlace(cancion)).setPackage(paquete)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        // Un instante para que el telón ya esté dibujado.
        principal.postDelayed({
            if (runCatching { c.startActivity(intento) }.isFailure) {
                Telon.subir()
                fin(false, "Su app de música no acepta enlaces de canciones.")
            } else esperarYVolver(c, paquete, busqueda, cancion.titulo, antes, fin)
        }, 200)
    }

    /**
     * Plan B para otras apps: se abre con la búsqueda y, en cuanto suena, se vuelve al inicio.
     */
    private fun abrirYVolver(c: Context, paquete: String, busqueda: String, fin: (Boolean, String) -> Unit) {
        val antes = sesion(c, paquete)?.let { titulo(it) }.orEmpty()
        val intento = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(paquete)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            .putExtra(android.app.SearchManager.QUERY, busqueda)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { c.startActivity(intento) }.isFailure)
            return fin(false, "Su app de música no acepta que le pidan canciones.")
        esperarYVolver(c, paquete, busqueda, "", antes, fin)
    }

    private fun esperarYVolver(c: Context, paquete: String, busqueda: String, esperado: String, antes: String,
                               fin: (Boolean, String) -> Unit) {
        fun avisar(t: String) = Toast.makeText(c, t, Toast.LENGTH_LONG).show()
        val palabras = busqueda.lowercase().split(" ").filter { it.length > 2 }
        fun comprobar(quedan: Int) {
            principal.postDelayed({
                val m = sesion(c, paquete)
                val ahora = m?.let { titulo(it) }.orEmpty()
                val autor = m?.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
                val suena = m?.playbackState?.state == PlaybackState.STATE_PLAYING
                val esLaPedida = esperado.isNotEmpty() && ahora.equals(esperado, ignoreCase = true)
                // Sin título esperado, vale cualquier coincidencia con lo dicho.
                val coincide = esperado.isEmpty() && palabras.any { "$ahora $autor".lowercase().contains(it) }
                when {
                    suena && ahora.isNotEmpty() && (esLaPedida || coincide || ahora != antes) -> principal.postDelayed({
                        val volvio = Barra.instancia?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) == true
                        if (!volvio) runCatching {
                            c.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                        // El telón se quita cuando el inicio ya está a la vista.
                        principal.postDelayed({ Telon.subir() }, 700)
                        avisar("Suena: $ahora · $autor")
                        fin(true, "Suena: $ahora · $autor")
                    }, 700)
                    quedan > 0 -> {
                        // Cargó la canción pero quedó en pausa.
                        if (esLaPedida && !suena && quedan <= 10) m?.transportControls?.play()
                        comprobar(quedan - 1)
                    }
                    // La app queda abierta para revisarla a mano.
                    else -> {
                        Telon.subir()
                        avisar("No empezó sola. Revise la app de música.")
                        fin(false, "No empezó sola. Revise la app de música.")
                    }
                }
            }, 1000)
        }
        comprobar(14)
    }

    private fun pedir(m: MediaController, busqueda: String, plan: () -> Unit, fin: (Boolean, String) -> Unit) {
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
                    else -> plan()
                }
            }, 1000)
        }
        comprobar(3)
    }
}
