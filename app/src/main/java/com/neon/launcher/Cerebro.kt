package com.neon.launcher

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.Settings
import android.view.KeyEvent
import java.text.Normalizer
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Lo que Jarvis responde, y lo que hace después de cerrar su pantalla (si hace falta). */
class Respuesta(val texto: String, val despues: (() -> Unit)? = null) {
    /** Las reglas no la entendieron: le toca al modelo de lenguaje. */
    var paraModelo = false
    /** No es una orden del teléfono: con el modo online se busca en internet. */
    var desconocida = false
}

/** Entiende órdenes en español con reglas. Todo ocurre en el teléfono, sin internet. */
class Cerebro(private val c: Context) {
    private val numeros = mapOf("un" to 1, "una" to 1, "uno" to 1, "dos" to 2, "tres" to 3, "cuatro" to 4,
        "cinco" to 5, "seis" to 6, "siete" to 7, "ocho" to 8, "nueve" to 9, "diez" to 10, "once" to 11,
        "doce" to 12, "quince" to 15, "veinte" to 20, "veinticinco" to 25, "treinta" to 30,
        "cuarenta" to 40, "cincuenta" to 50, "sesenta" to 60, "cien" to 100)

    private fun limpio(t: String) = Normalizer.normalize(t.lowercase(Locale("es")), Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "").replace(Regex("[¿?¡!]"), "").trim()
        .removePrefix("oye ").removePrefix("jarvis").removePrefix(",").trim()

    private fun numero(t: String): Int? = Regex("\\d+").find(t)?.value?.toIntOrNull()
        ?: t.split(" ").firstNotNullOfOrNull { numeros[it] }

    private fun hay(t: String, regla: String) = Regex(regla).containsMatchIn(t)

