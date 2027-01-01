package com.neon.launcher

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import java.io.File
import java.util.concurrent.Executors

/** El modelo de lenguaje que corre dentro del teléfono. No usa internet. */
object Modelo {
    const val DESCARGA = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/" +
        "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm"

    private val fondo = Executors.newSingleThreadExecutor()
    private val principal = Handler(Looper.getMainLooper())
    private var motor: Engine? = null
    private var charla: Conversation? = null
    var ocupado = false
        private set

    /** Por qué falló la última pregunta, para mostrarlo en pantalla. */
    var ultimoError = ""
        private set

    private fun anotar(t: Throwable) {
        ultimoError = "${t.javaClass.simpleName}: ${t.message.orEmpty()}".take(300)
    }

    // Libera la memoria (unos 2 GB) tras unos minutos sin uso.
    private val soltar = Runnable { if (!ocupado) fondo.execute { cerrar() } }

    private fun archivo(c: Context) = File(c.filesDir, "cerebro.litertlm")
    fun instalado(c: Context) = archivo(c).length() > 100_000_000

    private fun cerrar() {
        runCatching { charla?.close() }
        runCatching { motor?.close() }
        charla = null
        motor = null
    }

    /** Copia el archivo elegido al espacio privado de la app. */
    fun importar(c: Context, origen: Uri, avance: (String) -> Unit, fin: (Boolean) -> Unit) {
        val app = c.applicationContext
        fondo.execute {
            cerrar()
            val temporal = File(app.filesDir, "cerebro.parcial")
            val bien = runCatching {
                app.contentResolver.openInputStream(origen)!!.use { entrada ->
                    temporal.outputStream().use { salida ->
                        val bloque = ByteArray(1 shl 20)
                        var total = 0L
                        var aviso = 0L
                        while (true) {
                            val n = entrada.read(bloque)
                            if (n < 0) break
                            salida.write(bloque, 0, n)
                            total += n
                            if (total - aviso > 50_000_000) {
                                aviso = total
                                val mb = total / 1_000_000
                                principal.post { avance("Instalando cerebro… $mb MB") }
                            }
                        }
                    }
                }
                check(temporal.length() > 100_000_000)
                archivo(app).delete()
                check(temporal.renameTo(archivo(app)))
            }.isSuccess
            temporal.delete()
            principal.post { fin(bien) }
        }
    }

    fun preguntar(c: Context, texto: String, parcial: (String) -> Unit, fin: (String?) -> Unit) {
        if (ocupado) return
        ocupado = true
        ultimoError = ""
        principal.removeCallbacks(soltar)
        val app = c.applicationContext
        fun terminar(resultado: String?) {
            principal.post {
                ocupado = false
                principal.postDelayed(soltar, 180_000)
                fin(resultado)
            }
        }
        // Si la charla falla sin haber dicho nada, se repite una vez con una charla nueva.
        fun intentar(quedan: Int) {
            fondo.execute {
                val respuesta = StringBuilder()
                fun fallo(t: Throwable) {
                    anotar(t)
                    fondo.execute {
                        runCatching { charla?.close() }
                        charla = null
                    }
                    if (respuesta.isNotBlank()) terminar(respuesta.toString())
                    else if (quedan > 0) intentar(quedan - 1)
                    else terminar(null)
                }
                try {
                    val e = motor ?: Engine(EngineConfig(modelPath = archivo(app).absolutePath,
                        backend = Backend.CPU(), cacheDir = app.cacheDir.absolutePath))
                        .also { it.initialize(); motor = it }
                    val conversacion = charla ?: e.createConversation(ConversationConfig(
                        systemInstruction = Contents.of("Eres Jarvis, un asistente personal dentro de un teléfono. " +
                            "Respondes siempre en español, en pocas frases y con claridad. Llamas señor al usuario. " +
                            "Si el mensaje trae resultados de internet, responde con ellos. Si no los trae y piden datos actuales, " +
                            "di que no los tienes y no los inventes.")))
                        .also { charla = it }
                    conversacion.sendMessageAsync(texto, object : MessageCallback {
                        override fun onMessage(message: Message) {
                            respuesta.append(message.toString())
                            val hasta = respuesta.toString()
                            principal.post { parcial(hasta) }
                        }
                        override fun onDone() {
                            if (respuesta.isBlank()) fallo(IllegalStateException("el modelo devolvió una respuesta vacía"))
                            else terminar(respuesta.toString())
                        }
                        override fun onError(throwable: Throwable) { fallo(throwable) }
                    })
                } catch (t: Throwable) {
                    anotar(t)
                    cerrar()
                    terminar(null)
                }
            }
        }
        intentar(1)
    }

    fun olvidar() { fondo.execute { runCatching { charla?.close() }; charla = null } }
}
