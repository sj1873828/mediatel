package com.sj1873828.mediatel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

// Servicio Telegram/wdcat compartido con ytdltel. Autor: Ángel
object Service {
    fun nowIso(): String { val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US); f.timeZone = TimeZone.getTimeZone("UTC"); return f.format(Date()) }
    fun typeOf(name: String, mime: String?): String {
        val n = name.lowercase()
        return when {
            mime?.startsWith("video/") == true || n.substringAfterLast('.', "") in setOf("mp4","mkv","webm","mov","avi","ts","m2ts","mts","mpg","mpeg","wmv","flv","ogv","f4v","vob","asf","rm","rmvb","divx","3g2") -> "video"
            mime?.startsWith("audio/") == true || n.substringAfterLast('.', "") in setOf("mp3","flac","ogg","opus","m4a","aac","wav","oga","mka","wma","aif","aiff","amr","awb") -> "audio"
            mime?.startsWith("image/") == true || n.substringAfterLast('.', "") in setOf("jpg","jpeg","png","webp","gif","bmp","heic","heif") -> "image"
            else -> "other"
        }
    }
    private fun docName(c: TdApi.MessageContent?): String? = when (c) {
        is TdApi.MessageDocument -> c.document?.fileName
        is TdApi.MessageVideo -> c.video?.fileName
        is TdApi.MessageAudio -> c.audio?.fileName
        is TdApi.MessageAnimation -> c.animation?.fileName
        else -> null
    }
    private fun caption(c: TdApi.MessageContent?): String = when (c) {
        is TdApi.MessageDocument -> c.caption?.text ?: ""
        is TdApi.MessageVideo -> c.caption?.text ?: ""
        is TdApi.MessageAudio -> c.caption?.text ?: ""
        is TdApi.MessagePhoto -> c.caption?.text ?: ""
        else -> ""
    }

    // Busca wdcat.bin en el historial y devuelve el de mayor revisión.
    fun fetchCatalog(ctx: Context, chatId: Long): Catalog? {
        val password = Store.secret(ctx, "encryption_password")
        var best: Catalog? = null; var from = 0L; var scanned = 0
        while (scanned < 2000) {
            val msgs = Td.history(chatId, from, 100); if (msgs.isEmpty()) break
            for (m in msgs) {
                scanned++; from = m.id
                if (docName(m.content) == "wdcat.bin") {
                    try { val f = Td.downloadWhole(chatId, m.id)
                        val cat = Catalog.parse(Crypto.wdcatDecode(f.readBytes(), password))
                        if (best == null || cat.revision > best!!.revision ||
                            (cat.revision == best!!.revision && cat.updatedAt > best!!.updatedAt)) best = cat
                    } catch (e: Exception) { }
                }
            }
            if (msgs.size < 100) break
        }
        return best
    }
    fun loadChannel(ctx: Context, chatId: Long): Catalog {
        val local = Store.loadCatalog(ctx, chatId)
        val remote = try { fetchCatalog(ctx, chatId) } catch (e: Exception) { null }
        val chosen = when {
            remote == null -> local
            remote.revision >= local.revision -> remote
            else -> local
        }
        Store.saveCatalog(ctx, chatId, chosen); return chosen
    }
    // Sube wdcat.bin nuevo, borra versiones anteriores y copia a WebDAV si está configurado.
    fun pushCatalog(ctx: Context, chatId: Long, cat: Catalog) {
        cat.revision += 1; cat.updatedAt = nowIso()
        val password = Store.secret(ctx, "encryption_password")
        val bytes = Crypto.wdcatEncode(cat.json(), password)
        val tmp = File(ctx.cacheDir, "wdcat.bin"); tmp.writeBytes(bytes)
        val oldIds = mutableListOf<Long>(); var from = 0L; var scanned = 0
        try { while (scanned < 2000) { val msgs = Td.history(chatId, from, 100); if (msgs.isEmpty()) break
            for (m in msgs) { scanned++; from = m.id; if (docName(m.content) == "wdcat.bin") oldIds.add(m.id) }
            if (msgs.size < 100) break } } catch (e: Exception) { }
        Td.sendDocument(tmp, chatId)
        try { Td.deleteMessages(chatId, oldIds.toLongArray()) } catch (e: Exception) { }
        Store.saveCatalog(ctx, chatId, cat)
        webdavPut(ctx, chatId, bytes)
    }
    private fun webdavName(ctx: Context, chatId: Long): String {
        val first = Store.channels(ctx).firstOrNull()?.chatId
        return if (chatId == first) "wdcat.bin" else "wdcat-$chatId.bin"
    }
    private fun webdavConn(ctx: Context, name: String, method: String): HttpURLConnection? {
        val base = Store.get(ctx, "webdav_url").trim(); if (base.isEmpty()) return null
        val url = URL(base.trimEnd('/') + "/" + name)
        val c = url.openConnection() as HttpURLConnection; c.requestMethod = method
        val user = Store.get(ctx, "webdav_user"); val pass = Store.secret(ctx, "webdav_password")
        if (user.isNotEmpty()) c.setRequestProperty("Authorization", "Basic " + Base64.encodeToString("$user:$pass".toByteArray(), Base64.NO_WRAP))
        c.connectTimeout = 15000; c.readTimeout = 60000; return c
    }
    fun webdavPut(ctx: Context, chatId: Long, bytes: ByteArray) {
        try { val c = webdavConn(ctx, webdavName(ctx, chatId), "PUT") ?: return
            c.doOutput = true; c.outputStream.use { it.write(bytes) }; c.responseCode; c.disconnect() } catch (e: Exception) { }
    }
    fun webdavRestore(ctx: Context, chatId: Long): Catalog? {
        val c = webdavConn(ctx, webdavName(ctx, chatId), "GET") ?: return null
        if (c.responseCode !in 200..299) return null
        val bytes = c.inputStream.readBytes(); c.disconnect()
        val cat = Catalog.parse(Crypto.wdcatDecode(bytes, Store.secret(ctx, "encryption_password")))
        Store.saveCatalog(ctx, chatId, cat); return cat
    }

    fun coverBitmap(file: File, type: String, captureSec: Int): Bitmap? {
        return try {
            when (type) {
                "image" -> BitmapFactory.decodeFile(file.absolutePath)
                "video", "audio" -> { val r = MediaMetadataRetriever(); r.setDataSource(file.absolutePath)
                    val embedded = r.embeddedPicture
                    val bmp = if (embedded != null) BitmapFactory.decodeByteArray(embedded, 0, embedded.size) else {
                        val durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                        var atMs = captureSec * 1000L
                        if (durMs > 0 && atMs >= durMs) atMs = maxOf(0, durMs / 2)
                        r.getFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }; r.release(); bmp }
                else -> null
            }
        } catch (e: Exception) { null }
    }
    fun coverB64(bmp: Bitmap?, width: Int): String? {
        if (bmp == null) return null
        val h = maxOf(1, bmp.height * width / maxOf(1, bmp.width))
        val scaled = Bitmap.createScaledBitmap(bmp, width, h, true)
        val out = ByteArrayOutputStream()
        val fmt = if (android.os.Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        scaled.compress(fmt, 80, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
    fun durationOf(file: File): Long = try { val r = MediaMetadataRetriever(); r.setDataSource(file.absolutePath)
        val d = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) / 1000; r.release(); d } catch (e: Exception) { 0 }

    data class Picked(val uri: Uri, val name: String, val size: Long, val mime: String?)
    fun picked(ctx: Context, uri: Uri): Picked {
        var name = "archivo"; var size = 0L
        ctx.contentResolver.query(uri, null, null, null, null)?.use { cur ->
            if (cur.moveToFirst()) { val ni = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME); val si = cur.getColumnIndex(OpenableColumns.SIZE)
                if (ni >= 0) name = cur.getString(ni) ?: name; if (si >= 0) size = cur.getLong(si) } }
        return Picked(uri, name, size, ctx.contentResolver.getType(uri))
    }
    fun copyToCache(ctx: Context, p: Picked): File {
        val f = File(ctx.cacheDir, "up-${System.currentTimeMillis()}-${p.name.replace(Regex("[^A-Za-z0-9._-]"), "_")}")
        ctx.contentResolver.openInputStream(p.uri)?.use { input -> f.outputStream().use { input.copyTo(it) } }
            ?: throw Exception("No se pudo leer ${p.name}")
        return f
    }

    // Sube un archivo local troceado/cifrado según ajustes y actualiza wdcat.
    fun upload(ctx: Context, chatId: Long, cat: Catalog, local: File, displayName: String, mime: String?,
               progress: (String) -> Unit): Entry {
        val type = typeOf(displayName, mime)
        val encrypt = Store.getBool(ctx, "encrypt", true)
        val password = Store.secret(ctx, "encryption_password")
        require(!encrypt || password.isNotEmpty()) { "Falta la contraseña de cifrado en Ajustes" }
        val chunkMb = Store.getInt(ctx, "chunk_mb", 1).coerceIn(1, 1900)
        val chunkBytes = chunkMb.toLong() * 1024 * 1024
        val captureSec = Store.getInt(ctx, "capture_sec", 30)
        val bmp = coverBitmap(local, type, captureSec)
        val entry = Entry(id = UUID.randomUUID().toString(), title = displayName, type = type,
            durationSec = durationOf(local), size = local.length(), uploadedAt = nowIso(), encrypted = encrypt,
            chunkMb = chunkMb, mimeType = mime, chatId = chatId, streaming = type in listOf("video", "audio"),
            coverSmall = coverB64(bmp, 320), coverNormal = coverB64(bmp, 720))
        // Preview primero (cifrada en WDF1 si toca).
        if (bmp != null) {
            try { val pf = File(ctx.cacheDir, if (encrypt) "preview.bin" else "preview.jpg")
                val out = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
                if (encrypt) pf.writeBytes(Crypto.encrypt1(out.toByteArray(), password)) else pf.writeBytes(out.toByteArray())
                entry.previewMessageId = Td.sendDocument(pf, chatId).messageId } catch (e: Exception) { }
        }
        val sentIds = mutableListOf<Long>()
        try {
            val total = local.length(); val partsCount = if (total <= chunkBytes) 1 else ((total + chunkBytes - 1) / chunkBytes).toInt()
            entry.format = if (partsCount > 1) "PARTS" else if (encrypt && entry.streaming) "WDF2" else if (encrypt) "WDF1" else null
            java.io.RandomAccessFile(local, "r").use { raf ->
                for (idx in 0 until partsCount) {
                    progress("Subiendo $displayName: trozo ${idx + 1} de $partsCount")
                    val len = minOf(chunkBytes, total - idx * chunkBytes)
                    val plain = File(ctx.cacheDir, "part-plain"); plain.outputStream().use { out ->
                        val buf = ByteArray(1024 * 1024); var left = len; raf.seek(idx * chunkBytes)
                        while (left > 0) { val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n <= 0) break; out.write(buf, 0, n); left -= n } }
                    val toSend: File; val remoteName: String; val fmt: String?
                    if (encrypt) {
                        remoteName = UUID.randomUUID().toString().replace("-", "") + ".bin"
                        toSend = File(ctx.cacheDir, remoteName)
                        if (entry.streaming) { fmt = "WDF2"; plain.inputStream().use { i -> toSend.outputStream().use { o -> Crypto.encrypt2(i, o, len, password) } } }
                        else { fmt = "WDF1"; Crypto.encryptFile1(plain, toSend, password) }
                    } else {
                        fmt = null
                        remoteName = if (partsCount > 1) "$displayName.part%03d".format(idx + 1) else displayName
                        toSend = File(ctx.cacheDir, remoteName.replace(Regex("[^A-Za-z0-9._-]"), "_")); plain.copyTo(toSend, overwrite = true)
                    }
                    val sent = Td.sendDocument(toSend, chatId); sentIds.add(sent.messageId)
                    entry.parts.add(Part(sent.messageId, sent.fileId, sent.uniqueId, remoteName, len, toSend.length(), fmt))
                    if (idx == 0) entry.originalMessageId = sent.messageId
                }
            }
        } catch (e: Exception) {
            try { Td.deleteMessages(chatId, (sentIds + listOf(entry.previewMessageId)).filter { it != 0L }.toLongArray()) } catch (x: Exception) { }
            throw e
        }
        cat.entries.add(entry)
        pushCatalog(ctx, chatId, cat)
        return entry
    }

    fun deleteEntries(ctx: Context, chatId: Long, cat: Catalog, ids: Set<String>): Pair<Int, Int> {
        var ok = 0; var fail = 0
        for (e in cat.entries.filter { it.id in ids }) {
            try { val msgIds = (e.parts.map { it.messageId } + listOf(e.previewMessageId, e.originalMessageId)).filter { it != 0L }.distinct()
                Td.deleteMessages(chatId, msgIds.toLongArray())
                cat.entries.remove(e); cat.playlists.forEach { it.entryIds.remove(e.id) }; ok++
            } catch (x: Exception) { fail++ }
        }
        if (ok > 0) pushCatalog(ctx, chatId, cat)
        return ok to fail
    }

    // Reconstruye el archivo completo en destino.
    fun downloadEntry(ctx: Context, chatId: Long, e: Entry, destDir: File, progress: (String) -> Unit): File {
        destDir.mkdirs(); val dest = File(destDir, e.title.replace(Regex("[/\\\\]"), "_"))
        val password = Store.secret(ctx, "encryption_password")
        dest.outputStream().use { out ->
            if (e.parts.isEmpty()) {
                val f = Td.downloadWhole(chatId, e.originalMessageId) { a, b -> progress("Descargando ${e.title}: $a/$b") }
                writeDecoded(f, e.format, password, out)
            } else for ((i, p) in e.parts.withIndex()) {
                progress("Descargando ${e.title}: trozo ${i + 1} de ${e.parts.size}")
                val f = Td.downloadWhole(chatId, p.messageId)
                writeDecoded(f, p.format ?: e.format, password, out)
            }
        }
        if (e.size > 0 && dest.length() != e.size) progress("Aviso: tamaño descargado ${dest.length()} ≠ ${e.size}")
        return dest
    }
    private fun writeDecoded(f: File, format: String?, password: String, out: java.io.OutputStream) {
        val head = ByteArray(4); f.inputStream().use { it.read(head) }
        when {
            Crypto.isWdf2(head) -> { val tmp = File.createTempFile("dec", ".bin"); Crypto.decrypt2File(f, tmp, password); tmp.inputStream().use { it.copyTo(out) }; tmp.delete() }
            Crypto.isWdf1(head) -> out.write(Crypto.decrypt1(f.readBytes(), password))
            else -> f.inputStream().use { it.copyTo(out) }
        }
    }
    fun downloadGroup(ctx: Context, chatId: Long, cat: Catalog, groupId: String, progress: (String) -> Unit): File {
        val members = cat.entries.filter { it.groupId == groupId }
        require(members.isNotEmpty()) { "Grupo vacío" }
        val name = (members.first().groupTitle ?: "grupo").replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().ifEmpty { "grupo" }
        val dir = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), name)
        dir.mkdirs()
        members.first().coverNormal?.let { try { File(dir, "portada.webp").writeBytes(Base64.decode(it, Base64.NO_WRAP)) } catch (e: Exception) { } }
        for (e in members) downloadEntry(ctx, chatId, e, dir, progress)
        return dir
    }

    // Sincronizar en abierto: cataloga lo sin cifrar no catalogado.
    fun syncOpen(ctx: Context, chatId: Long, cat: Catalog, firstImageCover: Boolean, progress: (String) -> Unit): Int {
        val known = cat.entries.flatMap { e -> e.parts.map { it.messageId } + listOf(e.originalMessageId, e.previewMessageId) }.toSet()
        val msgs = mutableListOf<TdApi.Message>(); var from = 0L
        while (msgs.size < 2000) { val batch = Td.history(chatId, from, 100); if (batch.isEmpty()) break
            msgs.addAll(batch); from = batch.last().id; if (batch.size < 100) break }
        msgs.reverse() // orden cronológico
        var added = 0; var groupId: String? = null; var groupTitle: String? = null
        var groupSmall: String? = null; var groupNormal: String? = null
        for (m in msgs) {
            if (m.id in known) continue
            val name = docName(m.content); if (name == "wdcat.bin") continue
            val file = Td.fileOf(m.content) ?: continue
            val cap = caption(m.content).trim()
            val isImage = m.content is TdApi.MessagePhoto || typeOf(name ?: "", null) == "image"
            if (firstImageCover && isImage) {
                groupId = UUID.randomUUID().toString()
                groupTitle = cap.ifEmpty { name?.substringBeforeLast('.') ?: "Grupo" }
                try { val f = Td.downloadWhole(chatId, m.id); val bmp = BitmapFactory.decodeFile(f.absolutePath)
                    groupSmall = coverB64(bmp, 320); groupNormal = coverB64(bmp, 720) } catch (e: Exception) { groupSmall = null; groupNormal = null }
                continue
            }
            val title = cap.ifEmpty { name ?: "Archivo ${m.id}" }
            val type = typeOf(name ?: title, null)
            var small: String? = null; var normal: String? = null
            // Miniatura de Telegram si existe.
            try { val thumb = when (val c = m.content) {
                    is TdApi.MessageVideo -> c.video?.thumbnail?.file
                    is TdApi.MessageDocument -> c.document?.thumbnail?.file
                    is TdApi.MessageAudio -> c.audio?.albumCoverThumbnail?.file
                    else -> null }
                if (thumb != null) { val f = Td.downloadWholeById(thumb.id); val bmp = BitmapFactory.decodeFile(f.absolutePath)
                    small = coverB64(bmp, 320); normal = coverB64(bmp, 720) }
            } catch (e: Exception) { }
            if (firstImageCover && groupId != null) { small = groupSmall; normal = groupNormal }
            val size = if (file.size > 0) file.size else file.expectedSize
            val dur = when (val c = m.content) { is TdApi.MessageVideo -> c.video?.duration?.toLong() ?: 0
                is TdApi.MessageAudio -> c.audio?.duration?.toLong() ?: 0; else -> 0 }
            cat.entries.add(Entry(id = UUID.randomUUID().toString(), title = title, type = type, durationSec = dur,
                size = size, uploadedAt = nowIso(), encrypted = false, chatId = chatId, streaming = type in listOf("video", "audio"),
                originalMessageId = m.id, parts = mutableListOf(Part(m.id, file.remote?.id, file.remote?.uniqueId, name, size, size, null)),
                coverSmall = small, coverNormal = normal,
                groupId = if (firstImageCover) groupId else null, groupTitle = if (firstImageCover) groupTitle else null))
            added++; progress("Sincronizando: $added añadidos")
        }
        if (added > 0) pushCatalog(ctx, chatId, cat)
        return added
    }

    fun fetchPreview(ctx: Context, chatId: Long, e: Entry): Boolean {
        val password = Store.secret(ctx, "encryption_password")
        // 1) mensaje preview o miniatura
        try {
            if (e.previewMessageId != 0L) { val f = Td.downloadWhole(chatId, e.previewMessageId)
                val head = ByteArray(4); f.inputStream().use { it.read(head) }
                val bytes = if (Crypto.isWdf1(head)) Crypto.decrypt1(f.readBytes(), password) else f.readBytes()
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bmp != null) { e.coverSmall = coverB64(bmp, 320); e.coverNormal = coverB64(bmp, 720); return true } }
        } catch (x: Exception) { }
        // 2) captura en el segundo configurado (descarga si es razonable)
        if (e.size in 1..80_000_000) {
            val tmpDir = File(ctx.cacheDir, "preview"); val f = downloadEntry(ctx, chatId, e, tmpDir) { }
            val bmp = coverBitmap(f, e.type, Store.getInt(ctx, "capture_sec", 30))
            if (bmp != null) { e.coverSmall = coverB64(bmp, 320); e.coverNormal = coverB64(bmp, 720); return true }
        }
        return false
    }

    // Copia .wdfotos: zip cifrado WDF1 con meta.json + sesión TDLib.
    fun exportBackup(ctx: Context, password: String): ByteArray {
        val was = Td.started; if (was) Td.close()
        try {
            val zipOut = ByteArrayOutputStream()
            ZipOutputStream(zipOut).use { zip ->
                val prefs = JSONObject(); val secure = JSONObject()
                fun pref(k: String, v: Any) { prefs.put(k, JSONObject().put("t", when (v) { is Boolean -> "b"; is Int, is Long -> "i"; else -> "s" }).put("v", v)) }
                val first = Store.channels(ctx).firstOrNull()
                pref("wd_telegram_target_chat_id", first?.chatId?.toString() ?: "")
                pref("wd_telegram_target_chat_title", first?.title ?: "")
                pref("wd_telegram_encrypt", Store.getBool(ctx, "encrypt", true))
                pref("mediatel_channels", JSONArray().apply { Store.channels(ctx).forEach { put(JSONObject().put("chatId", it.chatId).put("title", it.title)) } }.toString())
                pref("mediatel_chunk_mb", Store.getInt(ctx, "chunk_mb", 1))
                pref("mediatel_capture_sec", Store.getInt(ctx, "capture_sec", 30))
                for ((k, storeKey) in mapOf("telegram_bot_token" to "bot_token", "telegram_api_id" to "api_id",
                    "telegram_api_hash" to "api_hash", "telegram_phone" to "phone", "encryption_password_secure" to "encryption_password")) {
                    val v = Store.secret(ctx, storeKey); if (v.isNotEmpty()) secure.put(k, v) }
                val meta = JSONObject().put("app", "mediatel").put("kind", "backup").put("version", 1)
                    .put("appVersion", "1.0.0").put("prefs", prefs).put("secure", secure)
                zip.putNextEntry(ZipEntry("meta.json")); zip.write(meta.toString().toByteArray()); zip.closeEntry()
                val dir = File(ctx.filesDir, "tdlib")
                if (dir.exists()) dir.walkTopDown().filter { it.isFile }.forEach { f ->
                    zip.putNextEntry(ZipEntry("tdlib/" + f.relativeTo(dir).path)); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry() }
            }
            return Crypto.encrypt1(zipOut.toByteArray(), password)
        } finally { if (was) Td.start(ctx) }
    }
    fun importBackup(ctx: Context, data: ByteArray, password: String) {
        val zipBytes = Crypto.decrypt1(data, password)
        Td.close()
        ZipInputStream(zipBytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val bytes = zip.readBytes()
                when {
                    entry.name == "meta.json" -> {
                        val meta = JSONObject(String(bytes, Charsets.UTF_8))
                        val secure = meta.optJSONObject("secure")
                        if (secure != null) for ((k, storeKey) in mapOf("telegram_bot_token" to "bot_token", "telegram_api_id" to "api_id",
                            "telegram_api_hash" to "api_hash", "telegram_phone" to "phone", "encryption_password_secure" to "encryption_password")) {
                            val v = secure.optString(k); if (v.isNotEmpty()) Store.putSecret(ctx, storeKey, v) }
                        val prefs = meta.optJSONObject("prefs")
                        if (prefs != null) {
                            prefs.optJSONObject("wd_telegram_encrypt")?.let { Store.putBool(ctx, "encrypt", it.optBoolean("v", true)) }
                            prefs.optJSONObject("mediatel_chunk_mb")?.let { Store.putInt(ctx, "chunk_mb", it.optInt("v", 1)) }
                            prefs.optJSONObject("mediatel_capture_sec")?.let { Store.putInt(ctx, "capture_sec", it.optInt("v", 30)) }
                            val chans = prefs.optJSONObject("mediatel_channels")?.optString("v")
                            if (!chans.isNullOrEmpty()) { val a = JSONArray(chans); val list = mutableListOf<Channel>()
                                for (i in 0 until a.length()) { val o = a.getJSONObject(i); list.add(Channel(o.getLong("chatId"), o.optString("title"))) }
                                if (list.isNotEmpty()) Store.saveChannels(ctx, list) }
                            else { val id = prefs.optJSONObject("wd_telegram_target_chat_id")?.optString("v")?.toLongOrNull()
                                val title = prefs.optJSONObject("wd_telegram_target_chat_title")?.optString("v") ?: "Canal"
                                if (id != null && id != 0L) Store.saveChannels(ctx, listOf(Channel(id, title))) }
                        }
                    }
                    entry.name.startsWith("tdlib/") && !entry.isDirectory -> {
                        val dest = File(ctx.filesDir, entry.name); dest.parentFile?.mkdirs(); dest.writeBytes(bytes) }
                }
                entry = zip.nextEntry
            }
        }
        Td.start(ctx)
    }
}