    private fun abrir(i: Intent): () -> Unit = {
        runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun responder(orden: String): Respuesta {
        val t = limpio(orden)
        val apagar = hay(t, "\\b(apaga|apagar|desactiva|quita|deten|detener|para|cancela)\\b")
        // Preguntas y encargos largos van al modelo aunque nombren "alarma" o "música".
        if ((Modelo.instalado(c) || enLinea()) && hay(t, "^(que es|que son|quien fue|quien es |explica|como (?!te )|por que|" +
                "escribe|redacta|traduce|dame (ideas|un consejo|consejos)|cuentame|resume|ayudame)"))
            return Respuesta("Para eso necesito mi cerebro completo.").also {
                it.paraModelo = Modelo.instalado(c)
                // Escribir, traducir o inventar no necesita buscar nada.
                it.desconocida = !hay(t, "^(escribe|redacta|traduce|dame|cuentame|resume|ayudame)")
            }
        extras(t)?.let { return it }
        return when {
            t.isEmpty() -> Respuesta("Le escucho, señor.")
            hay(t, "^(hola|buenas|buenos dias|buenas tardes|buenas noches)\\b") -> Respuesta("Hola, señor. ¿Qué necesita?")
            hay(t, "quien eres|como te llamas") -> Respuesta("Soy Jarvis, su asistente sin conexión.")
            hay(t, "ayuda|que puedes hacer|comandos") -> Respuesta(
                "Puede pedirme: la hora, la batería, linterna, abrir una app, música, temporizador, cronómetro, " +
                    "alarma, leer mensajes, volumen, brillo, datos, wifi, bluetooth, grabar una nota, cuentas, anotar cosas, " +
                    "captura de pantalla, bloquear, modo vibrar, lanzar dados y, con el cerebro instalado, conversar.")
            hay(t, "ano nuevo") -> anoNuevo()
            hay(t, "linterna|lampara") -> linterna(!apagar)
            hay(t, "temporizador|avisame en|cuenta regresiva") -> temporizador(t, apagar)
            hay(t, "cronometro") -> cronometro(t, apagar)
            hay(t, "alarma|despiertame") -> alarma(t)
            hay(t, "mensaje|notificacion|quien me escribio") -> mensajes()
            hay(t, "que (cancion|musica|tema)|que esta sonando|que suena") -> cancion()
            hay(t, "volumen") -> volumen(t)
            hay(t, "brillo") -> brillo(t)
            hay(t, "\\bdatos\\b") -> Respuesta("Cambiando los datos móviles.") {
                Barra.instancia?.alternarDatos()
            }.takeIf { Barra.instancia != null } ?: Respuesta("Active primero el servicio de la isla en Accesibilidad.")
            hay(t, "wifi|wi-fi") -> Respuesta("Abriendo el Wi-Fi.", abrir(Intent(Settings.Panel.ACTION_WIFI)))
            hay(t, "bluetooth") -> Respuesta("Abriendo Bluetooth.", abrir(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)))
            hay(t, "graba|nota de voz") -> Respuesta("Grabando.") { abrir(Intent(c, Puente::class.java).putExtra("que", "grabar"))() }
            hay(t, "bateria|carga") -> Respuesta("La batería está al " +
                "${c.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)} por ciento.")
            hay(t, "que hora|la hora") -> Respuesta("Son las ${ahora("H:mm")}.")
            hay(t, "que dia|fecha") -> Respuesta("Hoy es ${ahora("EEEE d 'de' MMMM 'de' yyyy")}.")
            hay(t, "siguiente|cambia (de |la )?(cancion|musica)") -> musica(KeyEvent.KEYCODE_MEDIA_NEXT, "Siguiente.")
            hay(t, "anterior") -> musica(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Anterior.")
            hay(t, "pausa|deten la musica|para la musica") -> musica(KeyEvent.KEYCODE_MEDIA_PAUSE, "En pausa.")
            hay(t, "(pon|reproduce|toca|dale play|continua).*(musica|cancion)|^play$") ->
                musica(KeyEvent.KEYCODE_MEDIA_PLAY, "Reproduciendo.")
            hay(t, "^(abre|abrir|abreme|lanza|inicia)\\b") -> abrirApp(t.substringAfter(" ", ""))
            hay(t, "^(llama|marca)") -> llamar(t)
            hay(t, "chiste") -> Respuesta(listOf(
                "¿Qué le dice un bit a otro? Nos vemos en el bus.",
                "Mi batería y yo tenemos mucho en común: a las nueve de la noche ya no damos más.",
                "Le conté un chiste a la nube, pero sin internet no lo entendió.").random())
            hay(t, "gracias") -> Respuesta("A sus órdenes, señor.")
            else -> cuenta(t) ?: Respuesta("Para eso necesito mi cerebro completo. Toque \"Instalar cerebro\".")
                .also { it.paraModelo = Modelo.instalado(c); it.desconocida = true }
        }
    }

    private fun global(accion: Int, texto: String): Respuesta =
        if (Barra.instancia == null) Respuesta("Active primero el servicio de la isla en Accesibilidad.")
        else Respuesta(texto) { Barra.instancia?.performGlobalAction(accion) }

    /** Notas, sistema y azar. */
    private fun extras(t: String): Respuesta? {
        val notas = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        val guardadas = notas.getString("notas", "").orEmpty().split("\n").filter { it.isNotBlank() }
        val anota = Regex("^(anota|apunta|recuerda que|toma nota( de)?)\\s+(.+)").find(t)
        return when {
            anota != null -> {
                notas.edit().putString("notas", (guardadas + anota.groupValues[3]).joinToString("\n")).apply()
                Respuesta("Anotado, señor.")
            }
            hay(t, "borra (mis|las) notas") -> { notas.edit().remove("notas").apply(); Respuesta("Notas borradas.") }
            hay(t, "(mis|las) notas|que anote") -> Respuesta(
                if (guardadas.isEmpty()) "No tiene notas." else "Sus notas: " + guardadas.joinToString(". "))
            hay(t, "^(lee|leeme|continua|sigue|abre)\\b.*(libro|novela|cuento|pdf|lectura|leyendo)|mis libros") ->
                Respuesta("Abriendo sus libros.") {
                    abrir(Intent(c, Lectura::class.java).putExtra("seguir", hay(t, "^(continua|sigue)")))()
                }
            hay(t, "captura de pantalla|screenshot") ->
                global(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT, "Capturando.")
            hay(t, "bloquea (el|la|mi)? ?(telefono|celular|pantalla)") ->
                global(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, "Bloqueando.")
            hay(t, "apps recientes|aplicaciones recientes") ->
                global(AccessibilityService.GLOBAL_ACTION_RECENTS, "Mostrando recientes.")
            hay(t, "(modo |pon en )vibra") -> modoTimbre(AudioManager.RINGER_MODE_VIBRATE, "Modo vibrar.")
            hay(t, "modo sonido|activa el sonido") -> modoTimbre(AudioManager.RINGER_MODE_NORMAL, "Sonido activado.")
            hay(t, "lanza (un |el )?dado") -> Respuesta("Salió un ${(1..6).random()}.")
            hay(t, "moneda|cara o (cruz|sello)") -> Respuesta("Salió ${listOf("cara", "cruz").random()}.")
            hay(t, "olvida (la conversacion|todo)") -> { Modelo.olvidar(); Respuesta("Conversación olvidada.") }
            else -> null
        }
    }

    private fun modoTimbre(modo: Int, texto: String): Respuesta {
        val ok = runCatching { c.getSystemService(AudioManager::class.java).ringerMode = modo }.isSuccess
        return Respuesta(if (ok) texto else "Android no me dejó cambiar el sonido.")
    }

    private fun enLinea() = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE).getBoolean("online", false)

