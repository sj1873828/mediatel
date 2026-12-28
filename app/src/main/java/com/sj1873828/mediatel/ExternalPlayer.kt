package com.sj1873828.mediatel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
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
// La app debe seguir viva mientras el reproductor externo lee:
// para eso se arranca ExternalPlaybackService, un servicio en
// primer plano (mediaPlayback) con notificación y wake lock.
// Sin él, Android mataba el proceso en segundo plano al cabo de
// un rato y la reproducción externa se detenía a mitad de vídeo.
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
    // Arranca el servidor local para este archivo y devuelve su
    // URL 127.0.0.1 con token, o null + motivo en el segundo
    // valor. Lo usan el reproductor externo y el VLC interno.
    @Synchronized
    fun serveUrl(ctx: Context, channel: Channel, entry: Entry): Pair<Uri?, String?> {
        if (entry.type == "image" || entry.type == "other")
            return null to "El reproductor es para vídeo y audio; este archivo es de otro tipo."
        reader = EntryReader(channel.chatId, entry, Store.effectivePassword(ctx, channel.chatId))
        if (reader!!.plainSize <= 0)
            return null to "No se conoce el tamaño del archivo en el catálogo: sincroniza el canal o usa Descargar."
        token = UUID.randomUUID().toString()
        mime = mimeOf(entry); title = entry.title
        val port = ensureServer()
        val ext = entry.title.substringAfterLast('.', "").lowercase()
            .filter { it.isLetterOrDigit() }.ifEmpty { if (entry.type == "audio") "mp3" else "mp4" }
        return Uri.parse("http://127.0.0.1:$port/$token/archivo.$ext") to null
    }

    fun play(ctx: Context, channel: Channel, entry: Entry): String? {
        val (uri, problem) = serveUrl(ctx, channel, entry)
        if (uri == null) return problem
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            putExtra(Intent.EXTRA_TITLE, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            // Servicio en primer plano ANTES de pasar a segundo
            // plano: mantiene vivo el proceso (y el servidor local)
            // mientras el reproductor externo lee por rangos.
            ExternalPlaybackService.start(ctx, title)
            ctx.startActivity(Intent.createChooser(intent, "Reproductor externo"))
            null
        } catch (e: ActivityNotFoundException) {
            ExternalPlaybackService.stop(ctx)
            "No hay ningún reproductor externo instalado que acepte este tipo de archivo ($mime)."
        } catch (e: Exception) {
            ExternalPlaybackService.stop(ctx)
            "No se pudo abrir el reproductor externo: ${e.message}"
        }
    }

    @Synchronized
    fun stopServer() {
        try { server?.close() } catch (e: Exception) { }
        server = null; reader = null; token = ""
    }
}

// Servicio en primer plano que mantiene vivo mediatel mientras un
// reproductor externo reproduce desde el servidor local. Es la vía
// que Android prevé para esto (tipo mediaPlayback): el proceso deja
// de ser candidato a que el sistema lo mate en segundo plano, sin
// trucos de «movimiento». Notificación con botón Detener, que
// cierra también el servidor local.
class ExternalPlaybackService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ExternalPlayer.stopServer()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val title = intent?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
            ?: "Reproductor externo"
        val notification = buildNotification(title)
        try {
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            // Si el sistema rechaza el primer plano, se sigue sin
            // él: el servidor local funciona igual mientras la app
            // siga viva.
        }
        if (wakeLock?.isHeld != true) {
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mediatel:external-player")
                .apply { setReferenceCounted(false); acquire() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (e: Exception) { }
        wakeLock = null
        super.onDestroy()
    }

    private fun buildNotification(title: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, "Reproductor externo", NotificationManager.IMPORTANCE_LOW))
        }
        val openIntent = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stopIntent = PendingIntent.getService(this, 1,
            Intent(this, ExternalPlaybackService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        return builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("mediatel: sirviendo al reproductor externo")
            .setContentText(title)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(
                android.R.drawable.ic_media_pause, "Detener", stopIntent).build())
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "external-player"
        private const val NOTIFICATION_ID = 4711
        private const val ACTION_STOP = "com.sj1873828.mediatel.STOP_EXTERNAL"
        private const val EXTRA_TITLE = "title"

        fun start(ctx: Context, title: String) {
            // Android 13+: sin permiso la notificación no se ve,
            // pero el servicio en primer plano funciona igual.
            if (Build.VERSION.SDK_INT >= 33 && ctx is android.app.Activity &&
                ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                try {
                    ctx.requestPermissions(
                        arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4712)
                } catch (e: Exception) { }
            }
            val intent = Intent(ctx, ExternalPlaybackService::class.java)
                .putExtra(EXTRA_TITLE, title)
            try {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent)
                else ctx.startService(intent)
            } catch (e: Exception) { }
        }

        fun stop(ctx: Context) {
            try { ctx.stopService(Intent(ctx, ExternalPlaybackService::class.java)) }
            catch (e: Exception) { }
        }
    }
}
