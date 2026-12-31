package com.neon.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.random.Random

/** Fondo synthwave: cielo, estrellas, sol a rayas y rejilla en movimiento. */
class Fondo(c: Context, private val c1: Int, private val c2: Int) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cielo = Paint()
    private val sol = Paint(Paint.ANTI_ALIAS_FLAG)
    private val halo = Paint()
    private val estrellas = Random(7).let { r -> List(70) { Triple(r.nextFloat(), r.nextFloat() * 0.6f, r.nextFloat()) } }
    private var fase = 0f
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2400
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { fase = it.animatedValue as Float; invalidate() }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }
    override fun onWindowVisibilityChanged(v: Int) {
        super.onWindowVisibilityChanged(v)
        if (v == VISIBLE) anim.resume() else anim.pause()
    }

    private fun alfa(color: Int, a: Int) = (color and 0x00FFFFFF) or (a shl 24)

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val hz = h * 0.74f
        cielo.shader = LinearGradient(0f, 0f, 0f, hz,
            intArrayOf(0xFF03010A.toInt(), 0xFF0B0620.toInt(), alfa(c2, 255).dim(0.28f)),
            floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        sol.shader = LinearGradient(0f, hz - w * 0.34f, 0f, hz, c1, c2, Shader.TileMode.CLAMP)
        halo.shader = RadialGradient(w / 2f, hz, w * 0.75f, alfa(c2, 90), alfa(c2, 0), Shader.TileMode.CLAMP)
    }

    private fun Int.dim(f: Float) =
        Color.rgb((Color.red(this) * f).toInt(), (Color.green(this) * f).toInt(), (Color.blue(this) * f).toInt())

    override fun onDraw(g: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val hz = h * 0.74f
        val r = w * 0.34f
        g.drawColor(Color.BLACK)
        g.drawRect(0f, 0f, w, hz, cielo)
        for ((x, y, b) in estrellas) {
            val brillo = 1f - kotlin.math.abs(((fase + b) % 1f) * 2 - 1)
            p.color = alfa(Color.WHITE, (40 + 160 * brillo).toInt())
            g.drawCircle(x * w, y * h, 1f + b * 2.5f, p)
        }
        g.drawRect(0f, 0f, w, h, halo)
        // sol a rayas
        g.save()
        g.clipRect(0f, 0f, w, hz)
        var y = hz - r * 0.55f
        var hueco = 4f
        while (y < hz) { g.clipOutRect(0f, y, w, y + hueco); y += r * 0.11f; hueco *= 1.35f }
        sol.alpha = 150
        g.drawCircle(w / 2, hz, r, sol)
        g.restore()
        // suelo
        p.color = 0xFF05020F.toInt()
        g.drawRect(0f, hz, w, h, p)
        p.color = alfa(c2, 150)
        p.strokeWidth = 3f
        for (i in 0..8) {
            val t = (i + fase) / 9f
            val yy = hz + (h - hz) * t * t
            g.drawLine(0f, yy, w, yy, p)
        }
        for (i in -10..10) g.drawLine(w / 2 + i * w * 0.045f, hz, w / 2 + i * w * 0.24f, h, p)
        p.color = c1
        p.strokeWidth = 5f
        g.drawLine(0f, hz, w, hz, p)
    }
}