    private fun ahora(formato: String) = LocalDateTime.now().format(DateTimeFormatter.ofPattern(formato, Locale("es")))

    private fun anoNuevo(): Respuesta {
        val hoy = LocalDateTime.now()
        val falta = Duration.between(hoy, LocalDateTime.of(hoy.year + 1, 1, 1, 0, 0))
        return Respuesta(if (falta.toDays() > 0) "Faltan ${falta.toDays()} días para Año Nuevo."
            else "Faltan ${falta.toHours()} horas y ${falta.toMinutes() % 60} minutos para Año Nuevo.")
    }

    private fun linterna(encender: Boolean): Respuesta {
        val camaras = c.getSystemService(CameraManager::class.java)
        val ok = runCatching {
            val id = camaras.cameraIdList.first {
                camaras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            camaras.setTorchMode(id, encender)
        }.isSuccess
        return Respuesta(if (!ok) "No pude usar la linterna." else if (encender) "Linterna encendida." else "Linterna apagada.")
    }

    private fun temporizador(t: String, apagar: Boolean): Respuesta {
        if (apagar) { Herramientas.cancelarTemporizador(c); return Respuesta("Temporizador cancelado.") }
        val n = numero(t) ?: return Respuesta("¿De cuántos minutos? Diga: temporizador de 5 minutos.")
        val minutos = if (hay(t, "hora")) n * 60 else n
        if (hay(t, "segundo") || minutos !in 1..600) return Respuesta("Puedo contar de 1 a 600 minutos.")
        Herramientas.temporizador(c, minutos)
        return Respuesta("Temporizador de $minutos ${if (minutos == 1) "minuto" else "minutos"} en marcha.")
    }

    private fun cronometro(t: String, apagar: Boolean): Respuesta = when {
        hay(t, "borra|reinicia|cancela|quita") -> { Herramientas.borrarCrono(); Respuesta("Cronómetro borrado.") }
        apagar || hay(t, "pausa") -> { Herramientas.pausarCrono(); Respuesta("Cronómetro en pausa.") }
        else -> { Herramientas.iniciarCrono(); Respuesta("Cronómetro en marcha.") }
    }

    private fun alarma(t: String): Respuesta {
        val pide = Respuesta("¿A qué hora? Diga: alarma a las 7 y media.")
        val m = Regex("a las? (\\d{1,2}|\\w+)(?:(?::| y )(\\d{1,2}|media|cuarto))?").find(t) ?: return pide
        var hora: Int = m.groupValues[1].toIntOrNull() ?: numeros[m.groupValues[1]] ?: return pide
        val minuto = when (val x = m.groupValues[2]) {
            "media" -> 30
            "cuarto" -> 15
            else -> x.toIntOrNull() ?: numeros[x] ?: 0
        }
        if (hay(t, "de la (tarde|noche)") && hora < 12) hora += 12
        if (hora !in 0..23 || minuto !in 0..59) return Respuesta("Esa hora no existe, señor.")
        return Respuesta("Alarma puesta a las $hora:${"%02d".format(minuto)}.", abrir(Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hora).putExtra(AlarmClock.EXTRA_MINUTES, minuto)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)))
    }

    private fun mensajes(): Respuesta {
        if (Escucha.instancia == null) return Respuesta("Active el acceso a notificaciones para leer sus mensajes.")
        if (Escucha.historial.isEmpty()) return Respuesta("No tiene mensajes nuevos.")
        return Respuesta("Sus últimos mensajes. " + Escucha.historial.take(3).joinToString(". ") {
            val x = it.notification.extras
            "${x.getCharSequence("android.title")}: ${x.getCharSequence("android.text") ?: ""}"
        })
    }

    private fun cancion(): Respuesta {
        val datos = runCatching {
            c.getSystemService(MediaSessionManager::class.java)
                .getActiveSessions(ComponentName(c, Escucha::class.java)).firstOrNull()?.metadata
        }.getOrNull()
        val titulo = datos?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: return Respuesta("No hay música en su reproductor.")
        return Respuesta("Es $titulo, de ${datos.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "artista desconocido"}.")
    }

    private fun musica(tecla: Int, texto: String) = Respuesta(texto) {
        val audio = c.getSystemService(AudioManager::class.java)
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, tecla))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, tecla))
    }

    private fun volumen(t: String): Respuesta {
        val audio = c.getSystemService(AudioManager::class.java)
        val maximo = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val actual = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val nuevo = when {
            hay(t, "maximo|todo") -> maximo
            hay(t, "silencio|cero|quita") -> 0
            numero(t) != null -> maximo * numero(t)!!.coerceIn(0, 100) / 100
            hay(t, "baja|menos") -> actual - maximo / 5
            else -> actual + maximo / 5
        }.coerceIn(0, maximo)
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, nuevo, 0) }
        return Respuesta("Volumen al ${nuevo * 100 / maximo} por ciento.")
    }

    private fun brillo(t: String): Respuesta {
        if (!Settings.System.canWrite(c)) return Respuesta("Necesito permiso para cambiar el brillo.",
            abrir(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${c.packageName}"))))
        val id = c.resources.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
        val actual = Settings.System.getInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        val maximo = maxOf(if (id > 0) c.resources.getInteger(id) else 255, actual, 255)
        val parte = kotlin.math.sqrt(actual.toDouble() / maximo)
        val nuevo = when {
            hay(t, "maximo|todo") -> 1.0
            hay(t, "minimo") -> 0.05
            numero(t) != null -> numero(t)!!.coerceIn(1, 100) / 100.0
            hay(t, "baja|menos") -> parte - 0.2
            else -> parte + 0.2
        }.coerceIn(0.05, 1.0)
        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS, maxOf(1, (nuevo * nuevo * maximo).toInt()))
        return Respuesta("Brillo al ${(nuevo * 100).toInt()} por ciento.")
    }

    private fun abrirApp(nombre: String): Respuesta {
        val buscado = nombre.removePrefix("la app ").removePrefix("la aplicacion ").removePrefix("el ")
            .removePrefix("la ").replace(" ", "")
        if (buscado.isEmpty()) return Respuesta("¿Qué aplicación abro?")
        val apps = c.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(c.packageManager).toString() to it.activityInfo.packageName }
        val nombres = apps.map { limpio(it.first).replace(" ", "") to it }
        val app = (nombres.firstOrNull { it.first == buscado } ?: nombres.firstOrNull { it.first.startsWith(buscado) }
            ?: nombres.firstOrNull { it.first.contains(buscado) })?.second
            ?: return Respuesta("No encuentro esa aplicación.")
        val intento = c.packageManager.getLaunchIntentForPackage(app.second)
            ?: return Respuesta("No puedo abrir ${app.first}.")
        return Respuesta("Abriendo ${app.first}.", abrir(intento))
    }

    private fun llamar(t: String): Respuesta {
        val digitos = t.filter { it.isDigit() || it == '+' }
        return Respuesta(if (digitos.isEmpty()) "Abriendo el teléfono." else "Marcando. Toque llamar para confirmar.",
            abrir(Intent(Intent.ACTION_DIAL, if (digitos.isEmpty()) null else Uri.parse("tel:$digitos"))))
    }

    private fun cuenta(t: String): Respuesta? {
        val m = Regex("(\\d+(?:[.,]\\d+)?)\\s*(mas|\\+|menos|-|por ciento de|% de|por|x|\\*|×|entre|dividido|/|÷)\\s*(\\d+(?:[.,]\\d+)?)")
            .find(t) ?: return null
        val a = m.groupValues[1].replace(",", ".").toDouble()
        val b = m.groupValues[3].replace(",", ".").toDouble()
        val r = when (m.groupValues[2]) {
            "mas", "+" -> a + b
            "menos", "-" -> a - b
            "por ciento de", "% de" -> a * b / 100
            "por", "x", "*", "×" -> a * b
            else -> if (b == 0.0) return Respuesta("No se puede dividir entre cero.") else a / b
        }
        val texto = if (r % 1.0 == 0.0) "%.0f".format(r) else "%.2f".format(r)
        return Respuesta("Son $texto.")
    }
}
