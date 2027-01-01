package com.neon.launcher

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** Los libros guardados: de cada PDF o TXT queda una copia en texto dentro de la app. */
object Libros {
    private fun carpeta(c: Context) = File(c.filesDir, "libros").apply { mkdirs() }
    fun lista(c: Context): List<File> = carpeta(c).listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
    fun archivo(c: Context, nombre: String) = File(carpeta(c), "$nombre.txt")

    private fun nombreDe(c: Context, uri: Uri): String {
        val n = runCatching {
            c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: "Libro"
        return n.substringBeforeLast('.').replace('/', ' ').take(80).ifBlank { "Libro" }
    }

    /** Devuelve el nombre del libro guardado. Se llama fuera del hilo principal. */
    fun importar(c: Context, uri: Uri, avance: (String) -> Unit): String {
        val entrada = { c.contentResolver.openInputStream(uri) ?: error("No se pudo abrir el archivo") }
        val inicio = ByteArray(4)
        entrada().use { it.read(inicio) }
        val texto = if (String(inicio) == "%PDF") {
            PDFBoxResourceLoader.init(c.applicationContext)
            entrada().use { flujo ->
                PDDocument.load(flujo, MemoryUsageSetting.setupTempFileOnly()).use { pdf ->
                    val lector = PDFTextStripper()
                    val paginas = pdf.numberOfPages
                    sinPies((1..paginas).map { p ->
                        lector.startPage = p
                        lector.endPage = p
                        if (p % 10 == 0) avance("Leyendo PDF… página $p de $paginas")
                        lector.getText(pdf)
                    })
                }
            }
        } else entrada().use { decodificar(it.readBytes()) }
        val limpio = ordenar(texto)
        check(limpio.count { it.isLetter() } > 20) { "No hay texto. Si es un PDF escaneado (fotos), no puedo leerlo." }
        val nombre = nombreDe(c, uri)
        archivo(c, nombre).writeText(limpio)
        return nombre
    }

    // Enlaces (con el número de página que suele ir delante) y rayas de separación.
    private val enlaces = Regex("(?:\\b\\d{1,4}\\s+)?(?:(?:https?://|www\\.)\\s*\\S+)|_{3,}", RegexOption.IGNORE_CASE)
    private val soloNumero = Regex("[-–— ]*\\d{1,4}[-–— ]*")

    /** Quita de cada página los números sueltos, los enlaces y lo que se repite arriba o abajo. */
    private fun sinPies(paginas: List<String>): String {
        val lineas = paginas.map { p -> p.replace("\r", "").split("\n") }
        fun forma(l: String) = l.trim().replace(Regex("\\d+"), "#")
        fun bordes(p: List<String>) = p.filter { it.isNotBlank() }.let { it.take(3) + it.takeLast(3) }
        val veces = lineas.flatMap { p -> bordes(p).map { forma(it) }.distinct() }.groupingBy { it }.eachCount()
        val minimo = maxOf(4, paginas.size * 2 / 5)
        return lineas.joinToString("\n") { p ->
            val orilla = bordes(p).filter { (veces[forma(it)] ?: 0) >= minimo }.toSet()
            p.filter { it !in orilla && !soloNumero.matches(it.trim()) }
                .map { it.replace(enlaces, "") }
                .filter { it.isNotBlank() }
                .joinToString("\n")
        }
    }

    private fun decodificar(datos: ByteArray): String = runCatching {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(datos)).toString()
    }.getOrElse { String(datos, Charset.forName("windows-1252")) }.removePrefix("\uFEFF")

    /** Une las líneas cortadas a mitad de frase para que la voz no haga pausas raras. */
    private fun ordenar(t: String) = t.replace("\r", "")
        .replace(Regex("-\n(?=\\p{Ll})"), "")
        .replace(Regex("(?<![.!?:…\"”»\n])\n(?!\n)"), " ")

    /** Parte el libro en trozos de pocas frases. */
    fun trozos(texto: String): List<String> {
        val salida = mutableListOf<String>()
        texto.split(Regex("\n+")).forEach { parrafo ->
            val actual = StringBuilder()
            fun cerrar() {
                if (actual.any { it.isLetterOrDigit() }) salida.add(actual.toString().trim())
                actual.clear()
            }
            parrafo.split(Regex("(?<=[.!?…])\\s+")).forEach { frase ->
                if (actual.length + frase.length > 350) cerrar()
                if (frase.length > 350) {
                    frase.split(Regex("\\s+")).forEach { palabra ->
                        if (actual.length + palabra.length > 350) cerrar()
                        actual.append(palabra.take(350)).append(' ')
                    }
                } else actual.append(frase).append(' ')
            }
            cerrar()
        }
        return salida.map { it.replace(enlaces, "").replace(Regex(" {2,}"), " ").trim().ifEmpty { "…" } }
    }
}
