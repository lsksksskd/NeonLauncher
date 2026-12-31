package com.neon.launcher

import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.abs

/** Una línea de letra y el milisegundo en que empieza. */
class Linea(val ms: Long, val texto: String)

/** Letras sincronizadas desde lrclib.net (solo se envían título y artista). */
object Letras {
    private val hilo = Executors.newSingleThreadExecutor()
    private val principal = Handler(Looper.getMainLooper())
    private val guardadas = HashMap<String, List<Linea>>()
    private val pendientes = HashSet<String>()

    fun clave(titulo: String, artista: String) = "$titulo|$artista"

    /** null mientras se busca o si falló la conexión; lista vacía si no hay letra sincronizada. */
    fun obtener(titulo: String, artista: String, duracionMs: Long, listo: () -> Unit): List<Linea>? {
        val k = clave(titulo, artista)
        guardadas[k]?.let { return it }
        if (!pendientes.add(k)) return null
        hilo.execute {
            val resultado = runCatching {
                val limpio = titulo.replace(Regex("""\s*[(\[].*?[)\]]"""), "").trim().ifEmpty { titulo }
                val principalArtista = artista.split(",", "&", " • ", " - Topic").first().trim()
                buscar(limpio, principalArtista, duracionMs / 1000)
            }.getOrNull()
            principal.post {
                // Un fallo de red no se guarda ni se repite en bucle: se reintenta pasado un rato.
                if (resultado != null) { guardadas[k] = resultado; pendientes.remove(k); listo() }
                else principal.postDelayed({ pendientes.remove(k) }, 30000)
            }
        }
        return null
    }

    private fun buscar(titulo: String, artista: String, segundos: Long): List<Linea> {
        val url = Uri.parse("https://lrclib.net/api/search").buildUpon()
            .appendQueryParameter("track_name", titulo)
            .appendQueryParameter("artist_name", artista).build().toString()
        val conexion = URL(url).openConnection() as HttpURLConnection
        conexion.connectTimeout = 8000
        conexion.readTimeout = 8000
        conexion.setRequestProperty("User-Agent", "NeonLauncher/2.0 (https://github.com/lsksksskd/NeonLauncher)")
        try {
            val datos = JSONArray(conexion.inputStream.bufferedReader().use { it.readText() })
            // La versión con duración más parecida es la que mejor sincroniza.
            val mejor = (0 until datos.length()).map { datos.getJSONObject(it) }
                .filter { !it.isNull("syncedLyrics") && it.optString("syncedLyrics").isNotBlank() }
                .minByOrNull { abs(it.optDouble("duration", 0.0) - segundos) }
                ?: return emptyList()
            if (segundos > 0 && abs(mejor.optDouble("duration", 0.0) - segundos) > 10) return emptyList()
            return leer(mejor.getString("syncedLyrics"))
        } finally {
            conexion.disconnect()
        }
    }

    private fun leer(lrc: String): List<Linea> {
        val marca = Regex("""\[(\d+):(\d+(?:\.\d+)?)]""")
        return lrc.lines().flatMap { fila ->
            val texto = fila.replace(marca, "").trim()
            marca.findAll(fila).map {
                Linea(it.groupValues[1].toLong() * 60000 + (it.groupValues[2].toDouble() * 1000).toLong(), texto)
            }.toList()
        }.sortedBy { it.ms }
    }
}
