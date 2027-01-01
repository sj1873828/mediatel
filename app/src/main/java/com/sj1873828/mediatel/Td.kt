package com.sj1873828.mediatel

import android.content.Context
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

// Cliente TDLib de cuenta propia. Autor: Ángel
object Td {
    @Volatile var authState = "closed"; private set
    @Volatile var lastError = ""; private set
    @Volatile private var client: Client? = null
    private var ctx: Context? = null
    private val waiters = ConcurrentHashMap<Long, CompletableFuture<TdApi.Message>>()
    private val early = ConcurrentHashMap<Long, TdApi.Message>()
    private val earlyErr = ConcurrentHashMap<Long, String>()
    val ready get() = authState == "ready"
    val started get() = client != null

    fun start(context: Context) {
        ctx = context.applicationContext
        if (client != null) return
        authState = "starting"
        client = Client.create({ update -> onUpdate(update) }, { e -> lastError = e.message ?: "$e" }, { e -> lastError = e.message ?: "$e" })
    }
    private fun onUpdate(u: TdApi.Object) {
        when (u) {
            is TdApi.UpdateAuthorizationState -> onAuth(u.authorizationState)
            is TdApi.UpdateMessageSendSucceeded -> {
                val old = u.oldMessageId; val w = waiters.remove(old)
                if (w != null) w.complete(u.message) else early[old] = u.message
            }
            is TdApi.UpdateMessageSendFailed -> {
                val old = u.oldMessageId; val w = waiters.remove(old)
                val msg = u.error?.message ?: "envío fallido"
                if (w != null) w.completeExceptionally(Exception(msg)) else earlyErr[old] = msg
            }
        }
    }
    private fun onAuth(s: TdApi.AuthorizationState) {
        authState = when (s) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> { Thread { sendParams() }.start(); "waitParameters" }
            is TdApi.AuthorizationStateWaitPhoneNumber -> { Thread { try { val c = ctx; if (c != null && Store.secret(c, "phone").isNotEmpty()) submitPhone(Store.secret(c, "phone")) } catch (e: Exception) { lastError = e.message ?: "$e" } }.start(); "waitPhone" }
            is TdApi.AuthorizationStateWaitCode -> "waitCode"
            is TdApi.AuthorizationStateWaitPassword -> "waitPassword"
            is TdApi.AuthorizationStateReady -> { lastError = ""; "ready" }
            is TdApi.AuthorizationStateLoggingOut -> "loggingOut"
            is TdApi.AuthorizationStateClosing, is TdApi.AuthorizationStateClosed -> { client = null; "closed" }
            else -> authState
        }
    }
    private fun sendParams() {
        val c = ctx ?: return
        try {
            val dir = File(c.filesDir, "tdlib").apply { mkdirs() }
            request(TdApi.SetTdlibParameters(false, dir.absolutePath, dir.absolutePath, ByteArray(0),
                true, true, true, false, Store.secret(c, "api_id").toIntOrNull() ?: 0,
                Store.secret(c, "api_hash"), "es", "Android", "", Store.appVersion(c)))
        } catch (e: Exception) { lastError = e.message ?: "$e"; authState = "error" }
    }
    fun request(f: TdApi.Function<*>): TdApi.Object {
        val cur = client ?: throw Exception("Telegram no arrancado")
        val fut = CompletableFuture<TdApi.Object>()
        cur.send(f) { fut.complete(it) }
        val r = fut.get(3, TimeUnit.MINUTES)
        if (r is TdApi.Error) throw Exception("Telegram: ${r.message ?: r.code}")
        return r
    }
    fun ensure(context: Context, timeoutMs: Long = 25_000): Boolean {
        if (ready) return true
        // Cliente cerrado o en error con sesión guardada: se
        // reinicia una vez en vez de decir «inicia sesión» en
        // bucle con la sesión ya iniciada (p. ej. canal nuevo).
        if (client != null && authState in listOf("closed", "error")) { client = null; authState = "closed" }
        start(context)
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) { if (ready) return true; if (authState in listOf("waitCode","waitPassword")) return false; Thread.sleep(200) }
        return ready
    }
    fun submitPhone(phone: String) = request(TdApi.SetAuthenticationPhoneNumber(phone.trim(),
        TdApi.PhoneNumberAuthenticationSettings(false, false, false, false, false, null, emptyArray())))
    fun submitCode(code: String) = request(TdApi.CheckAuthenticationCode(code.trim()))
    fun submitPassword(p: String) = request(TdApi.CheckAuthenticationPassword(p))
    fun close(): Boolean { try { client?.send(TdApi.Close()) { } } catch (e: Exception) { }
        val end = System.currentTimeMillis() + 20_000
        while (client != null && System.currentTimeMillis() < end) Thread.sleep(100)
        val closed = client == null
        if (closed) authState = "closed"
        return closed }
    fun logout() { if (started) request(TdApi.LogOut()) }

    fun listChats(limit: Int): List<Channel> {
        val out = mutableListOf<Channel>()
        try { val me = request(TdApi.GetMe()) as TdApi.User
            val saved = (request(TdApi.CreatePrivateChat(me.id, false)) as TdApi.Chat).id
            out.add(Channel(saved, "Mensajes guardados")) } catch (e: Exception) { }
        try { request(TdApi.LoadChats(TdApi.ChatListMain(), limit)) } catch (e: Exception) { }
        val chats = request(TdApi.GetChats(TdApi.ChatListMain(), limit)) as TdApi.Chats
        for (id in chats.chatIds ?: LongArray(0)) {
            if (out.any { it.chatId == id }) continue
            try { val chat = request(TdApi.GetChat(id)) as TdApi.Chat
                if (chat.type is TdApi.ChatTypeSecret) continue
                val t = chat.title?.trim().orEmpty(); if (t.isNotEmpty()) out.add(Channel(id, t)) } catch (e: Exception) { }
        }
        return out
    }
    data class Sent(val messageId: Long, val chatId: Long, val fileId: String?, val uniqueId: String?)
    fun sendDocument(file: File, chatId: Long,
                     progress: ((Long, Long) -> Unit)? = null): Sent {
        require(file.length() <= 2_000_000_000L) { "Archivo mayor de 2 GB" }
        val content = TdApi.InputMessageDocument(
            TdApi.InputDocument(TdApi.InputFileLocal(file.absolutePath), null, true),
            TdApi.FormattedText("", emptyArray()))
        val sent = request(TdApi.SendMessage(chatId, null, null, null, null, content)) as TdApi.Message
        val temp = sent.id
        // Progreso real de TDLib (uploadedSize del archivo local)
        // para la notificación de subida en segundo plano: sin
        // esto solo se sabía al terminar cada trozo de 75 MB.
        val fileId = fileOf(sent.content)?.id ?: 0
        val msg: TdApi.Message = when {
            early.containsKey(temp) -> early.remove(temp)!!
            earlyErr.containsKey(temp) -> throw Exception("Telegram: ${earlyErr.remove(temp)}")
            else -> { val w = CompletableFuture<TdApi.Message>(); waiters[temp] = w
                val e = early.remove(temp); val err = earlyErr.remove(temp)
                when { e != null -> { waiters.remove(temp); e }
                    err != null -> { waiters.remove(temp); throw Exception("Telegram: $err") }
                    else -> try {
                        val deadline = System.currentTimeMillis() + 90L * 60 * 1000
                        var result: TdApi.Message? = null
                        while (result == null) {
                            result = try { w.get(700, TimeUnit.MILLISECONDS) }
                                catch (ex: java.util.concurrent.TimeoutException) { null }
                            if (result == null) {
                                if (System.currentTimeMillis() > deadline)
                                    throw Exception("Subida sin confirmar en 90 minutos")
                                if (progress != null && fileId != 0) try {
                                    val f = request(TdApi.GetFile(fileId)) as TdApi.File
                                    val total = if (f.expectedSize > 0) f.expectedSize
                                        else if (f.size > 0) f.size else file.length()
                                    progress(f.remote?.uploadedSize ?: 0L, total)
                                } catch (x: Exception) { }
                            }
                        }
                        progress?.invoke(file.length(), file.length())
                        result
                    } catch (ex: Exception) { waiters.remove(temp)
                        if (ex is java.util.concurrent.ExecutionException)
                            throw Exception("Telegram: ${ex.cause?.message ?: ex.message}")
                        throw ex } } }
        }
        val doc = (msg.content as? TdApi.MessageDocument)?.document?.document
        return Sent(msg.id, if (msg.chatId != 0L) msg.chatId else chatId, doc?.remote?.id, doc?.remote?.uniqueId)
    }
    fun deleteMessages(chatId: Long, ids: LongArray) { if (ids.isNotEmpty()) request(TdApi.DeleteMessages(chatId, ids, true)) }
    fun openChat(chatId: Long) {
        // Sin abrir el chat, TDLib puede servir el historial de su
        // caché local sin traer aún los mensajes nuevos de otro
        // dispositivo: al abrir un canal a veces cargaba el wdcat
        // viejo y a veces el actualizado.
        try { request(TdApi.OpenChat(chatId)) } catch (e: Exception) { }
        try { request(TdApi.GetChat(chatId)) } catch (e: Exception) { }
    }
    fun history(chatId: Long, fromId: Long, limit: Int): Array<TdApi.Message> {
        val r = request(TdApi.GetChatHistory(chatId, fromId, 0, limit, false)) as TdApi.Messages
        return r.messages ?: emptyArray()
    }
    fun message(chatId: Long, id: Long) = request(TdApi.GetMessage(chatId, id)) as TdApi.Message
    fun fileOf(content: TdApi.MessageContent?): TdApi.File? = when (content) {
        is TdApi.MessageDocument -> content.document?.document
        is TdApi.MessagePhoto -> content.photo?.sizes?.lastOrNull()?.photo
        is TdApi.MessageVideo -> content.video?.video
        is TdApi.MessageAnimation -> content.animation?.animation
        is TdApi.MessageAudio -> content.audio?.audio
        is TdApi.MessageSticker -> content.sticker?.sticker
        is TdApi.MessageVideoNote -> content.videoNote?.video
        else -> null
    }
    fun downloadWhole(chatId: Long, messageId: Long, progress: ((Long, Long) -> Unit)? = null): File {
        val msg = message(chatId, messageId); val f = fileOf(msg.content) ?: throw Exception("El mensaje no contiene archivo")
        return downloadWholeById(f.id, progress)
    }
    fun downloadWholeById(fileId: Int, progress: ((Long, Long) -> Unit)? = null): File {
        fun done(f: TdApi.File): File? { val p = f.local?.path; if (f.local?.isDownloadingCompleted == true && !p.isNullOrEmpty()) { val x = File(p); if (x.isFile && x.length() > 0) return x }; return null }
        var cur = request(TdApi.GetFile(fileId)) as TdApi.File; done(cur)?.let { return it }
        val total = if (cur.expectedSize > 0) cur.expectedSize else cur.size
        request(TdApi.DownloadFile(fileId, 32, 0, 0, false))
        val end = System.currentTimeMillis() + 90L * 60 * 1000
        while (System.currentTimeMillis() < end) { Thread.sleep(700); cur = request(TdApi.GetFile(fileId)) as TdApi.File
            progress?.invoke(cur.local?.downloadedSize ?: 0, total); done(cur)?.let { return it }
            if (cur.local?.isDownloadingActive != true && cur.local?.canBeDownloaded == true) request(TdApi.DownloadFile(fileId, 32, 0, 0, false)) }
        throw Exception("Descarga sin completar")
    }
    fun fileState(fileId: Int): TdApi.File = request(TdApi.GetFile(fileId)) as TdApi.File
    // Caché de descargas acotada (1.0.38): los trozos que TDLib
    // descarga para el streaming quedaban en el almacenamiento
    // interno sin borrarse (1,5 GB y aviso del sistema). Se pide
    // a TDLib que optimice su almacenamiento hasta el límite de
    // Ajustes (250 MB por defecto): borra lo más antiguo ya
    // reproducido y nunca pasa de ese tamaño. La inmunidad de
    // 60 s protege el trozo que se está reproduciendo ahora.
    fun pruneCache(context: Context) {
        if (!ready) return
        val mb = Store.getInt(context, "cache_limit_mb", 250).coerceIn(50, 8192)
        try {
            request(TdApi.OptimizeStorage(
                mb.toLong() * 1024 * 1024, 0, 0, 60,
                null, longArrayOf(), longArrayOf(), false, 0))
        } catch (e: Exception) { }
    }
    fun deleteDownloaded(fileId: Int) {
        try { request(TdApi.DeleteFile(fileId)) } catch (e: Exception) { }
    }
    // Apunta la ventana de descarga a [offset, offset+limit): TDLib
    // mantiene una sola ventana contigua por archivo.
    fun startDownloadRange(fileId: Int, offset: Long, limit: Long): TdApi.File =
        request(TdApi.DownloadFile(fileId, 32, offset, limit, false)) as TdApi.File
    fun readLocalRange(path: String, offset: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        RandomAccessFile(path, "r").use { it.seek(offset); it.readFully(out) }
        return out
    }
    fun fileRef(chatId: Long, messageId: Long): Pair<Int, Long> {
        val f = fileOf(message(chatId, messageId).content) ?: throw Exception("Sin archivo")
        return f.id to if (f.size > 0) f.size else f.expectedSize
    }
    fun downloadRange(fileId: Int, offset: Long, length: Int): ByteArray {
        val endNeeded = offset + length
        fun ready(f: TdApi.File): String? { val l = f.local ?: return null; val p = l.path?.takeIf { it.isNotEmpty() } ?: return null
            val start = l.downloadOffset; val have = start + l.downloadedPrefixSize
            return if ((l.isDownloadingCompleted || (offset >= start && endNeeded <= have)) && File(p).length() >= endNeeded) p else null }
        var state = request(TdApi.GetFile(fileId)) as TdApi.File
        ready(state)?.let { return readRange(it, offset, length) }
        request(TdApi.DownloadFile(fileId, 32, offset, length.toLong(), false))
        val deadline = System.currentTimeMillis() + 180_000
        while (System.currentTimeMillis() < deadline) { Thread.sleep(250); state = request(TdApi.GetFile(fileId)) as TdApi.File
            ready(state)?.let { return readRange(it, offset, length) }
            if (state.local?.isDownloadingActive != true) request(TdApi.DownloadFile(fileId, 32, offset, length.toLong(), false)) }
        throw Exception("No se pudo descargar el rango")
    }
    private fun readRange(path: String, offset: Long, length: Int): ByteArray {
        val out = ByteArray(length); RandomAccessFile(path, "r").use { it.seek(offset); it.readFully(out) }; return out
    }
}
