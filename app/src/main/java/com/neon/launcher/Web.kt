package com.neon.launcher

import android.content.Context
import android.net.Uri
import android.text.Html
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.util.Locale

/**
 * Lo encontrado en internet. Si [directo] es true, [texto] ya es la respuesta;
 * si no, es material para que el modelo redacte, y [respaldo] sirve cuando no hay modelo.
 */
class Hallazgo(val texto: String, val directo: Boolean, val fuentes: List<String>, val respaldo: String = "")

/** Búsqueda en fuentes abiertas, sin claves ni cuentas. Solo se usa con el modo online encendido. */
object Web {
    private fun limpio(t: String) = Normalizer.normalize(t.lowercase(Locale("es")), Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "").replace(Regex("[¿?¡!]"), "").trim().removePrefix("jarvis").trim(' ', ',')

    private val clima = Regex("\\bclima\\b|temperatura|va a llover|llovera|que tiempo hace|pronostico")
    private val noticias = Regex("noticias|titulares")
    private val dolar = Regex("\\bdolar|tipo de cambio")
    private val buscar = Regex("^(busca|buscame|investiga|googlea)\\b")
    private val ciudad = Regex("^mi ciudad es (.+)")

    /** Temas que van a internet aunque se parezcan a una orden. */
    fun esTema(orden: String): Boolean {
        val t = limpio(orden)
        return listOf(clima, noticias, dolar, buscar, ciudad).any { it.containsMatchIn(t) }
    }

    /** Se llama fuera del hilo principal. */
    fun resolver(c: Context, orden: String): Hallazgo {
        val t = limpio(orden)
        val ajustes = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        ciudad.find(t)?.let {
            ajustes.edit().putString("ciudad", it.groupValues[1]).apply()
            return Hallazgo("Anotado: su ciudad es ${it.groupValues[1]}.", true, emptyList())
        }
        return runCatching {
            when {
                clima.containsMatchIn(t) -> tiempo(t, ajustes.getString("ciudad", null))
                dolar.containsMatchIn(t) -> cambio()
                noticias.containsMatchIn(t) -> titulares(t)
                else -> general(orden.replace(Regex("(?i)^\\s*(jarvis,?\\s*)?(busca|búscame|investiga|googlea)\\s+"), ""))
            }
        }.getOrElse { Hallazgo("No pude conectarme. Revise su internet.", true, emptyList()) }
    }

