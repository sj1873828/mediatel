package com.sj1873828.mediatel

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Registro de cierres (1.0.32): si la app se cierra por una
// excepción, la traza queda guardada y al abrir de nuevo se
// muestra en pantalla, para saber exactamente qué pasó en el
// Fire TV sin necesidad de logcat. Autor: Eva
object CrashLog {
    private fun file(ctx: Context) = File(ctx.filesDir, "ultimo-cierre.txt")

    fun install(ctx: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val rt = Runtime.getRuntime()
                val usedMb = (rt.totalMemory() - rt.freeMemory()) / 1048576
                val maxMb = rt.maxMemory() / 1048576
                // Directo a archivo y acotado a 32 KB: nada de
                // StringWriter con la traza entera en memoria
                // (con un error de texto enorme, eso mismo
                // pedía cientos de MB y cerraba por OOM).
                file(ctx).bufferedWriter().use { out ->
                    out.write(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                        .format(Date()) +
                        "\nHilo: ${thread.name}\nMemoria app: $usedMb/$maxMb MB\n" +
                        "Android ${android.os.Build.VERSION.RELEASE} " +
                        "(${android.os.Build.MODEL})\n\n")
                    var left = 32_768
                    val bounded = object : Writer() {
                        override fun write(buf: CharArray, off: Int, len: Int) {
                            val n = minOf(len, left)
                            if (n > 0) { out.write(buf, off, n); left -= n }
                        }
                        override fun flush() { out.flush() }
                        override fun close() { }
                    }
                    error.printStackTrace(PrintWriter(bounded))
                }
            } catch (e: Throwable) { }
            previous?.uncaughtException(thread, error)
        }
    }

    fun last(ctx: Context): String? = try {
        // Solo los primeros 64 KB: leer un registro enorme
        // entero al abrir también cerraba por OOM.
        file(ctx).takeIf { it.isFile && it.length() > 0 }?.let { f ->
            f.inputStream().buffered().use { input ->
                val buf = ByteArray(65_536)
                var done = 0
                while (done < buf.size) {
                    val n = input.read(buf, done, buf.size - done)
                    if (n < 0) break; done += n
                }
                String(buf, 0, done, Charsets.UTF_8)
            }
        }
    } catch (e: Exception) { null }

    fun clear(ctx: Context) {
        try { file(ctx).delete() } catch (e: Exception) { }
    }
}
