package com.neon.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast

/**
 * Android no deja que una app cambie los datos móviles. Se abre la pantalla de red, se toca el
 * interruptor con el servicio de accesibilidad y se vuelve atrás. Solo ocurre al pulsar "Datos".
 */
class Datos(private val s: AccessibilityService) {
    private val reloj = Handler(Looper.getMainLooper())
    private val nombres = listOf("Datos móviles", "Usar datos móviles", "Mobile data", "Use mobile data")

    fun alternar() {
        reloj.removeCallbacksAndMessages(null)
        val abrir = Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (runCatching { s.startActivity(abrir) }.isFailure) return avisar("No se pudo abrir la red móvil")
        buscar(12)
    }

    private fun avisar(t: String) = Toast.makeText(s, t, Toast.LENGTH_SHORT).show()

    /** El interruptor que está en la misma fila que el texto "Datos móviles". */
    private fun interruptor(): AccessibilityNodeInfo? {
        val raiz = s.rootInActiveWindow ?: return null
        if (raiz.packageName == s.packageName) return null
        nombres.forEach { nombre ->
            raiz.findAccessibilityNodeInfosByText(nombre)
                .filter { it.text?.toString()?.trim().equals(nombre, ignoreCase = true) }
                .forEach { texto ->
                    var fila: AccessibilityNodeInfo? = texto
                    repeat(3) {
                        fila?.let { f -> marcable(f)?.let { return it } }
                        fila = fila?.parent
                    }
                }
        }
        return null
    }

    private fun marcable(n: AccessibilityNodeInfo, hondo: Int = 0): AccessibilityNodeInfo? {
        if (n.isCheckable) return n
        if (hondo < 3) for (i in 0 until n.childCount) n.getChild(i)?.let { h -> marcable(h, hondo + 1)?.let { return it } }
        return null
    }

    private fun tocar(n: AccessibilityNodeInfo): Boolean {
        var x: AccessibilityNodeInfo? = n
        while (x != null && !x.isClickable) x = x.parent
        return x?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun buscar(intentos: Int) {
        reloj.postDelayed({
            val boton = interruptor()
            if (boton == null) {
                if (intentos > 0) buscar(intentos - 1) else avisar("Toca aquí el interruptor de datos")
                return@postDelayed
            }
            val antes = boton.isChecked
            if (!tocar(boton)) return@postDelayed avisar("Toca aquí el interruptor de datos")
            // Solo se vuelve atrás si cambió; si Android pide confirmación, la pantalla se queda.
            reloj.postDelayed({
                val ahora = interruptor()
                if (ahora != null && ahora.isChecked != antes) {
                    avisar(if (ahora.isChecked) "Datos activados" else "Datos desactivados")
                    s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                }
            }, 700)
        }, 350)
    }
}
