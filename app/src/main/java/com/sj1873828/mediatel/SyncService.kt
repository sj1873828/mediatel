package com.sj1873828.mediatel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

// Sincronización en segundo plano: servicio en primer plano con
// notificación de progreso. Se puede salir de la pantalla del
// canal o de la aplicación y sigue sincronizando; al terminar
// avisa en la notificación y la galería se actualiza al volver.
class SyncService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) { stopSelf(); return START_NOT_STICKY }
        val chatId = intent.getLongExtra(EXTRA_CHAT, 0L)
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "Canal"
        if (chatId == 0L || running) { if (!running) stopSelf(); return START_NOT_STICKY }
        running = true
        state = "Sincronizando $title en segundo plano…"
        notify(state)
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mediatel:sync")
            .apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) }
        Thread({
            try {
                if (!Td.ensure(applicationContext, 60_000))
                    throw Exception("Sin sesión de Telegram")
                val cat = Store.loadCatalog(applicationContext, chatId)
                val n = com.sj1873828.mediatel.Service.syncAll(applicationContext, chatId, cat, true) { s ->
                    state = s; notify(s) }
                Store.saveCatalog(applicationContext, chatId, cat)
                state = com.sj1873828.mediatel.Service.lastSyncInfo.ifEmpty {
                    "Sincronización de $title terminada: $n archivos nuevos" }
            } catch (e: Throwable) {
                state = "Sincronización de $title detenida: ${e.message}. " +
                    "El avance queda guardado; vuelve a sincronizar para seguir."
            }
            notify(state, done = true)
            running = false
            try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (e: Exception) { }
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf()
        }, "mediatel-sync").apply { isDaemon = true; start() }
        return START_NOT_STICKY
    }

    private fun notify(text: String, done: Boolean = false) {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 &&
            manager.getNotificationChannel(CHANNEL_ID) == null)
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, "Sincronización", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        val notif = builder
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("mediatel: sincronizando en segundo plano")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOngoing(!done)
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
        private const val CHANNEL_ID = "sync"
        private const val NOTIFICATION_ID = 4712
        private const val EXTRA_CHAT = "chatId"
        private const val EXTRA_TITLE = "title"
        @Volatile var state: String = ""
        fun start(ctx: Context, chatId: Long, title: String) {
            val intent = Intent(ctx, SyncService::class.java)
                .putExtra(EXTRA_CHAT, chatId).putExtra(EXTRA_TITLE, title)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent)
            else ctx.startService(intent)
        }
    }
}
