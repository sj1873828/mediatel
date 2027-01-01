package com.sj1873828.mediatel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.widget.RemoteViews
import java.io.File

// Subida en segundo plano (1.0.64): servicio en primer plano
// (dataSync) con notificación de progreso. Se puede salir de la
// pantalla del canal o de la aplicación y Android ya no para la
// subida de un archivo grande (300 MB) al dejar de verse.
//
// La notificación enseña el archivo completo como una barra
// horizontal troceada: cada trozo (75 MB por defecto) es un
// segmento de un color, el que se está subiendo se va llenando
// y los ya subidos quedan llenos; debajo, «Archivo 1 de 100»,
// el trozo actual y el porcentaje. Autor: Ángel
class UploadService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var running = false
    private var lastNotifyMs = 0L
    private data class Job(val chatId: Long, val title: String, val uris: List<Uri>)
    private val queue = ArrayDeque<Job>()
    @Volatile private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) { stopSelf(); return START_NOT_STICKY }
        lastStartId = startId
        val chatId = intent.getLongExtra(EXTRA_CHAT, 0L)
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "Canal"
        val uris = intent.getStringArrayListExtra(EXTRA_URIS)
            ?.map { Uri.parse(it) } ?: emptyList()
        if (chatId == 0L || uris.isEmpty()) {
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        // Si ya hay una subida en marcha, esta se encola detrás:
        // nunca se pierde en silencio.
        synchronized(queue) {
            queue.addLast(Job(chatId, title, uris))
            if (running) return START_NOT_STICKY
            running = true
        }
        state = "Preparando subida a $title…"
        notifyBar(title, "Preparando…", 0, uris.size, 0, 0, 0, 1, false)
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mediatel:upload")
            .apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) }
        Thread({
          while (true) {
            val job = synchronized(queue) {
                if (queue.isEmpty()) { running = false; null }
                else queue.removeFirst() } ?: break
            val chatId = job.chatId; val title = job.title; val uris = job.uris
            var done = 0
            val errors = mutableListOf<String>()
            try {
                if (!Td.ensure(applicationContext, 60_000))
                    throw Exception("Sin sesión de Telegram: inicia sesión en Ajustes")
                val cat = Store.loadCatalog(applicationContext, chatId)
                for ((i, uri) in uris.withIndex()) {
                    var local: File? = null
                    try {
                        val picked = com.sj1873828.mediatel.Service.picked(applicationContext, uri)
                        state = "Archivo ${i + 1} de ${uris.size}: ${picked.name}"
                        notifyBar(title, picked.name, i + 1, uris.size,
                            0, picked.size, 0, 1, false)
                        local = com.sj1873828.mediatel.Service.copyToCache(applicationContext, picked) { copied, total ->
                            notifyBar(title, "Preparando ${picked.name}",
                                i + 1, uris.size, copied, total, 0, 1, false)
                        }
                        com.sj1873828.mediatel.Service.upload(applicationContext, chatId, cat, local,
                            picked.name, picked.mime,
                            detail = { uploaded, total, part, parts ->
                                notifyBar(title, picked.name, i + 1, uris.size,
                                    uploaded, total, part, parts, false)
                            }) { s -> state = s }
                        Store.saveCatalog(applicationContext, chatId, cat)
                        done++
                        notifyBar(title, picked.name, i + 1, uris.size,
                            local.length(), local.length(), 0, 1, false)
                    } catch (e: Throwable) {
                        errors.add("${i + 1}: ${e.message ?: e.javaClass.simpleName}")
                    } finally {
                        try { local?.delete() } catch (x: Exception) { }
                    }
                }
                state = when {
                    errors.isEmpty() ->
                        "$done archivo(s) subidos a $title en segundo plano"
                    done > 0 ->
                        "$done archivo(s) subidos a $title; ${errors.size} con error: " +
                            errors.joinToString(" · ")
                    else -> "No se pudo subir a $title: " + errors.joinToString(" · ")
                }
            } catch (e: Throwable) {
                state = "Subida a $title detenida: ${e.message}"
            }
            finishedTick++
            val more = synchronized(queue) { queue.isNotEmpty() }
            notifyBar(title, state, uris.size, uris.size, 1, 1, 0, 1, !more)
          }
            try { if (wakeLock?.isHeld == true) wakeLock?.release() }
            catch (e: Exception) { }
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf(lastStartId)
        }, "mediatel-upload").apply { isDaemon = true; start() }
        return START_NOT_STICKY
    }

    // Barra segmentada: un segmento por trozo, cada uno de un
    // color; lleno si ya subió, llenándose el actual y gris lo
    // que falta. Con un solo trozo es una barra normal.
    private fun barBitmap(uploaded: Long, total: Long,
                          part: Int, parts: Int): Bitmap {
        val width = 720; val height = 36
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val colors = intArrayOf(
            0xFF1E88E5.toInt(), 0xFF26A69A.toInt(), 0xFF7E57C2.toInt(),
            0xFFFFA726.toInt(), 0xFFEC407A.toInt(), 0xFF66BB6A.toInt(),
            0xFF42A5F5.toInt(), 0xFFAB47BC.toInt())
        val count = parts.coerceIn(1, 200)
        val gap = if (count > 1) 3f else 0f
        val segW = (width - gap * (count - 1)) / count
        val frac = if (total > 0)
            (uploaded.toDouble() / total).coerceIn(0.0, 1.0) else 0.0
        for (i in 0 until count) {
            val left = i * (segW + gap)
            paint.color = 0xFF37474F.toInt()
            canvas.drawRoundRect(left, 4f, left + segW, height - 4f, 6f, 6f, paint)
            val segFrac = when {
                count == 1 -> frac
                i < part -> 1.0
                i > part -> 0.0
                else -> {
                    val segStart = i.toDouble() / count
                    ((frac - segStart) * count).coerceIn(0.0, 1.0)
                }
            }
            if (segFrac > 0) {
                paint.color = colors[i % colors.size]
                canvas.drawRoundRect(left, 4f,
                    left + (segW * segFrac).toFloat(), height - 4f,
                    6f, 6f, paint)
            }
        }
        return bmp
    }

    private fun notifyBar(channel: String, name: String,
                          index: Int, count: Int,
                          uploaded: Long, total: Long,
                          part: Int, parts: Int, done: Boolean) {
        val now = System.currentTimeMillis()
        if (!done && now - lastNotifyMs < 700) return
        lastNotifyMs = now
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 &&
            manager.getNotificationChannel(CHANNEL_ID) == null)
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, "Subidas", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progreso de la subida de archivos a Telegram"
            })
        val pct = if (total > 0)
            (uploaded * 100 / total).coerceIn(0, 100) else 0
        val below = when {
            done -> name
            count > 0 -> "Archivo $index de $count · trozo ${part + 1} de " +
                "$parts · $pct %"
            else -> "$pct %"
        }
        val views = RemoteViews(packageName, R.layout.notification_upload)
        views.setTextViewText(R.id.upload_title,
            if (done) "mediatel: subida terminada"
            else "mediatel: subiendo a $channel")
        views.setTextViewText(R.id.upload_name, name)
        views.setTextViewText(R.id.upload_below, below)
        views.setImageViewBitmap(R.id.upload_bar,
            barBitmap(uploaded, total, part, parts))
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        val notif = builder
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("mediatel: subiendo a $channel")
            .setContentText("$name · $below")
            .setCustomContentView(views)
            .setCustomBigContentView(views)
            .setStyle(Notification.DecoratedCustomViewStyle())
            .setContentIntent(open)
            .setOngoing(!done)
            .setOnlyAlertOnce(true)
            .build()
        try {
            if (!done) {
                if (Build.VERSION.SDK_INT >= 29)
                    startForeground(NOTIFICATION_ID, notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else startForeground(NOTIFICATION_ID, notif)
            } else manager.notify(NOTIFICATION_ID, notif)
        } catch (e: Exception) {
            try { manager.notify(NOTIFICATION_ID, notif) } catch (x: Exception) { }
        }
    }

    companion object {
        private const val CHANNEL_ID = "uploads"
        private const val NOTIFICATION_ID = 4713
        private const val EXTRA_CHAT = "chatId"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_URIS = "uris"
        @Volatile var state: String = ""
        @Volatile var finishedTick: Int = 0

        fun start(ctx: Context, chatId: Long, title: String, uris: List<Uri>) {
            // Permiso persistente de lectura para que el servicio
            // pueda leer los archivos aunque se cierre la pantalla
            // del selector; si el proveedor no lo concede, el
            // permiso temporal sigue valiendo en este proceso.
            for (uri in uris) try {
                ctx.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) { }
            val intent = Intent(ctx, UploadService::class.java)
                .putExtra(EXTRA_CHAT, chatId)
                .putExtra(EXTRA_TITLE, title)
                .putStringArrayListExtra(EXTRA_URIS,
                    ArrayList(uris.map { it.toString() }))
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent)
            else ctx.startService(intent)
        }
    }
}
