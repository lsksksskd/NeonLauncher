package com.neon.launcher

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Bundle
import android.view.*
import android.widget.*
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs

private class Momento(val id: String, val saludo: String, val c1: Int, val c2: Int)
private class App(val nombre: String, val comp: ComponentName, val icono: android.graphics.drawable.Drawable)

class MainActivity : Activity() {
    private val manana = Momento("manana", "Buenos días", 0xFF00F0FF.toInt(), 0xFF3A6BFF.toInt())
    private val tarde = Momento("tarde", "Buenas tardes", 0xFFFF2BD6.toInt(), 0xFFFF8A00.toInt())
    private val noche = Momento("noche", "Buenas noches", 0xFF39FF14.toInt(), 0xFF8A5CFF.toInt())

    private var pagina = 0
    private var cajon = false
    private var bateria = 0
    private var x0 = 0f
    private var y0 = 0f

    private val receptor = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_BATTERY_CHANGED) {
                val nivel = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0)
                val max = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                val nuevo = nivel * 100 / max
                if (nuevo == bateria) return
                bateria = nuevo
            }
            if (!cajon) pintar()
        }
    }

    private fun momento(): Momento = when (LocalTime.now().hour) {
        in 5..11 -> manana
        in 12..18 -> tarde
        else -> noche
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(receptor, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        })
        pintar()
    }

    override fun onStop() {
        unregisterReceiver(receptor)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        cajon = false
        pagina = 0
        pintar()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        cajon = false
        pagina = 0
        pintar()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun texto(t: String, tam: Float, color: Int = Color.WHITE) = TextView(this).apply {
        text = t
        textSize = tam
        setTextColor(color)
        gravity = Gravity.CENTER
    }

    private fun boton(t: String, m: Momento, accion: () -> Unit) = texto(t, 15f).apply {
        background = GradientDrawable().apply {
            setColor(0xFF101018.toInt())
            cornerRadius = dp(18).toFloat()
            setStroke(dp(2), m.c2)
        }
        setPadding(dp(8), dp(22), dp(8), dp(22))
        setOnClickListener { accion() }
    }

    private fun celda() = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }

    private fun pintar() {
        val m = momento()
        val raiz = FrameLayout(this)
        raiz.addView(Rejilla(this, m.c1, m.c2), -1, -1)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(56), dp(20), dp(20))
        }
        raiz.addView(col, -1, -1)
        when {
            cajon -> pintarCajon(col, m)
            pagina == 1 -> pintarSistema(col, m)
            else -> pintarInicio(col, m)
        }
        setContentView(raiz)
    }

    private fun pintarInicio(col: LinearLayout, m: Momento) {
        col.addView(texto(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")), 72f, m.c1).apply {
            setShadowLayer(30f, 0f, 0f, m.c1)
        })
        col.addView(texto(m.saludo, 18f))
        col.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            progress = bateria
            progressTintList = android.content.res.ColorStateList.valueOf(m.c1)
        }, LinearLayout.LayoutParams(-1, dp(24)).apply { topMargin = dp(12) })
        col.addView(texto("Batería $bateria %", 13f))

        val prefs = getSharedPreferences("apps", MODE_PRIVATE)
        for (fila in 0..1) {
            val linea = LinearLayout(this)
            for (c in 0..1) {
                val clave = "${m.id}_${fila * 2 + c}"
                val comp = prefs.getString(clave, null)?.let { ComponentName.unflattenFromString(it) }
                val nombre = comp?.let {
                    runCatching { packageManager.getActivityInfo(it, 0).loadLabel(packageManager).toString() }.getOrNull()
                }
                val b = boton(nombre ?: "+ Elegir", m) {
                    if (comp == null || nombre == null) elegir(clave) else abrir(comp)
                }
                b.setOnLongClickListener { elegir(clave); true }
                ObjectAnimator.ofFloat(b, View.ALPHA, 1f, 0.7f).apply {
                    duration = 1300
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    start()
                }
                linea.addView(b, celda())
            }
            col.addView(linea)
        }
    }

    private fun pintarSistema(col: LinearLayout, m: Momento) {
        col.addView(texto("Música", 28f, m.c1))
        val linea = LinearLayout(this)
        linea.addView(boton("⏮", m) { tecla(KeyEvent.KEYCODE_MEDIA_PREVIOUS) }, celda())
        linea.addView(boton("⏯", m) { tecla(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }, celda())
        linea.addView(boton("⏭", m) { tecla(KeyEvent.KEYCODE_MEDIA_NEXT) }, celda())
        col.addView(linea)
    }

    private fun tecla(codigo: Int) {
        val audio = getSystemService(AudioManager::class.java)
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, codigo))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, codigo))
    }

    private fun apps(): List<App> {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(i, 0)
            .map {
                App(it.loadLabel(packageManager).toString(),
                    ComponentName(it.activityInfo.packageName, it.activityInfo.name),
                    it.loadIcon(packageManager))
            }
            .sortedBy { it.nombre.lowercase() }
    }

    private fun pintarCajon(col: LinearLayout, m: Momento) {
        col.addView(texto("Apps", 24f, m.c1))
        val lista = apps()
        val rejilla = GridView(this).apply { numColumns = 4; verticalSpacing = dp(18) }
        rejilla.adapter = object : BaseAdapter() {
            override fun getCount() = lista.size
            override fun getItem(p: Int) = lista[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, v: View?, parent: ViewGroup): View =
                texto(lista[p].nombre, 12f).apply {
                    maxLines = 1
                    val icono = lista[p].icono.constantState?.newDrawable() ?: lista[p].icono
                    icono.setBounds(0, 0, dp(48), dp(48))
                    setCompoundDrawables(null, icono, null, null)
                }
        }
        rejilla.setOnItemClickListener { _, _, p, _ -> abrir(lista[p].comp) }
        col.addView(rejilla, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun elegir(clave: String) {
        val lista = apps()
        AlertDialog.Builder(this)
            .setTitle("Elige una app")
            .setItems(lista.map { it.nombre }.toTypedArray()) { _, n ->
                getSharedPreferences("apps", MODE_PRIVATE).edit()
                    .putString(clave, lista[n].comp.flattenToString()).apply()
                pintar()
            }
            .show()
    }

    private fun abrir(comp: ComponentName) {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(comp).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(i) }
            .onFailure { Toast.makeText(this, "No se pudo abrir", Toast.LENGTH_SHORT).show() }
    }

    // Deslizar: arriba abre el cajón, abajo lo cierra, a los lados cambia de página.
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_DOWN) { x0 = e.x; y0 = e.y }
        if (e.action == MotionEvent.ACTION_UP && !cajon) {
            val dx = e.x - x0
            val dy = e.y - y0
            val min = dp(70)
            var cambio = true
            when {
                abs(dx) > min && abs(dx) > abs(dy) -> pagina = if (dx < 0) 1 else 0
                dy < -min -> cajon = true
                else -> cambio = false
            }
            if (cambio) {
                val cancelar = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancelar)
                cancelar.recycle()
                pintar()
                return true
            }
        }
        return super.dispatchTouchEvent(e)
    }
}

private class Rejilla(c: Context, private val c1: Int, private val c2: Int) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(g: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val horizonte = h * 0.72f
        p.strokeWidth = 3f
        p.color = c2
        p.alpha = 110
        var y = horizonte
        var paso = 18f
        while (y < h) { g.drawLine(0f, y, w, y, p); y += paso; paso *= 1.28f }
        for (i in -9..9) g.drawLine(w / 2 + i * 40, horizonte, w / 2 + i * 260, h, p)
        p.color = c1
        p.strokeWidth = 6f
        g.drawLine(0f, horizonte, w, horizonte, p)
    }
}
