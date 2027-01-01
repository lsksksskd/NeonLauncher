package com.neon.launcher

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/** La fila sigue al dedo: deslizar a un lado la borra y tocarla la abre. */
fun View.deslizable(alBorrar: () -> Unit, alTocar: () -> Unit) {
    val margen = ViewConfiguration.get(context).scaledTouchSlop
    var x0 = 0f
    var y0 = 0f
    var arrastrando = false
    var movido = false
    isClickable = true
    setOnClickListener { alTocar() }
    setOnTouchListener { v, e ->
        val dx = e.rawX - x0
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { x0 = e.rawX; y0 = e.rawY; arrastrando = false; movido = false }
            MotionEvent.ACTION_MOVE -> {
                val dy = e.rawY - y0
                if (abs(dx) > margen || abs(dy) > margen) movido = true
                if (!arrastrando && abs(dx) > margen && abs(dx) > abs(dy)) {
                    arrastrando = true
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (arrastrando) {
                    v.translationX = dx
                    v.alpha = (1f - abs(dx) / v.width).coerceIn(0.2f, 1f)
                }
            }
            MotionEvent.ACTION_UP ->
                if (arrastrando && abs(dx) > v.width * 0.3f) {
                    v.animate().translationX(if (dx > 0) v.width * 1.2f else -v.width * 1.2f).alpha(0f)
                        .setDuration(160).withEndAction { v.visibility = View.GONE; alBorrar() }.start()
                } else if (arrastrando) v.animate().translationX(0f).alpha(1f).setDuration(160).start()
                else if (!movido) v.performClick()
            MotionEvent.ACTION_CANCEL -> v.animate().translationX(0f).alpha(1f).setDuration(160).start()
        }
        true
    }
}
