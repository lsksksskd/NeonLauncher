package com.neon.launcher

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class Cancion(val id: String, val titulo: String)

/** Busca el identificador de una canción en YouTube Music, sin claves ni cuentas. Usar fuera del hilo principal. */
object Buscador {
    // Filtro "solo canciones" de YouTube Music.
    private const val CANCIONES = "EgWKAQIIAWoKEAkQBRAKEAMQBA=="
    private const val NAVEGADOR = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/120.0 Safari/537.36"

    /** La primera coincidencia, o null si no hay. Lanza excepción si no hay conexión. */
    fun buscar(texto: String): Cancion? {
        var fallo: Throwable? = null
        for (intento in listOf({ enMusic(texto, CANCIONES) }, { enMusic(texto, null) }, { enYouTube(texto) })) {
            runCatching(intento).onSuccess { if (it != null) return it }.onFailure { fallo = it }
        }
        fallo?.let { throw it }
        return null
    }

    private fun enMusic(texto: String, filtro: String?): Cancion? {
        val cuerpo = JSONObject()
            .put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB_REMIX")
                .put("clientVersion", "1.20250101.01.00").put("hl", "es").put("gl", "BO")))
            .put("query", texto)
        if (filtro != null) cuerpo.put("params", filtro)
        val con = URL("https://music.youtube.com/youtubei/v1/search?prettyPrint=false").openConnection() as HttpURLConnection
        con.connectTimeout = 7000
        con.readTimeout = 7000
        con.doOutput = true
        con.setRequestProperty("Content-Type", "application/json")
        con.setRequestProperty("Origin", "https://music.youtube.com")
        con.setRequestProperty("User-Agent", NAVEGADOR)
        try {
            con.outputStream.use { it.write(cuerpo.toString().toByteArray()) }
            check(con.responseCode == 200) { "HTTP ${con.responseCode}" }
            return primera(JSONObject(con.inputStream.bufferedReader().readText()))
        } finally {
            con.disconnect()
        }
    }

    /** Recorre la respuesta hasta la primera fila que se pueda reproducir. */
    private fun primera(nodo: Any?): Cancion? {
        when (nodo) {
            is JSONObject -> {
                nodo.optJSONObject("musicResponsiveListItemRenderer")?.let { fila ->
                    val id = fila.optJSONObject("playlistItemData")?.optString("videoId").orEmpty()
                    val titulo = fila.optJSONArray("flexColumns")?.optJSONObject(0)
                        ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")
                        ?.optJSONArray("runs")?.optJSONObject(0)?.optString("text").orEmpty()
                    if (id.isNotEmpty()) return Cancion(id, titulo)
                }
                for (clave in nodo.keys()) primera(nodo.opt(clave))?.let { return it }
            }
            is JSONArray -> for (i in 0 until nodo.length()) primera(nodo.opt(i))?.let { return it }
        }
        return null
    }

    /** Respaldo: la página de resultados de YouTube. */
    private fun enYouTube(texto: String): Cancion? {
        val con = URL("https://www.youtube.com/results?search_query=" + Uri.encode(texto)).openConnection() as HttpURLConnection
        con.connectTimeout = 7000
        con.readTimeout = 7000
        con.setRequestProperty("User-Agent", NAVEGADOR)
        con.setRequestProperty("Cookie", "SOCS=CAI")
        try {
            check(con.responseCode == 200) { "HTTP ${con.responseCode}" }
            val pagina = con.inputStream.bufferedReader().readText()
            val id = Regex("\"videoRenderer\":\\{\"videoId\":\"([\\w-]{11})\"").find(pagina) ?: return null
            return Cancion(id.groupValues[1], "")
        } finally {
            con.disconnect()
        }
    }
}
