package com.neon.launcher

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/** Cubre toda la pantalla mientras la app de música carga la canción debajo, para que no se vea. */
object Telon {
    private var vista: View? = null

    /** Devuelve false si el servicio de accesibilidad está apagado. */
    fun bajar(texto: String): Boolean {
        val s = Barra.instancia ?: return false
        subir()
        val dp = s.resources.displayMetrics.density
        val caja = LinearLayout(s).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF0B0720.toInt())
            addView(Nucleo(s).apply { activo = true }, LinearLayout.LayoutParams((220 * dp).toInt(), (220 * dp).toInt()))
            addView(TextView(s).apply {
                text = "🎵 $texto"
                textSize = 20f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding((24 * dp).toInt(), (24 * dp).toInt(), (24 * dp).toInt(), 0)
            })
            // Salida de emergencia: un toque lo quita.
            setOnClickListener { subir() }
        }
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE)
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        return runCatching {
            s.getSystemService(Context.WINDOW_SERVICE).let { it as WindowManager }.addView(caja, p)
            vista = caja
        }.isSuccess
    }

    fun subir() {
        val v = vista ?: return
        vista = null
        runCatching { (v.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) }
    }
}
