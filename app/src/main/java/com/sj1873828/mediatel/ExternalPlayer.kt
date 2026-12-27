package com.sj1873828.mediatel

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlin.concurrent.thread

// Reproductor externo (1.0.5): el contenido cifrado/troceado de
// Telegram se sirve al reproductor del sistema desde un servidor
// HTTP local en 127.0.0.1 con token efímero, por rangos y sin
// descargar el archivo entero ni exponerlo fuera del dispositivo.
// Solo escucha en loopback y el token cambia en cada reproducción.
// La app debe seguir viva mientras el reproductor externo lee.
// Autor: Ángel
object ExternalPlayer {
    private var server: ServerSocket? = null
    private var reader: EntryReader? = null
    private var token: String = ""
    private var mime: String = "video/*"
    private var title: String = ""

    @Synchronized
    private fun ensureServer(): Int {
        server?.let { if (!it.isClosed) return it.localPort }
        val s = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        server = s
        thread(isDaemon = true, name = "mediatel-external") {
            while (!s.isClosed) {
                try {
                    val client = s.accept()
                    thread(isDaemon = true) { handle(client) }
                } catch (e: Exception) { break }
            }
        }
        return s.localPort
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 30_000
            val input = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.US_ASCII))
            val requestLine = input.readLine() ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0) ?: "GET"
            val path = parts.getOrNull(1) ?: "/"
            var range: String? = null
            while (true) {
                val line = input.readLine() ?: break
                if (line.isEmpty()) break
                if (line.lowercase().startsWith("range:")) range = line.substringAfter(':').trim()
            }
            val out = client.getOutputStream()
            val r = reader
            if (r == null || !path.startsWith("/$token/")) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush(); return
            }
            val total = r.plainSize
            var start = 0L; var end = total - 1; var status = "200 OK"
            if (range != null) {
                val m = Regex("bytes=(\\d*)-(\\d*)").find(range)
                if (m != null) {
                    val a = m.groupValues[1]; val b = m.groupValues[2]
                    if (a.isNotEmpty()) start = a.toLong()
                    if (b.isNotEmpty()) end = minOf(b.toLong(), total - 1)
                    if (a.isEmpty() && b.isNotEmpty()) { start = maxOf(0, total - b.toLong()); end = total - 1 }
                    status = "206 Partial Content"
                }
            }
            if (total <= 0 || start > end || start >= total) {
                out.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\n" +
                    "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
                out.flush(); return
            }
            val length = end - start + 1
            val head = StringBuilder()
                .append("HTTP/1.1 ").append(status).append("\r\n")
                .append("Content-Type: ").append(mime).append("\r\n")
                .append("Accept-Ranges: bytes\r\n")
                .append("Content-Length: ").append(length).append("\r\n")
            if (status.startsWith("206"))
                head.append("Content-Range: bytes ").append(start).append('-').append(end)
                    .append('/').append(total).append("\r\n")
            head.append("Connection: close\r\n\r\n")
            out.write(head.toString().toByteArray(Charsets.US_ASCII))
            if (method != "HEAD") {
                var pos = start
                while (pos <= end) {
                    val n = minOf(1024L * 1024, end - pos + 1).toInt()
                    // plainChunk sirve bloques de 1 MiB alineados;
                    // para rangos no alineados se lee el bloque y
                    // se recorta.
                    val index = pos / r.chunkSize
                    val chunk = r.plainChunk(index)
                    if (chunk.isEmpty()) break
                    val within = (pos - index * r.chunkSize).toInt()
                    val count = minOf(n, chunk.size - within)
                    if (count <= 0) break
                    out.write(chunk, within, count)
                    pos += count
                }
            }
            out.flush()
        } catch (e: Exception) {
            // El reproductor externo cerró o Telegram falló a mitad:
            // se cierra la conexión y podrá reintentar por rangos.
        } finally {
            try { client.close() } catch (e: Exception) { }
        }
    }

    fun mimeOf(entry: Entry): String {
        entry.mimeType?.takeIf { it.startsWith("video/") || it.startsWith("audio/") }?.let { return it }
        return when (entry.title.substringAfterLast('.', "").lowercase()) {
            "mp4", "m4v" -> "video/mp4"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"; "avi" -> "video/x-msvideo"; "ts", "m2ts" -> "video/mp2t"
            "mp3" -> "audio/mpeg"; "flac" -> "audio/flac"; "ogg", "opus" -> "audio/ogg"
            "m4a", "aac" -> "audio/mp4"; "wav" -> "audio/wav"
            else -> if (entry.type == "audio") "audio/*" else "video/*"
        }
    }

    // Devuelve null si se lanzó el reproductor externo, o el motivo
    // claro si no se pudo.
    @Synchronized
    fun play(ctx: Context, channel: Channel, entry: Entry): String? {
        if (entry.type == "image" || entry.type == "other")
            return "El reproductor externo es para vídeo y audio; este archivo es de otro tipo."
        reader = EntryReader(channel.chatId, entry, Store.effectivePassword(ctx, channel.chatId))
        if (reader!!.plainSize <= 0)
            return "No se conoce el tamaño del archivo en el catálogo: sincroniza el canal o usa Descargar."
        token = UUID.randomUUID().toString()
        mime = mimeOf(entry); title = entry.title
        val port = ensureServer()
        val ext = entry.title.substringAfterLast('.', "").lowercase()
            .filter { it.isLetterOrDigit() }.ifEmpty { if (entry.type == "audio") "mp3" else "mp4" }
        val uri = Uri.parse("http://127.0.0.1:$port/$token/archivo.$ext")
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            putExtra(Intent.EXTRA_TITLE, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            ctx.startActivity(Intent.createChooser(intent, "Reproductor externo"))
            null
        } catch (e: ActivityNotFoundException) {
            "No hay ningún reproductor externo instalado que acepte este tipo de archivo ($mime)."
        } catch (e: Exception) {
            "No se pudo abrir el reproductor externo: ${e.message}"
        }
    }
}
