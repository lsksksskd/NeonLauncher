package com.neon.launcher

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import kotlin.concurrent.thread

/** Pantalla del lector: elegir libro, ver lo que se lee y controlar. */
class Lectura : Activity() {
    private lateinit var titulo: TextView
    private lateinit var texto: TextView
    private lateinit var progreso: TextView
    private lateinit var barra: SeekBar
    private lateinit var play: TextView
    private lateinit var rapidez: TextView
    private var importando = false

    private val ajustes by lazy { getSharedPreferences("lector", MODE_PRIVATE) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun letras(t: String, tam: Float, color: Int = Color.WHITE) = TextView(this).apply {
        text = t
        textSize = tam
        setTextColor(color)
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }

    private fun boton(t: String, tam: Float, accion: () -> Unit) = letras(t, tam, 0xFF00F0FF.toInt()).apply {
        background = GradientDrawable().apply {
            setColor(0xFF100C24.toInt())
            cornerRadius = dp(24).toFloat()
            setStroke(dp(1), 0xFF00F0FF.toInt())
        }
        setPadding(dp(8), dp(14), dp(8), dp(14))
        setOnClickListener { accion() }
    }

    private fun fila(vararg vistas: TextView) = LinearLayout(this).apply {
        vistas.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(4), dp(8), dp(4), 0) }) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pantalla = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF060312.toInt())
            setPadding(dp(16), dp(44), dp(16), dp(20))
        }
        titulo = letras("", 18f, 0xFF00F0FF.toInt())
        pantalla.addView(titulo)
        texto = letras("", 21f)
        texto.setLineSpacing(0f, 1.25f)
        pantalla.addView(ScrollView(this).apply { addView(texto) }, LinearLayout.LayoutParams(-1, 0, 1f))
        progreso = letras("", 13f, 0xFF9999AA.toInt())
        pantalla.addView(progreso)
        barra = SeekBar(this)
        barra.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, v: Int, u: Boolean) {}
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar) = saltarA(s.progress)
        })
        pantalla.addView(barra, LinearLayout.LayoutParams(-1, dp(40)))
        play = boton("▶︎", 26f) { alternar() }
        pantalla.addView(fila(boton("⏮︎", 26f) { saltarA(posicion() - 1) }, play,
            boton("⏭︎", 26f) { saltarA(posicion() + 1) }))
        rapidez = boton("", 14f) {
            val pasos = listOf(0.8f, 1f, 1.2f, 1.4f, 1.7f)
            val actual = ajustes.getFloat("_velocidad", 1f)
            ajustes.edit().putFloat("_velocidad", pasos.firstOrNull { it > actual + 0.01f } ?: pasos.first()).apply()
            Lector.servicio?.releer()
            pintar()
        }
        pantalla.addView(fila(rapidez, boton("📚 Mis libros", 14f) { elegir() }))
        pantalla.addView(fila(boton("➕ Agregar PDF o TXT", 14f) { agregar() }, boton("🗑 Borrar", 14f) { borrar() }))
        setContentView(pantalla)
        if (intent.getBooleanExtra("seguir", false)) actual()?.let { leer(it) }
    }

    override fun onResume() {
        super.onResume()
        Lector.alCambiar = { runOnUiThread { pintar() } }
        pintar()
    }

    override fun onPause() {
        super.onPause()
        Lector.alCambiar = null
    }

    private fun actual(): String? = Lector.servicio?.nombre?.ifEmpty { null }
        ?: ajustes.getString("_ultimo", null)?.takeIf { Libros.archivo(this, it).exists() }

    private var guardado: Pair<String, List<String>>? = null

    /** Los trozos del libro elegido, aunque todavía no se esté leyendo. */
    private fun trozos(libro: String): List<String> {
        Lector.servicio?.let { if (it.nombre == libro) return it.trozos }
        guardado?.let { if (it.first == libro) return it.second }
        val t = Libros.trozos(Libros.archivo(this, libro).readText())
        guardado = libro to t
        return t
    }

    private fun posicion(): Int {
        val libro = actual() ?: return 0
        val s = Lector.servicio
        return if (s != null && s.nombre == libro) s.indice else ajustes.getInt(libro, 0)
    }

    private fun saltarA(destino: Int) {
        val libro = actual() ?: return
        val total = trozos(libro).size
        if (total == 0) return
        val s = Lector.servicio
        if (s != null && s.nombre == libro) s.ir(destino)
        else ajustes.edit().putInt(libro, destino.coerceIn(0, total - 1)).remove("$libro@").apply()
        pintar()
    }

    private fun leer(libro: String) {
        ajustes.edit().putString("_ultimo", libro).apply()
        startForegroundService(Intent(this, Lector::class.java).putExtra("libro", libro))
    }

    private fun alternar() {
        val libro = actual() ?: return elegir()
        val s = Lector.servicio
        if (s != null && s.nombre == libro) { if (s.sonando) s.pausar() else s.seguir() }
        else leer(libro)
    }

    private fun pintar() {
        if (importando) return
        val libro = actual()
        rapidez.text = "Velocidad ${ajustes.getFloat("_velocidad", 1f)}×"
        play.text = if (Lector.servicio?.sonando == true) "⏸︎" else "▶︎"
        if (libro == null) {
            titulo.text = "📖 Lector"
            texto.text = "Agregue una novela o un cuento en PDF o TXT."
            progreso.text = ""
            barra.max = 0
            return
        }
        val t = trozos(libro)
        val i = posicion().coerceIn(0, maxOf(0, t.size - 1))
        titulo.text = libro
        texto.text = t.getOrNull(i) ?: ""
        progreso.text = "Parte ${i + 1} de ${t.size} · ${(i + 1) * 100 / maxOf(1, t.size)} %"
        barra.max = maxOf(0, t.size - 1)
        barra.progress = i
    }

    private fun elegir() {
        val libros = Libros.lista(this).map { it.nameWithoutExtension }
        if (libros.isEmpty()) return agregar()
        AlertDialog.Builder(this).setTitle("Mis libros")
            .setItems(libros.toTypedArray()) { _, i ->
                leer(libros[i])
                texto.postDelayed({ pintar() }, 300)
            }.show()
    }

    private fun borrar() {
        val libro = actual() ?: return
        AlertDialog.Builder(this).setMessage("¿Borrar \"$libro\" del lector?")
            .setPositiveButton("Borrar") { _, _ ->
                stopService(Intent(this, Lector::class.java))
                Lector.servicio = null
                Libros.archivo(this, libro).delete()
                ajustes.edit().remove(libro).remove("$libro@").remove("_ultimo").apply()
                pintar()
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun agregar() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/pdf", "text/*")), 3)
    }

    override fun onActivityResult(codigo: Int, resultado: Int, datos: Intent?) {
        val uri = datos?.data
        if (codigo != 3 || resultado != RESULT_OK || uri == null) return
        importando = true
        texto.text = "Preparando el libro…"
        thread {
            val hecho = runCatching { Libros.importar(applicationContext, uri) { a -> runOnUiThread { texto.text = a } } }
            runOnUiThread {
                importando = false
                if (isDestroyed) return@runOnUiThread
                hecho.onSuccess {
                    // Un libro con el mismo nombre reemplaza al anterior.
                    stopService(Intent(this, Lector::class.java))
                    Lector.servicio = null
                    guardado = null
                    ajustes.edit().putString("_ultimo", it).remove(it).remove("$it@").apply()
                    pintar()
                }.onFailure { texto.text = "No pude abrirlo. ${it.message.orEmpty()}" }
            }
        }
    }
}
