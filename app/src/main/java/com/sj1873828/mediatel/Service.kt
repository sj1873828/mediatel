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

    // Último error al buscar wdcat.bin, para mostrarlo en pantalla
    // en lugar de fallar en silencio con el catálogo local sin portadas.
    @Volatile var lastCatalogError = ""
    @Volatile var lastCatalogFound = 0
    @Volatile var lastCatalogCreated = false
    @Volatile var lastSyncInfo = ""
    fun maxSync(ctx: Context, chatId: Long): Int =
        (Store.channels(ctx).find { it.chatId == chatId }?.maxSync ?: 1000).coerceIn(10, 100000)
    data class DeadFile(val messageId: Long, val name: String, val size: Long, val date: String)
    // Busca wdcat.bin en el historial y devuelve el de mayor revisión.
    fun fetchCatalog(ctx: Context, chatId: Long): Catalog? {
        val password = Store.effectivePassword(ctx, chatId)
        var best: Catalog? = null; var from = 0L; var scanned = 0; var found = 0
        lastCatalogError = ""; lastCatalogCreated = false
        while (scanned < maxSync(ctx, chatId)) {
            val msgs = Td.history(chatId, from, 100); if (msgs.isEmpty()) break
            for (m in msgs) {
                scanned++; from = m.id
                val name = docName(m.content)?.trim()?.lowercase()
                if (name == "wdcat.bin" || caption(m.content).trim().lowercase() == "wdcat.bin") {
                    found++
                    try { val f = Td.downloadWhole(chatId, m.id)
                        val cat = Catalog.parse(Crypto.wdcatDecode(f.readBytes(), password))
                        if (best == null || cat.revision > best!!.revision ||
                            (cat.revision == best!!.revision && cat.updatedAt > best!!.updatedAt)) best = cat
                    } catch (e: Exception) {
                        lastCatalogError = if (password.isEmpty())
                            "Hay wdcat.bin en el canal pero falta la contraseña de cifrado (la propia del canal o la general) en Ajustes"
                        else "No se pudo descifrar wdcat.bin: revisa la contraseña de este canal en Ajustes (${e.message})"
                    }
                }
            }
            if (msgs.size < 100) break
        }
        lastCatalogFound = found
        return best
    }
    // Fusiona el wdcat remoto con el catálogo local (p. ej. el
    // histórico importado de la copia mediatel/.wdfotos, que no trae
    // portadas): manda el remoto, se conservan fichas solo locales
    // y las portadas/favoritos/posición se completan de ambos lados.
    fun loadChannel(ctx: Context, chatId: Long): Catalog {
        val local = Store.loadCatalog(ctx, chatId)
        val remote = try { fetchCatalog(ctx, chatId) } catch (e: Exception) {
            lastCatalogError = "Error buscando wdcat.bin: ${e.message}"; null }
        if (remote == null) {
            // Canal nuevo sin wdcat.bin: no es un error. Se crea el
            // catálogo (vacío, o con las fichas locales que hubiera)
            // y al sincronizar/subir se irá modificando.
            if (lastCatalogFound == 0 && lastCatalogError.isEmpty()) {
                try { pushCatalog(ctx, chatId, local); lastCatalogCreated = true
                    lastCatalogError = "Canal nuevo: wdcat.bin creado. Sincroniza o sube archivos y se irá llenando."
                } catch (e: Exception) {
                    lastCatalogError = "Canal nuevo sin wdcat.bin todavía (no se pudo crear: ${e.message}). " +
                        "Puedes sincronizar o subir archivos igualmente." }
            }
            return local
        }
        val merged = mergeCatalogs(local, remote)
        Store.saveCatalog(ctx, chatId, merged); return merged
    }
    // Fusión wdcat: manda el remoto; se conservan fichas solo
    // locales, portadas, favoritos y posición de ambos lados.
    fun mergeCatalogs(local: Catalog, remote: Catalog): Catalog {
        val byId = LinkedHashMap<String, Entry>()
        for (e in local.entries) byId[e.id] = e
        for (e in remote.entries) {
            val old = byId[e.id]
            if (old != null) {
                if (e.coverSmall == null) e.coverSmall = old.coverSmall
                if (e.coverNormal == null) e.coverNormal = old.coverNormal
                // Último reproducido: manda el lado más reciente y
                // su posición; sin ese dato, la posición mayor.
                if (old.lastPlayedAt > e.lastPlayedAt) {
                    e.lastPlayedAt = old.lastPlayedAt; e.positionSec = old.positionSec
                } else if (e.lastPlayedAt.isEmpty() && old.positionSec > e.positionSec)
                    e.positionSec = old.positionSec
                if (old.favorite) e.favorite = true
            }
            byId[e.id] = e
        }
        val src = if (remote.revision >= local.revision) remote else local
        return Catalog(maxOf(remote.revision, local.revision),
            maxOf(remote.updatedAt, local.updatedAt), byId.values.toMutableList(),
            if (remote.playlists.isNotEmpty()) remote.playlists else local.playlists,
            src.syncCursor, src.syncScanned, src.syncComplete,
            src.syncGroupId, src.syncGroupTitle, src.syncGroupSmall, src.syncGroupNormal)
    }
    // «Actualizar»: relee wdcat.bin remoto ignorando la caché local
    // (p. ej. tras subir desde otro dispositivo), fusiona sin perder
    // favoritos/posición y repinta. Si no hay wdcat o no descifra,
    // error claro y el catálogo local queda intacto (no se crea nada).
    fun refreshChannel(ctx: Context, chatId: Long): String {
        val local = Store.loadCatalog(ctx, chatId)
        val before = local.entries.map { it.id }.toSet()
        val remote = try { fetchCatalog(ctx, chatId) } catch (e: Exception) {
            throw Exception("No se pudo leer wdcat.bin del canal: ${e.message}. Se mantiene la galería local.") }
        if (remote == null) throw Exception(
            if (lastCatalogFound == 0) "Este canal aún no tiene wdcat.bin: sube un archivo o sincroniza para crearlo. Se mantiene la galería local."
            else (lastCatalogError.ifEmpty { "No se pudo descifrar wdcat.bin: revisa la contraseña de este canal en Ajustes" }) +
                ". Se mantiene la galería local.")
        val merged = mergeCatalogs(local, remote)
        Store.saveCatalog(ctx, chatId, merged)
        val nuevas = remote.entries.count { it.id !in before }
        return "Actualizado desde wdcat.bin: ${merged.entries.size} fichas en total, $nuevas nueva(s)."
    }
    // Botón de Ajustes «Crear wdcat vacío»: solo si no existe;
    // si ya hay uno, no lo pisa y lo dice.
    fun createWdcatIfMissing(ctx: Context, chatId: Long): String {
        val remote = fetchCatalog(ctx, chatId)
        if (remote != null || lastCatalogFound > 0)
            return "Este canal ya tiene wdcat.bin (${remote?.entries?.size ?: 0} fichas): no se ha tocado."
        val local = Store.loadCatalog(ctx, chatId)
        pushCatalog(ctx, chatId, local); lastCatalogCreated = true
        return "wdcat.bin vacío creado en el canal. Ya puedes subir archivos o sincronizar."
    }
    // Sube wdcat.bin nuevo, borra versiones anteriores y copia a WebDAV si está configurado.
    fun pushCatalog(ctx: Context, chatId: Long, cat: Catalog) {
        cat.revision += 1; cat.updatedAt = nowIso()
        val password = Store.effectivePassword(ctx, chatId)
        val bytes = Crypto.wdcatEncode(cat.json(), password)
        val tmp = File(ctx.cacheDir, "wdcat.bin"); tmp.writeBytes(bytes)
        val oldIds = mutableListOf<Long>(); var from = 0L; var scanned = 0
        try { while (scanned < maxSync(ctx, chatId)) { val msgs = Td.history(chatId, from, 100); if (msgs.isEmpty()) break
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
        val cat = Catalog.parse(Crypto.wdcatDecode(bytes, Store.effectivePassword(ctx, chatId)))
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
        val password = Store.effectivePassword(ctx, chatId)
        require(!encrypt || password.isNotEmpty()) { "Falta la contraseña de cifrado de este canal (propia o general) en Ajustes" }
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
                    // Porcentaje con Long: el total puede superar 2 GiB,
                    // el límite de Telegram es por trozo, no del original.
                    val pct = if (total > 0) (idx.toLong() * chunkBytes * 100 / total) else 100
                    progress("Subiendo $displayName: trozo ${idx + 1} de $partsCount · $pct %")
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
        // Canal Multimedia: la primera imagen abre grupo y es la
        // portada; los archivos siguientes (vídeo, audio, ebook o
        // cualquiera, cifrados o no) entran en ese grupo con esa
        // portada, hasta que otra imagen abra el siguiente grupo.
        val channelType = Store.channels(ctx).find { it.chatId == chatId }?.typeFilter
        if (channelType == "multimedia") {
            if (type == "image") {
                entry.groupId = UUID.randomUUID().toString()
                entry.groupTitle = displayName.substringBeforeLast('.')
            } else {
                val last = cat.entries.lastOrNull { it.groupId != null }
                if (last != null) {
                    entry.groupId = last.groupId; entry.groupTitle = last.groupTitle
                    if (last.coverSmall != null) entry.coverSmall = last.coverSmall
                    if (last.coverNormal != null) entry.coverNormal = last.coverNormal
                } else {
                    entry.groupId = UUID.randomUUID().toString()
                    entry.groupTitle = displayName.substringBeforeLast('.')
                }
            }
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
        val password = Store.effectivePassword(ctx, chatId)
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
        var members = cat.entries.filter { it.groupId == groupId }
        if (members.isEmpty()) {
            // Grupo derivado de la secuencia (sin groupId en wdcat):
            // la clave es «portada-<id de la imagen>» y el grupo son
            // los archivos siguientes hasta la próxima imagen.
            val headId = groupId.removePrefix("portada-")
            val start = cat.entries.indexOfFirst { it.id == headId }
            if (start >= 0) {
                members = mutableListOf(cat.entries[start])
                for (e in cat.entries.drop(start + 1)) {
                    if (typeOf(e.title, e.mimeType) == "image" || e.type == "image") break
                    members.add(e)
                }
            }
        }
        require(members.isNotEmpty()) { "Grupo vacío" }
        val name = (members.first().groupTitle
            ?: members.first().title.substringBeforeLast('.')).replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().ifEmpty { "grupo" }
        val dir = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), name)
        dir.mkdirs()
        members.first().coverNormal?.let { try { File(dir, "portada.webp").writeBytes(Base64.decode(it, Base64.NO_WRAP)) } catch (e: Exception) { } }
        for (e in members) downloadEntry(ctx, chatId, e, dir, progress)
        return dir
    }

    // Sincronizar en abierto por tandas: como máximo
    // «Número máximo de sincronizados» mensajes por vez (defecto
    // 1000, para evitar baneos en canales enormes). El avance
    // (cursor = mensaje más antiguo procesado) se guarda en el
    // wdcat y la siguiente sincronización continúa desde ahí;
    // lo ya indexado se reconoce por su mensaje y no se rehace.
    fun syncOpen(ctx: Context, chatId: Long, cat: Catalog, firstImageCoverIn: Boolean, progress: (String) -> Unit): Int {
        val firstImageCover = firstImageCoverIn ||
            Store.channels(ctx).find { it.chatId == chatId }?.typeFilter == "multimedia"
        val limit = maxSync(ctx, chatId)
        val known = cat.entries.flatMap { e -> e.parts.map { it.messageId } + listOf(e.originalMessageId, e.previewMessageId) }.toSet()
        val knownByMsg = HashMap<Long, Entry>()
        for (e in cat.entries) { knownByMsg[e.originalMessageId] = e
            for (part in e.parts) knownByMsg[part.messageId] = e }
        val msgs = mutableListOf<TdApi.Message>()
        var from = cat.syncCursor
        while (msgs.size < limit) {
            val batch = Td.history(chatId, from, minOf(100, limit - msgs.size))
            // TDLib puede repetir el mensaje cursor: fuera duplicados.
            val fresh = batch.filter { m -> msgs.none { it.id == m.id } && m.id != cat.syncCursor }
            if (fresh.isEmpty()) break
            msgs.addAll(fresh); from = fresh.last().id
            if (batch.size < 100) break
        }
        val reachedEnd = msgs.size < limit
        msgs.reverse() // orden cronológico dentro de la tanda
        var added = 0
        var groupId: String? = cat.syncGroupId; var groupTitle: String? = cat.syncGroupTitle
        var groupSmall: String? = cat.syncGroupSmall; var groupNormal: String? = cat.syncGroupNormal
        for (m in msgs) {
            if (m.id in known) {
                val ke = knownByMsg[m.id]
                if (firstImageCover && ke?.groupId != null) {
                    groupId = ke.groupId; groupTitle = ke.groupTitle
                    groupSmall = ke.coverSmall; groupNormal = ke.coverNormal
                }
                continue
            }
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
            // Trozos cifrados huérfanos no se indexan: son archivos
            // muertos (se buscan desde ⋮), no fichas sin sentido.
            if (isDeadName(name)) continue
            val title = cap.ifEmpty { name ?: "Archivo ${m.id}" }
            val type = typeOf(name ?: title, null)
            var small: String? = null; var normal: String? = null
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
            added++; progress("Sincronizando: $added añadidos (${msgs.size} mensajes en esta tanda)")
        }
        cat.syncScanned += msgs.size
        if (reachedEnd) {
            cat.syncCursor = 0; cat.syncComplete = true
            lastSyncInfo = "Sincronización completa: ${cat.syncScanned} mensajes revisados en total, $added nuevos en esta tanda."
            cat.syncScanned = 0
        } else {
            cat.syncCursor = from; cat.syncComplete = false
            lastSyncInfo = "Tanda de ${msgs.size} mensajes ($added nuevos; ${cat.syncScanned} revisados en total). " +
                "Quedan mensajes más antiguos por sincronizar: vuelve a sincronizar para seguir desde donde quedó."
        }
        cat.syncGroupId = groupId; cat.syncGroupTitle = groupTitle
        cat.syncGroupSmall = groupSmall; cat.syncGroupNormal = groupNormal
        pushCatalog(ctx, chatId, cat)
        return added
    }
    // Archivo muerto: no está en el wdcat y no se puede indexar
    // (trozo cifrado huérfano, preview suelta, parte .partNNN).
    fun isDeadName(name: String?): Boolean {
        val n = (name ?: "").lowercase()
        return n == "preview.bin" || n == "preview.jpg" ||
            Regex("^[0-9a-f]{32}\\.bin$").matches(n) ||
            Regex(".*\\.part\\d{3}$").matches(n)
    }
    fun findDead(ctx: Context, chatId: Long, cat: Catalog, progress: (String) -> Unit): List<DeadFile> {
        val refs = cat.entries.flatMap { e -> e.parts.map { it.messageId } + listOf(e.originalMessageId, e.previewMessageId) }.toSet()
        val limit = maxSync(ctx, chatId)
        val out = mutableListOf<DeadFile>(); var from = 0L; var scanned = 0
        while (scanned < limit) {
            val batch = Td.history(chatId, from, minOf(100, limit - scanned))
            if (batch.isEmpty()) break
            for (m in batch) {
                scanned++; from = m.id
                if (m.id in refs) continue
                val name = docName(m.content)
                if (name == "wdcat.bin" || caption(m.content).trim().lowercase() == "wdcat.bin") continue
                val file = Td.fileOf(m.content) ?: continue
                if (!isDeadName(name)) continue
                val size = if (file.size > 0) file.size else file.expectedSize
                val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale("es", "ES"))
                    .format(Date(m.date.toLong() * 1000))
                out.add(DeadFile(m.id, name ?: "(sin nombre)", size, date))
            }
            progress("Buscando archivos muertos: $scanned mensajes revisados, ${out.size} encontrados")
            if (batch.size < 100) break
        }
        return out
    }
    fun deleteDead(ctx: Context, chatId: Long, cat: Catalog, ids: List<Long>): Int {
        // Nunca nada referenciado por el wdcat ni el propio wdcat:
        // se comprueba otra vez justo antes de borrar.
        val refs = cat.entries.flatMap { e -> e.parts.map { it.messageId } + listOf(e.originalMessageId, e.previewMessageId) }.toSet()
        val safe = ids.filter { it !in refs }
        if (safe.isNotEmpty()) Td.deleteMessages(chatId, safe.toLongArray())
        return safe.size
    }

    // Portada barata: mensaje preview, miniatura de Telegram del
    // mensaje original/primer trozo o la propia foto. Sin descargar
    // el vídeo entero; sirve para completar la galería al abrir.
    fun fetchPreviewCheap(ctx: Context, chatId: Long, e: Entry): Boolean {
        val password = Store.effectivePassword(ctx, chatId)
        fun applyBmp(bmp: Bitmap?): Boolean {
            if (bmp == null) return false
            e.coverSmall = coverB64(bmp, 320); e.coverNormal = coverB64(bmp, 720); return true
        }
        try {
            if (e.previewMessageId != 0L) { val f = Td.downloadWhole(chatId, e.previewMessageId)
                val head = ByteArray(4); f.inputStream().use { it.read(head) }
                val bytes = if (Crypto.isWdf1(head)) Crypto.decrypt1(f.readBytes(), password) else f.readBytes()
                if (applyBmp(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))) return true }
        } catch (x: Exception) { }
        val msgIds = (listOf(e.originalMessageId) + e.parts.map { it.messageId }).filter { it != 0L }.distinct()
        for (mid in msgIds) {
            try {
                val msg = Td.message(chatId, mid)
                val thumb = when (val c = msg.content) {
                    is TdApi.MessageVideo -> c.video?.thumbnail?.file
                    is TdApi.MessageDocument -> c.document?.thumbnail?.file
                    is TdApi.MessageAudio -> c.audio?.albumCoverThumbnail?.file
                    is TdApi.MessageAnimation -> c.animation?.thumbnail?.file
                    else -> null }
                if (thumb != null) { val f = Td.downloadWholeById(thumb.id)
                    if (applyBmp(BitmapFactory.decodeFile(f.absolutePath))) return true }
                if (msg.content is TdApi.MessagePhoto) { val f = Td.downloadWhole(chatId, mid)
                    if (applyBmp(BitmapFactory.decodeFile(f.absolutePath))) return true }
            } catch (x: Exception) { }
        }
        return false
    }

    fun fetchPreview(ctx: Context, chatId: Long, e: Entry): Boolean {
        if (fetchPreviewCheap(ctx, chatId, e)) return true
        // Captura en el segundo configurado (descarga si es razonable)
        if (e.size in 1..80_000_000) {
            val tmpDir = File(ctx.cacheDir, "preview"); val f = downloadEntry(ctx, chatId, e, tmpDir) { }
            val bmp = coverBitmap(f, e.type, Store.getInt(ctx, "capture_sec", 30))
            if (bmp != null) { e.coverSmall = coverB64(bmp, 320); e.coverNormal = coverB64(bmp, 720); return true }
        }
        return false
    }
}