    private fun bajar(direccion: String, tope: Int = 500_000): String {
        val con = URL(direccion).openConnection() as HttpURLConnection
        con.connectTimeout = 7000
        con.readTimeout = 7000
        con.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) NeonLauncher/2.0")
        con.setRequestProperty("Accept-Language", "es")
        try {
            check(con.responseCode == 200) { "HTTP ${con.responseCode}" }
            val juego = Regex("charset=([\\w-]+)").find(con.contentType.orEmpty())?.groupValues?.get(1)
            return con.inputStream.bufferedReader(charset(juego ?: "UTF-8")).use { r ->
                val bloque = CharArray(8192)
                val s = StringBuilder()
                while (s.length < tope) {
                    val n = r.read(bloque)
                    if (n < 0) break
                    s.append(bloque, 0, n)
                }
                s.toString()
            }
        } finally {
            con.disconnect()
        }
    }

    private fun sinEtiquetas(h: String) = Html.fromHtml(h, Html.FROM_HTML_MODE_LEGACY).toString()
        .replace('\uFFFC', ' ').replace(Regex("\\s+"), " ").trim()

    private fun tiempo(t: String, guardada: String?): Hallazgo {
        val pedida = Regex("\\ben ([a-z .]+?)(?: hoy| manana| ahora)?$").find(t)?.groupValues?.get(1)
        val lugar = pedida ?: guardada ?: return Hallazgo(
            "¿De qué ciudad? Diga: mi ciudad es Santa Cruz, o clima en La Paz.", true, emptyList())
        val g = JSONObject(bajar("https://geocoding-api.open-meteo.com/v1/search?count=1&language=es&name=" + Uri.encode(lugar)))
            .optJSONArray("results")?.optJSONObject(0)
            ?: return Hallazgo("No encontré la ciudad $lugar.", true, emptyList())
        val d = JSONObject(bajar("https://api.open-meteo.com/v1/forecast?latitude=${g.getDouble("latitude")}" +
            "&longitude=${g.getDouble("longitude")}&timezone=auto&forecast_days=2" +
            "&current=temperature_2m,relative_humidity_2m,weather_code" +
            "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max"))
        val ahora = d.getJSONObject("current")
        val dia = d.getJSONObject("daily")
        val i = if (t.contains("manana")) 1 else 0
        val cielo = when (ahora.getInt("weather_code")) {
            0 -> "despejado"
            1, 2 -> "parcialmente nublado"
            3 -> "nublado"
            45, 48 -> "con niebla"
            in 51..67, in 80..82 -> "lluvioso"
            in 71..77, 85, 86 -> "con nieve"
            else -> "con tormenta"
        }
        val rango = "mínima de ${dia.getJSONArray("temperature_2m_min").getDouble(i).toInt()} y máxima de " +
            "${dia.getJSONArray("temperature_2m_max").getDouble(i).toInt()} grados, con " +
            "${dia.getJSONArray("precipitation_probability_max").optInt(i)} por ciento de probabilidad de lluvia"
        val nombre = g.getString("name")
        val texto = if (i == 1) "Mañana en $nombre: $rango."
            else "En $nombre ahora hay ${ahora.getDouble("temperature_2m").toInt()} grados y está $cielo. Hoy: $rango."
        return Hallazgo(texto, true, listOf("open-meteo.com"))
    }

    private fun cambio(): Hallazgo {
        fun cotizacion(casa: String, nombre: String) = runCatching {
            val j = JSONObject(bajar("https://bo.dolarapi.com/v1/dolares/$casa"))
            "$nombre: compra ${j.getDouble("compra")} y venta ${j.getDouble("venta")} bolivianos " +
                "(actualizado ${j.optString("fechaActualizacion").take(10)})."
        }.getOrNull()
        val lineas = listOfNotNull(cotizacion("oficial", "Oficial"), cotizacion("binance", "Paralelo en Binance"))
        check(lineas.isNotEmpty())
        return Hallazgo(lineas.joinToString(" "), true, listOf("bo.dolarapi.com"))
    }

    private fun titulares(t: String): Hallazgo {
        val tema = t.replace(Regex(".*(noticias|titulares)"), "").trim()
            .removePrefix("de hoy").trim().removePrefix("sobre ").removePrefix("de ").removePrefix("del ").trim()
        val base = "https://news.google.com/rss"
        val pais = "hl=es-419&gl=BO&ceid=BO:es-419"
        val xml = bajar(if (tema.isEmpty() || tema == "hoy") "$base?$pais" else "$base/search?q=${Uri.encode(tema)}&$pais")
        val lista = Regex("<item>.*?<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL).findAll(xml)
            .map { sinEtiquetas(it.groupValues[1]) }.take(5).toList()
        check(lista.isNotEmpty())
        return Hallazgo("Titulares. " + lista.joinToString(". "), true, listOf("Google Noticias"))
    }

    private class Resultado(val titulo: String, val url: String, val resumen: String)

    private fun duckduckgo(q: String): List<Resultado> = runCatching {
        val h = bajar("https://html.duckduckgo.com/html/?kl=xl-es&q=" + Uri.encode(q))
        val enlaces = Regex("class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
            .findAll(h).toList()
        enlaces.mapIndexedNotNull { i, m ->
            val bruto = m.groupValues[1].replace("&amp;", "&")
            val url = Uri.parse(if (bruto.startsWith("//")) "https:$bruto" else bruto)
                .let { it.getQueryParameter("uddg") ?: it.toString() }
            // Los anuncios pasan por un redireccionador del propio buscador.
            if ("duckduckgo.com/y.js" in url) return@mapIndexedNotNull null
            val resto = h.substring(m.range.last, enlaces.getOrNull(i + 1)?.range?.first ?: h.length)
            val resumen = Regex("class=\"result__snippet\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
                .find(resto)?.groupValues?.get(1).orEmpty()
            Resultado(sinEtiquetas(m.groupValues[2]), url, sinEtiquetas(resumen))
        }.take(5)
    }.getOrDefault(emptyList())

    private fun wikipedia(q: String): List<Resultado> = runCatching {
        val paginas = JSONObject(bajar("https://es.wikipedia.org/w/api.php?action=query&format=json&generator=search" +
            "&gsrlimit=2&prop=extracts&exintro=1&explaintext=1&gsrsearch=" + Uri.encode(q)))
            .getJSONObject("query").getJSONObject("pages")
        paginas.keys().asSequence().map { paginas.getJSONObject(it) }.sortedBy { it.optInt("index") }.map {
            val titulo = it.getString("title")
            Resultado(titulo, "https://es.wikipedia.org/wiki/" + Uri.encode(titulo), it.optString("extract").take(700))
        }.toList()
    }.getOrDefault(emptyList())

    /** Los párrafos de la página que más palabras de la pregunta contienen. */
    private fun leer(url: String, q: String): String = runCatching {
        val h = bajar(url).replace(Regex("(?is)<(script|style|nav|footer|header|aside)\\b.*?</\\1>"), " ")
        val claves = limpio(q).split(Regex("\\W+")).filter { it.length > 3 }.toSet()
        Regex("(?is)<p\\b[^>]*>(.*?)</p>").findAll(h).map { sinEtiquetas(it.groupValues[1]) }
            .filter { it.length > 60 }
            .mapIndexed { i, p -> Triple(i, p, claves.count { limpio(p).contains(it) }) }
            .toList().sortedByDescending { it.third }.take(4).sortedBy { it.first }
            .joinToString(" ") { it.second }.take(1100)
    }.getOrDefault("")

    private fun general(q: String): Hallazgo {
        val web = duckduckgo(q)
        val enciclopedia = wikipedia(q)
        if (web.isEmpty() && enciclopedia.isEmpty())
            return Hallazgo("No encontré resultados. Pruebe con otras palabras.", true, emptyList())
        val material = StringBuilder()
        web.take(2).forEach { r -> material.append("• ${r.titulo}: ${leer(r.url, q).ifEmpty { r.resumen }}\n") }
        web.drop(2).forEach { r -> material.append("• ${r.titulo}: ${r.resumen}\n") }
        enciclopedia.firstOrNull()?.let { material.append("• Wikipedia, ${it.titulo}: ${it.resumen}\n") }
        val usadas = (web.take(2) + enciclopedia.take(1)).mapNotNull { Uri.parse(it.url).host?.removePrefix("www.") }
        val primero = web.firstOrNull() ?: enciclopedia.first()
        return Hallazgo(material.toString().take(4000), false, usadas.distinct(), "${primero.titulo}. ${primero.resumen}")
    }
}
