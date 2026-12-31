package com.neon.launcher

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Fuegos artificiales durante unos segundos; no intercepta toques y se quita solo. */
class Fuegos(c: Context, private val duracion: Long = 7000) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val inicio = SystemClock.uptimeMillis()
    private val colores = intArrayOf(0xFF00F0FF.toInt(), 0xFFFF2BD6.toInt(), 0xFF39FF14.toInt(), 0xFFFFD54A.toInt())

    override fun onDraw(g: Canvas) {
        val t = SystemClock.uptimeMillis() - inicio
        val d = resources.displayMetrics.density
        // Un cohete cada 450 ms; cada explosión dura 1,4 s.
        for (n in 0 until ((duracion - 1400) / 450).toInt()) {
            val edad = (t - n * 450) / 1400f
            if (edad < 0f || edad > 1f) continue
            val r = Random(n + inicio)
            val x = width * (0.15f + r.nextFloat() * 0.7f)
            val y = height * (0.1f + r.nextFloat() * 0.4f)
            val radio = d * (70 + r.nextInt(70))
            p.color = colores[r.nextInt(colores.size)]
            p.alpha = (255 * (1f - edad)).toInt()
            val avance = 1f - (1f - edad) * (1f - edad)
            for (i in 0 until 36) {
                val a = i * (Math.PI / 18)
                val largo = radio * avance * (if (i % 2 == 0) 1f else 0.65f)
                g.drawCircle(x + (cos(a) * largo).toFloat(), y + (sin(a) * largo).toFloat() + edad * edad * 40 * d,
                    d * 2.5f * (1f - edad * 0.5f), p)
            }
        }
        if (t < duracion) postInvalidateOnAnimation()
        else post { (parent as? android.view.ViewGroup)?.removeView(this) }
    }
}

/** Barritas que bailan mientras suena música (decorativas, no usan el micrófono). */
class Ecualizador(c: Context, color: Int) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    var activo = false
        set(v) { field = v; invalidate() }

    override fun onDraw(g: Canvas) {
        val t = SystemClock.uptimeMillis() / 1000f
        val ancho = width / 7f
        for (i in 0..3) {
            val alto = if (activo) 0.25f + 0.75f * abs(sin(t * (3.1f + i * 1.3f) + i)) else 0.15f
            val x = i * ancho * 2
            g.drawRoundRect(x, height * (1f - alto), x + ancho, height.toFloat(), ancho / 2, ancho / 2, p)
        }
        if (activo) postInvalidateDelayed(50)
    }
}
