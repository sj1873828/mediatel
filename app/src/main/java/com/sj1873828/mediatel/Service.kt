package com.sj1873828.mediatel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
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
            mime?.startsWith("video/") == true || nameExt(n) in VIDEO_EXTS -> "video"
            mime?.startsWith("audio/") == true || n.substringAfterLast('.', "") in setOf("mp3","flac","ogg","opus","m4a","aac","wav","oga","mka","wma","aif","aiff","amr","awb") -> "audio"
            mime?.startsWith("image/") == true || nameExt(n) in IMAGE_EXTS -> "image"
            else -> "other"
        }
    }
    private fun docName(c: TdApi.MessageContent?): String? = when (c) {
        is TdApi.MessageDocument -> c.document?.fileName
        is TdApi.MessageVideo -> c.video?.fileName
        is TdApi.MessageAudio -> c.audio?.fileName
        is TdApi.MessageAnimation -> c.animation?.fileName
        is TdApi.MessageSticker -> c.sticker?.sticker?.let { "sticker.webp" }
        else -> null
    }
    private fun caption(c: TdApi.MessageContent?): String = when (c) {
        is TdApi.MessageDocument -> c.caption?.text ?: ""
        is TdApi.MessageVideo -> c.caption?.text ?: ""
        is TdApi.MessageAudio -> c.caption?.text ?: ""
        is TdApi.MessagePhoto -> c.caption?.text ?: ""
        is TdApi.MessageAnimation -> c.caption?.text ?: ""
        else -> ""
    }

    // Último error al buscar wdcat.bin, para mostrarlo en pantalla
    // en lugar de fallar en silencio con el catálogo local sin portadas.
    @Volatile var lastCatalogError = ""
    @Volatile var lastCatalogFound = 0
    @Volatile var lastCatalogCreated = false
    // Mensaje del wdcat válido elegido y cuántos mensajes hubo
    // que retroceder para encontrarlo: si no está cerca de la
    // cabeza, al cargar se republica al final del canal.
    @Volatile var lastCatalogMessageId = 0L
    @Volatile var lastCatalogScanned = 0
    @Volatile var lastCatalogBroken = false
    fun isWdcatName(name: String?, caption: String = ""): Boolean {
        val n = (name ?: "").trim().lowercase()
        val c = caption.trim().lowercase()
        // cloudtel publica wdcat.json y wdcat.bin (los dos
        // cifrados e idénticos): se aceptan ambos, como allí.
        return Regex("^wdcat(\\s*\\(\\d+\\))?\\.(bin|json)$").matches(n) ||
            Regex("^wdcat(\\s*\\(\\d+\\))?\\.(bin|json)$").matches(c)
    }
    @Volatile var lastSyncInfo = ""
    fun maxSync(ctx: Context, chatId: Long): Int =
        (Store.channels(ctx).find { it.chatId == chatId }?.maxSync ?: 1000).coerceIn(10, 100000)
    data class DeadFile(val messageId: Long, val name: String, val size: Long, val date: String)
    // Pares (primera, segunda) para descifrar: actuales primero y
    // después las anteriores guardadas al cambiarlas en Ajustes,
    // como cloudtel, para que lo cifrado con la contraseña vieja
    // se siga abriendo hasta reescribirlo con la nueva.
    fun passwordCandidates(ctx: Context, chatId: Long): List<Pair<String, String>> {
        val cur = Store.effectivePassword(ctx, chatId)
        val cur2 = Store.effectivePassword2(ctx, chatId)
        val prev = Store.secret(ctx, "channel_password_prev_$chatId")
            .ifEmpty { Store.secret(ctx, "encryption_password_prev") }
            .ifEmpty { cur }
        val prev2 = Store.secret(ctx, "channel_password_2_prev_$chatId")
            .ifEmpty { Store.secret(ctx, "encryption_password_2_prev") }
            .ifEmpty { cur2 }
        return listOf(cur to cur2, cur to prev2, prev to cur2, prev to prev2)
            .distinct().filter { it.first.isNotEmpty() || it.second.isNotEmpty() }
    }
    private fun passwordsHash(ctx: Context, chatId: Long): String {
        val raw = Store.effectivePassword(ctx, chatId) + "\u0000" +
            Store.effectivePassword2(ctx, chatId)
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
    // ¿Cambió alguna contraseña desde la última reescritura
    // completa de este canal? La huella guardada evita reescribir
    // todo en cada sincronización y que la contraseña anterior
    // general, compartida por otros canales, bloquee el aviso.
    fun passwordsChanged(ctx: Context, chatId: Long): Boolean {
        val cur = Store.effectivePassword(ctx, chatId)
        val cur2 = Store.effectivePassword2(ctx, chatId)
        val prev = Store.secret(ctx, "channel_password_prev_$chatId")
            .ifEmpty { Store.secret(ctx, "encryption_password_prev") }
        val prev2 = Store.secret(ctx, "channel_password_2_prev_$chatId")
            .ifEmpty { Store.secret(ctx, "encryption_password_2_prev") }
        val changed = (prev.isNotEmpty() && prev != cur) ||
            (prev2.isNotEmpty() && prev2 != cur2)
        return changed &&
            Store.get(ctx, "resync_done_$chatId") != passwordsHash(ctx, chatId)
    }
    // Busca wdcat.bin en el historial (de nuevo a viejo) y
    // devuelve el válido más reciente. El wdcat no tiene por
    // qué estar al final: si otros vídeos se subieron después,
    // o la copia reciente está rota/no descifra, se sigue
    // escaneando hacia atrás por tandas de 100 buscando una
    // copia anterior válida, hasta diez veces el máximo de
    // sincronizados (tope 20000 mensajes). Si en la primera
    // tanda completa no aparece ningún wdcat, es canal nuevo y
    // no se sigue barriendo. Con uno válido se mira una tanda
    // más por si otro dispositivo publicó casi a la vez, y se
    // prueban hasta diez copias, no solo tres: una reciente
    // rota no debe tapar la anterior buena.
    fun fetchCatalog(ctx: Context, chatId: Long): Catalog? {
        Td.openChat(chatId)
        val password = Store.effectivePassword(ctx, chatId)
        val candidates = passwordCandidates(ctx, chatId)
        var best: Catalog? = null; var bestMsg = 0L; var from = 0L
        var scanned = 0; var found = 0; var tried = 0
        var firstFoundAt = -1
        val firstCap = maxSync(ctx, chatId)
        val deepCap = minOf(firstCap * 10, 20000)
        lastCatalogError = ""; lastCatalogCreated = false
        lastCatalogMessageId = 0; lastCatalogScanned = 0; lastCatalogBroken = false
        while (scanned < deepCap) {
            val msgs = Td.history(chatId, from, 100); if (msgs.isEmpty()) break
            for (m in msgs) {
                if (m.id == from) continue
                scanned++; from = m.id
                if (isWdcatName(docName(m.content), caption(m.content))) {
                    found++; if (firstFoundAt < 0) firstFoundAt = scanned
                    if (tried < 10) { tried++; try {
                        val f = Td.downloadWhole(chatId, m.id)
                        // También con las contraseñas anteriores:
                        // tras cambiar una, el wdcat viejo sigue
                        // leyéndose y se republica con las nuevas.
                        var cat: Catalog? = null; var lastError: Throwable? = null
                        for ((p1, p2) in candidates) {
                            try { cat = Crypto.wdcatReader(f, p1, p2)
                                .use { Catalog.parse(it) }; break }
                            catch (e: Throwable) { lastError = e }
                        }
                        if (cat == null) throw lastError
                            ?: Exception("No se pudo descifrar wdcat.bin")
                        if (best == null || cat.revision > best!!.revision ||
                            (cat.revision == best!!.revision && cat.updatedAt > best!!.updatedAt)) {
                            best = cat; bestMsg = m.id }
                        // La primera copia buena es la más reciente:
                        // no descifrar hasta diez catálogos de
                        // decenas de MB (OOM en Fire TV normal).
                        return best
                    } catch (e: Throwable) {
                        lastCatalogBroken = true
                        lastCatalogError = if (password.isEmpty())
                            "Hay wdcat.bin en el canal pero falta la contraseña de cifrado (la propia del canal o la general) en Ajustes"
                        else "No se pudo leer wdcat.bin: puede estar roto o ser de otra contraseña (${e.message}). " +
                            "Prueba ⋮ → Reconstruir wdcat."
                    } }
                }
            }
            if (msgs.size < 100) break
            if (best != null && firstFoundAt > 0 && scanned >= firstFoundAt + 100) break
            // Sin ningún wdcat en la primera tanda completa:
            // canal nuevo, no barrer todo el historial al abrir.
            if (found == 0 && scanned >= firstCap) break
            // Diez copias rotas seguidas ya no tapan una buena
            // razonable: no barrer 20000 mensajes en cada guardado.
            if (best == null && tried >= 10 && scanned >= firstCap) break
        }
        lastCatalogFound = found
        lastCatalogMessageId = bestMsg
        lastCatalogScanned = scanned
        if (best != null && found > 0) lastCatalogBroken = false
        return best
    }
    // Fusiona el wdcat remoto con el catálogo local (p. ej. el
    // histórico importado de la copia mediatel/.wdfotos, que no trae
    // portadas): manda el remoto, se conservan fichas solo locales
    // y las portadas/favoritos/posición se completan de ambos lados.
    fun loadChannel(ctx: Context, chatId: Long): Catalog {
        val local = Store.loadCatalog(ctx, chatId)
        val remote = try { fetchCatalog(ctx, chatId) } catch (e: Throwable) {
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
        // Como cloudtel: al abrir, el wdcat del canal es la
        // fuente de verdad y sobrescribe el catálogo local, para
        // que la estructura sea la correcta aunque otro
        // dispositivo haya subido, modificado o borrado archivos.
        // Solo se absorben datos de uso locales (favoritos,
        // posición, carátula manual) de las fichas que siguen.
        val merged = syncFromRemote(local, remote)
        Store.saveCatalog(ctx, chatId, merged)
        // Si el wdcat válido estaba lejos de la cabeza (vídeos
        // subidos después en paralelo), se republica fusionado
        // al final para que la próxima apertura lo encuentre a
        // la primera. Si falla, la galería ya cargó igual.
        if (lastCatalogScanned > 100) try {
            val scannedAt = lastCatalogScanned
            pushCatalog(ctx, chatId, merged)
            lastCatalogError = "wdcat.bin encontrado $scannedAt mensajes atrás " +
                "y republicado al final del canal."
        } catch (e: Exception) { }
        return merged
    }
    // Sincronizar catálogo: el wdcat remoto manda tal cual y
    // sobrescribe el local (las fichas solo locales no resucitan,
    // un borrado en otro dispositivo se propaga); de la ficha
    // local con el mismo id solo se absorben favorito, posición,
    // carátula manual y portadas que el remoto no traiga.
    fun syncFromRemote(local: Catalog, remote: Catalog): Catalog {
        val localById = local.entries.associateBy { it.id }
        // También por numeración de mensaje: la misma ficha puede
        // venir con otro id y la local llevar la numeración de
        // publicación o la portada que al remoto le falta.
        val localByKey = local.entries
            .filter { channelOrderKey(it) != Long.MAX_VALUE }
            .associateBy { channelOrderKey(it) }
        for (e in remote.entries) {
            localById[e.id]?.let { absorbEntry(e, it) }
            localByKey[channelOrderKey(e)]?.let { absorbEntry(e, it) }
        }
        val deduped = dedupeEntries(remote.entries)
        remote.entries.clear(); remote.entries.addAll(deduped)
        return remote
    }
    // Fusión wdcat: manda el remoto; se conservan fichas solo
    // locales, portadas, favoritos y posición de ambos lados.
    fun mergeCatalogs(local: Catalog, remote: Catalog): Catalog {
        // Manda el remoto; lo solo local se conserva, pero una
        // ficha local antigua del mismo mensaje con otro id de
        // ficha no se duplica (eso rompía la secuencia
        // imagen/vídeo en Multimedia).
        val localById = local.entries.associateBy { it.id }
        val merged = mutableListOf<Entry>()
        for (e in remote.entries) {
            localById[e.id]?.let { absorbEntry(e, it) }
            merged.add(e)
        }
        val remoteIds = remote.entries.map { it.id }.toSet()
        for (e in local.entries) if (e.id !in remoteIds) merged.add(e)
        val src = if (remote.revision >= local.revision) remote else local
        return Catalog(maxOf(remote.revision, local.revision),
            maxOf(remote.updatedAt, local.updatedAt),
            dedupeEntries(merged).toMutableList(),
            if (remote.playlists.isNotEmpty()) remote.playlists else local.playlists,
            src.syncCursor, src.syncScanned, src.syncComplete,
            src.syncGroupId, src.syncGroupTitle, src.syncGroupSmall, src.syncGroupNormal,
            remote.config ?: local.config,
            (if (remote.cloudNodes.isNotEmpty()) remote.cloudNodes
             else local.cloudNodes).toMutableList())
    }
    // «Sincronizar catálogo (wdcat)»: relee el wdcat.bin más
    // reciente del canal y sobrescribe el catálogo local con su
    // estructura, como el icono redondo de cloudtel. Si no hay
    // wdcat o no descifra, error claro y el local queda intacto.
    fun refreshChannel(ctx: Context, chatId: Long): String {
        val local = Store.loadCatalog(ctx, chatId)
        val before = local.entries.map { it.id }.toSet()
        val remote = try { fetchCatalog(ctx, chatId) } catch (e: Throwable) {
            throw Exception("No se pudo leer wdcat.bin del canal: ${e.message}. Se mantiene la galería local.") }
        if (remote == null) throw Exception(
            if (lastCatalogFound == 0) "Este canal aún no tiene wdcat.bin: sube un archivo o sincroniza para crearlo. Se mantiene la galería local."
            else (lastCatalogError.ifEmpty { "No se pudo descifrar wdcat.bin: revisa la contraseña de este canal en Ajustes" }) +
                ". Se mantiene la galería local.")
        val merged = syncFromRemote(local, remote)
        Store.saveCatalog(ctx, chatId, merged)
        val nuevas = remote.entries.count { it.id !in before }
        return "Catálogo sincronizado desde wdcat.bin: ${merged.entries.size} fichas en total, $nuevas nueva(s)."
    }
    // Icono redondo ⟳ y opción de Ajustes: sincroniza el
    // catálogo y, si el canal aún no tiene wdcat, lo crea con el
    // catálogo local para que la primera vez también funcione.
    fun syncCatalog(ctx: Context, chatId: Long): String {
        return try { refreshChannel(ctx, chatId) }
        catch (e: Exception) {
            if (lastCatalogFound == 0) {
                val local = Store.loadCatalog(ctx, chatId)
                pushCatalog(ctx, chatId, local); lastCatalogCreated = true
                "wdcat.bin creado en el canal con ${local.entries.size} fichas. " +
                    "Sincroniza o sube archivos y se irá llenando."
            } else throw e
        }
    }
    // «Agregar nuevos archivos»: compara primero el wdcat
    // actual con el wdcat de Telegram (por si otro dispositivo
    // subió archivos y actualizó el índice) y después mira los
    // mensajes más recientes del canal hasta llegar a uno ya
    // conocido, agregando solo los nuevos al principio de la
    // galería. No amplía hacia mensajes antiguos ni toca el
    // cursor de la sincronización por tandas.
    fun addNewFiles(ctx: Context, chatId: Long, cat: Catalog,
                    firstImageCover: Boolean,
                    progress: (String) -> Unit): String {
        progress("Comparando el wdcat actual con Telegram…")
        val beforeIds = cat.entries.map { it.id }.toSet()
        var fromWdcat = 0
        try {
            val msg = refreshChannel(ctx, chatId)
            val fresh = Store.loadCatalog(ctx, chatId)
            cat.entries.clear(); cat.entries.addAll(fresh.entries)
            cat.playlists.clear(); cat.playlists.addAll(fresh.playlists)
            cat.revision = fresh.revision; cat.updatedAt = fresh.updatedAt
            cat.syncCursor = fresh.syncCursor
            cat.syncScanned = fresh.syncScanned
            cat.syncComplete = fresh.syncComplete
            cat.syncGroupId = fresh.syncGroupId
            cat.syncGroupTitle = fresh.syncGroupTitle
            cat.syncGroupSmall = fresh.syncGroupSmall
            cat.syncGroupNormal = fresh.syncGroupNormal
            cat.config = fresh.config
            cat.cloudNodes.clear(); cat.cloudNodes.addAll(fresh.cloudNodes)
            fromWdcat = cat.entries.count { it.id !in beforeIds }
            progress(msg)
        } catch (e: Exception) {
            progress("No se pudo comparar con el wdcat de Telegram " +
                "(${e.message}); sigo buscando en los mensajes recientes…")
        }
        progress("Buscando archivos nuevos entre los últimos mensajes del canal…")
        val added = syncOpen(ctx, chatId, cat, firstImageCover,
            null, true, progress)
        val total = fromWdcat + added
        return if (total == 0)
            "No hay archivos nuevos: el wdcat y Telegram coinciden " +
                "(${cat.entries.size} fichas en la galería)."
        else
            "Agregados $total archivo(s) nuevo(s): $fromWdcat desde el " +
                "wdcat de Telegram y $added desde los mensajes recientes. " +
                "Total ${cat.entries.size} fichas; wdcat actualizado."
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
    // Configuración que viaja dentro del wdcat, con los mismos
    // campos que escribe cloudtel: canales, principal (el canal
    // donde vive este wdcat), destino, troceo y rotación. Las
    // contraseñas NO van aquí. Así cloudtel reconstruye su nube
    // desde un wdcat publicado por mediatel y al revés.
    fun catalogConfig(ctx: Context, chatId: Long): JSONObject {
        val channels = Store.channels(ctx)
        return JSONObject()
            .put("chats", JSONArray().apply {
                channels.forEach { put(JSONObject()
                    .put("chatId", it.chatId).put("title", it.title)
                    .put("kind", it.kind).put("customName", it.customName)
                    .put("typeFilter", it.typeFilter).put("maxSync", it.maxSync)) }
            })
            .put("primaryChat", chatId)
            .put("targetChat", chatId)
            .put("chunkMb", Store.channelChunkMb(ctx, chatId))
            .put("rotation", false)
    }
    // Sube wdcat.json y wdcat.bin nuevos (idénticos y cifrados,
    // como cloudtel), borra versiones anteriores y copia a
    // WebDAV si está configurado.
    fun pushCatalog(ctx: Context, chatId: Long, cat: Catalog) {
        // No pisar un wdcat más nuevo subido por otro dispositivo
        // mientras este trabajaba (p. ej. completando portadas en
        // segundo plano al abrir): si el remoto va por delante, se
        // fusiona antes de publicar.
        try { val remote = fetchCatalog(ctx, chatId)
            if (remote != null && remote.revision > cat.revision) {
                val merged = mergeCatalogs(cat, remote)
                cat.entries.clear(); cat.entries.addAll(merged.entries)
                cat.playlists.clear(); cat.playlists.addAll(merged.playlists)
                cat.revision = merged.revision
                cat.syncCursor = merged.syncCursor; cat.syncScanned = merged.syncScanned
                cat.syncComplete = merged.syncComplete
                cat.config = merged.config
                cat.cloudNodes.clear(); cat.cloudNodes.addAll(merged.cloudNodes)
            } } catch (e: Exception) { }
        // Revisión como cloudtel: milisegundos, para que la
        // comparación entre dispositivos sea la misma en las dos.
        cat.revision = maxOf(cat.revision + 1, System.currentTimeMillis())
        cat.updatedAt = nowIso()
        cat.config = catalogConfig(ctx, chatId)
        val password = Store.effectivePassword(ctx, chatId)
        // Modo Telegram en tiempo real: lo cargado por scroll (id
        // tg-*) es solo visualización, nunca se guarda en el wdcat.
        val tgEntries = cat.entries.filter { it.id.startsWith("tg-") }
        if (tgEntries.isNotEmpty()) cat.entries.removeAll(tgEntries)
        val tmp = File(ctx.cacheDir, "wdcat.bin")
        val tmpJson = File(ctx.cacheDir, "wdcat.json")
        val password2 = Store.effectivePassword2(ctx, chatId)
        fun writeWdcat(file: File) {
        file.outputStream().buffered().use { raw ->
            // Con segunda contraseña, WDCAT versión 2: exterior
            // con la segunda envolviendo el interior con la
            // primera, en streaming como la versión 1.
            raw.write("WDCAT".toByteArray())
            raw.write(byteArrayOf(if (password2.isEmpty()) 1 else 2, 0, 0))
            if (password2.isEmpty())
                Crypto.Encrypt1OutputStream(raw, password).use { enc ->
                    cat.writeJson(enc) }
            else {
                val outer = Crypto.Encrypt1OutputStream(raw, password2)
                val inner = Crypto.Encrypt1OutputStream(outer, password)
                cat.writeJson(inner); inner.finish(); outer.finish()
            } }
        }
        writeWdcat(tmpJson); writeWdcat(tmp)
        if (tgEntries.isNotEmpty()) { cat.entries.addAll(tgEntries)
            val ordered = seriesOrder(cat.entries)
            cat.entries.clear(); cat.entries.addAll(ordered) }
        val oldIds = mutableListOf<Long>(); var from = 0L; var scanned = 0
        // Solo se buscan wdcat antiguos cerca de la cabeza (máx.
        // 300 mensajes y una tanda tras el primero): escanear 1000
        // en cada guardado saturaba los canales grandes, y un
        // wdcat viejo que quedara no manda, porque al leer se toma
        // el más reciente.
        try { while (scanned < minOf(maxSync(ctx, chatId), 300)) { val msgs = Td.history(chatId, from, 100); if (msgs.isEmpty()) break
            for (m in msgs) { scanned++; from = m.id; if (isWdcatName(docName(m.content), caption(m.content))) oldIds.add(m.id) }
            if (msgs.size < 100) break
            if (oldIds.isNotEmpty() && scanned >= 200) break } } catch (e: Exception) { }
        Td.sendDocument(tmpJson, chatId)
        val sent = Td.sendDocument(tmp, chatId)
        // El antiguo solo se borra cuando el nuevo ya está
        // confirmado en el canal, incluido el que estaba lejos
        // de la cabeza y se encontró escaneando hacia atrás.
        val knownOld = lastCatalogMessageId
        if (knownOld != 0L && knownOld != sent.messageId && knownOld !in oldIds)
            oldIds.add(knownOld)
        try { Td.deleteMessages(chatId, oldIds.toLongArray()) } catch (e: Exception) { }
        lastCatalogMessageId = sent.messageId; lastCatalogScanned = 0
        Store.saveCatalog(ctx, chatId, cat)
        webdavPutFile(ctx, chatId, tmp)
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
    fun webdavPutFile(ctx: Context, chatId: Long, file: File) {
        try { val c = webdavConn(ctx, webdavName(ctx, chatId), "PUT") ?: return
            c.doOutput = true; c.setFixedLengthStreamingMode(file.length())
            c.outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
            c.responseCode; c.disconnect() } catch (e: Exception) { }
    }
    fun webdavRestore(ctx: Context, chatId: Long): Catalog? {
        val c = webdavConn(ctx, webdavName(ctx, chatId), "GET") ?: return null
        if (c.responseCode !in 200..299) return null
        // En streaming a un temporal y parseo ficha a ficha:
        // nada de cargar el wdcat entero como bytes/texto.
        val tmp = File(ctx.cacheDir, "wdcat-webdav.bin")
        c.inputStream.use { input ->
            tmp.outputStream().buffered().use { input.copyTo(it) } }
        c.disconnect()
        var cat: Catalog? = null; var lastError: Exception? = null
        for ((p1, p2) in passwordCandidates(ctx, chatId)) {
            try { cat = Crypto.wdcatReader(tmp, p1, p2)
                .use { Catalog.parse(it) }; break }
            catch (e: Exception) { lastError = e }
        }
        tmp.delete()
        if (cat == null) throw lastError ?: Exception("No se pudo descifrar la copia wdcat de WebDAV")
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
    fun copyToCache(ctx: Context, p: Picked,
                    progress: ((Long, Long) -> Unit)? = null): File {
        val f = File(ctx.cacheDir, "up-${System.currentTimeMillis()}-${p.name.replace(Regex("[^A-Za-z0-9._-]"), "_")}")
        ctx.contentResolver.openInputStream(p.uri)?.use { input ->
            f.outputStream().use { out ->
                val buf = ByteArray(1024 * 1024); var done = 0L
                while (true) { val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n); done += n
                    progress?.invoke(done, p.size) } } }
            ?: throw Exception("No se pudo leer ${p.name}")
        return f
    }

    // Fotograma de un vídeo ya subido en el segundo pedido, sin
    // descargar el archivo entero: MediaMetadataRetriever lee por
    // rangos del EntryReader (troceado/cifrado de Telegram), igual
    // que el reproductor. Sirve para «Cambiar portada» eligiendo
    // el segundo y para usar el fotograma actual del reproductor.
    fun coverAtSecond(ctx: Context, chatId: Long, e: Entry, second: Long): Bitmap {
        require(second >= 0) { "El segundo no puede ser negativo" }
        if (!Td.ensure(ctx, 30_000))
            throw Exception("Inicia sesión en Telegram en Ajustes para capturar el fotograma")
        val reader = EntryReader(chatId, e, Store.effectivePassword(ctx, chatId),
            Store.effectivePassword2(ctx, chatId))
        if (reader.plainSize <= 0)
            throw Exception("No se conoce el tamaño del archivo en el wdcat: sincroniza el canal")
        val source = object : MediaDataSource() {
            override fun getSize(): Long = reader.plainSize
            override fun readAt(position: Long, buffer: ByteArray,
                                offset: Int, size: Int): Int {
                if (position >= reader.plainSize) return -1
                val bytes = reader.readAt(position, size)
                if (bytes.isEmpty()) return -1
                bytes.copyInto(buffer, offset, 0, bytes.size)
                return bytes.size
            }
            override fun close() { }
        }
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(source)
            val durMs = r.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            var atMs = second * 1000L
            if (durMs > 0 && atMs >= durMs) atMs = maxOf(0, durMs - 1000)
            return r.getFrameAtTime(atMs * 1000,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: r.getFrameAtTime(atMs * 1000,
                    MediaMetadataRetriever.OPTION_CLOSEST)
                ?: throw Exception("No se pudo capturar el fotograma del segundo $second")
        } finally {
            try { r.release() } catch (x: Exception) { }
            try { source.close() } catch (x: Exception) { }
        }
    }

    // Sube un archivo local troceado/cifrado según ajustes y actualiza wdcat.
    fun upload(ctx: Context, chatId: Long, cat: Catalog, local: File, displayName: String, mime: String?,
               forceEncrypt: Boolean = false,
               detail: ((Long, Long, Int, Int) -> Unit)? = null,
               progress: (String) -> Unit): Entry {
        val type = typeOf(displayName, mime)
        val encrypt = forceEncrypt || Store.getBool(ctx, "encrypt", true)
        val password = Store.effectivePassword(ctx, chatId)
        val password2 = Store.effectivePassword2(ctx, chatId)
        require(!encrypt || password.isNotEmpty()) { "Falta la contraseña de cifrado de este canal (propia o general) en Ajustes" }
        val chunkMb = Store.channelChunkMb(ctx, chatId)
        val chunkBytes = chunkMb.toLong() * 1024 * 1024
        val captureSec = Store.getInt(ctx, "capture_sec", 30)
        val bmp = coverBitmap(local, type, captureSec)
        val nowMs = System.currentTimeMillis()
        val entry = Entry(id = UUID.randomUUID().toString(), title = displayName, type = type,
            durationSec = durationOf(local), size = local.length(), uploadedAt = nowIso(), encrypted = encrypt,
            chunkMb = chunkMb, mimeType = mime, chatId = chatId, streaming = type in listOf("video", "audio"),
            coverSmall = coverB64(bmp, 320), coverNormal = coverB64(bmp, 720),
            createdAt = nowMs, modifiedAt = nowMs)
        // SHA-256 del archivo en claro, como cloudtel guarda en
        // su nodo: sirve para verificar la descarga en las dos.
        try { val digest = java.security.MessageDigest.getInstance("SHA-256")
            local.inputStream().buffered().use { ins ->
                val buf = ByteArray(1024 * 1024)
                while (true) { val n = ins.read(buf); if (n < 0) break
                    digest.update(buf, 0, n) } }
            entry.sha256 = digest.digest()
                .joinToString("") { "%02x".format(it) }
        } catch (e: Exception) { }
        // Preview como mensaje solo en abierto, como siempre en
        // la galería. Cifrado, igual que cloudtel: la portada va
        // dentro del wdcat y no se sube ningún mensaje extra.
        if (bmp != null && !encrypt) {
            try { val pf = File(ctx.cacheDir, if (encrypt) "preview.bin" else "preview.jpg")
                val out = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
                if (encrypt) pf.outputStream().use { o ->
                    Crypto.EncryptOutputStream(o, password, password2)
                        .use { it.write(out.toByteArray()) } }
                else pf.writeBytes(out.toByteArray())
                entry.previewMessageId = Td.sendDocument(pf, chatId).messageId } catch (e: Exception) { }
        }
        val sentIds = mutableListOf<Long>()
        try {
            val total = local.length(); val partsCount = if (total <= chunkBytes) 1 else ((total + chunkBytes - 1) / chunkBytes).toInt()
            // Cifrado idéntico a cloudtel: WDF1 con una
            // contraseña y WDFD (WDF1 exterior con la segunda
            // envolviendo WDF1 interior con la primera) con dos,
            // también en vídeo y audio. Lo antiguo en WDF2 se
            // sigue leyendo y «reescribir cifrado» lo pasa a este
            // formato.
            entry.format = if (partsCount > 1) "PARTS"
                else if (encrypt && password2.isNotEmpty()) "WDFD"
                else if (encrypt) "WDF1" else null
            java.io.RandomAccessFile(local, "r").use { raf ->
                for (idx in 0 until partsCount) {
                    // Porcentaje con Long: el total puede superar 2 GiB,
                    // el límite de Telegram es por trozo, no del original.
                    val pct = if (total > 0) (idx.toLong() * chunkBytes * 100 / total) else 100
                    progress("Subiendo $displayName: trozo ${idx + 1} de $partsCount · $pct %")
                    detail?.invoke(idx.toLong() * chunkBytes, total, idx, partsCount)
                    val len = minOf(chunkBytes, total - idx * chunkBytes)
                    val plain = File(ctx.cacheDir, "part-plain"); plain.outputStream().use { out ->
                        val buf = ByteArray(1024 * 1024); var left = len; raf.seek(idx * chunkBytes)
                        while (left > 0) { val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n <= 0) break; out.write(buf, 0, n); left -= n } }
                    val toSend: File; val remoteName: String; val fmt: String?
                    if (encrypt) {
                        remoteName = UUID.randomUUID().toString().replace("-", "") + ".bin"
                        toSend = File(ctx.cacheDir, remoteName)
                        fmt = if (password2.isNotEmpty()) "WDFD" else "WDF1"
                        plain.inputStream().buffered().use { i ->
                            toSend.outputStream().buffered().use { o ->
                                Crypto.EncryptOutputStream(o, password, password2)
                                    .use { enc -> i.copyTo(enc) } } }
                    } else {
                        fmt = null
                        remoteName = if (partsCount > 1) "$displayName.part%03d".format(idx + 1) else displayName
                        toSend = File(ctx.cacheDir, remoteName.replace(Regex("[^A-Za-z0-9._-]"), "_")); plain.copyTo(toSend, overwrite = true)
                    }
                    val sent = Td.sendDocument(toSend, chatId) { up, upTotal ->
                        // Bytes en claro equivalentes: el trozo
                        // cifrado pesa casi lo mismo que su parte.
                        val frac = if (upTotal > 0)
                            up.toDouble() / upTotal else 0.0
                        detail?.invoke(idx.toLong() * chunkBytes +
                            (len * frac).toLong(), total, idx, partsCount)
                    }; sentIds.add(sent.messageId)
                    detail?.invoke(minOf(total, (idx + 1).toLong() * chunkBytes),
                        total, idx, partsCount)
                    entry.parts.add(Part(sent.messageId, sent.fileId, sent.uniqueId, remoteName, len, toSend.length(), fmt, idx, chatId))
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
        val channelType = normalizeTypeFilter(
            Store.channels(ctx).find { it.chatId == chatId }?.typeFilter)
        if (channelType == "multimedia") {
            if (type == "image") {
                entry.groupId = UUID.randomUUID().toString()
                entry.groupTitle = displayName.substringBeforeLast('.')
            } else {
                // Último grupo por orden de canal, no el último
                // del catálogo (que puede venir de nuevo a viejo).
                val last = multimediaGroups(cat.entries).lastOrNull()
                if (last != null && last.headIsCover) {
                    entry.groupId = last.head.groupId ?: last.key
                    entry.groupTitle = last.title
                    if (last.head.coverSmall != null) entry.coverSmall = last.head.coverSmall
                    if (last.head.coverNormal != null) entry.coverNormal = last.head.coverNormal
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

    // Borrar wdcat: elimina el/los wdcat.bin del canal y el
    // catálogo local; al sincronizar se escanea desde cero y se
    // crea un wdcat nuevo con la estructura imagen/archivos.
    fun deleteWdcat(ctx: Context, chatId: Long): String {
        var from = 0L; var scanned = 0; val ids = mutableListOf<Long>()
        val cap = minOf(maxSync(ctx, chatId) * 10, 20000)
        while (scanned < cap) {
            val msgs = Td.history(chatId, from, 100)
            if (msgs.isEmpty()) break
            for (m in msgs) { scanned++; from = m.id
                if (isWdcatName(docName(m.content), caption(m.content))) ids.add(m.id) }
            if (msgs.size < 100) break
        }
        if (ids.isNotEmpty()) Td.deleteMessages(chatId, ids.toLongArray())
        lastCatalogMessageId = 0; lastCatalogScanned = 0
        lastCatalogFound = 0; lastCatalogBroken = false
        Store.saveCatalog(ctx, chatId, Catalog())
        return "Wdcat borrado (${ids.size} en el canal). Al sincronizar se escaneará desde cero y se creará uno nuevo"
    }
    // Eliminar historial desde un archivo hasta el principio
    // del wdcat: quita del índice ese archivo y todos los anteriores
    // en el timeline, y republica el wdcat al final. Los archivos
    // de Telegram no se borran, solo salen del historial/índice.
    fun truncateCatalogFrom(ctx: Context, chatId: Long, cat: Catalog, entryId: String): Int {
        val ordered = seriesOrder(cat.entries)
        val idx = ordered.indexOfFirst { it.id == entryId }
        if (idx < 0) return 0
        // Desde aquí hasta el principio: fuera este y todos los
        // anteriores; se conservan los posteriores y el cursor
        // queda aquí para reescanear hacia atrás al sincronizar.
        val removeIds = ordered.take(idx + 1).map { it.id }.toSet()
        cat.syncCursor = channelOrderKey(ordered[idx])
        cat.syncComplete = false
        cat.entries.removeAll { it.id in removeIds }
        cat.playlists.forEach { it.entryIds.removeAll(removeIds) }
        rebuildMultimediaLibrary(cat.entries)
        pushCatalog(ctx, chatId, cat)
        return removeIds.size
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
        dest.outputStream().use { out ->
            if (e.parts.isEmpty()) {
                val f = Td.downloadWhole(chatId, e.originalMessageId) { a, b -> progress("Descargando ${e.title}: $a/$b") }
                writeDecoded(ctx, chatId, f, out)
            } else for ((i, p) in e.parts.withIndex()) {
                progress("Descargando ${e.title}: trozo ${i + 1} de ${e.parts.size}")
                val f = Td.downloadWhole(chatId, p.messageId)
                writeDecoded(ctx, chatId, f, out)
            }
        }
        if (e.size > 0 && dest.length() != e.size) progress("Aviso: tamaño descargado ${dest.length()} ≠ ${e.size}")
        return dest
    }
    // Descifra un trozo probando las contraseñas actuales y las
    // anteriores (claro, WDF1, WDF2 y WDFD de doble cifrado); el
    // resultado solo se vuelca a destino si el tag GCM verifica.
    private fun writeDecoded(ctx: Context, chatId: Long, f: File,
                             out: java.io.OutputStream) {
        val head = ByteArray(4); f.inputStream().use { it.read(head) }
        if (!Crypto.isWdf1(head) && !Crypto.isWdf2(head) && !Crypto.isWdfd(head)) {
            f.inputStream().use { it.copyTo(out) }; return
        }
        var lastError: Exception? = null
        for ((p1, p2) in passwordCandidates(ctx, chatId)) {
            val tmp = File.createTempFile("dec", ".bin")
            try {
                f.inputStream().use { i -> tmp.outputStream().use { o ->
                    Crypto.decodeTo(i, o, p1, p2) } }
                tmp.inputStream().use { it.copyTo(out) }
                tmp.delete(); return
            } catch (e: Exception) { lastError = e; tmp.delete() }
        }
        throw lastError ?: Exception("No se pudo descifrar el trozo: revisa las contraseñas de este canal en Ajustes")
    }
    // «Sincronizar todo y reescribir cifrado», como cloudtel:
    // resincroniza todo el contenido del canal; lo que no esté
    // cifrado se cifra, lo de una sola contraseña pasa a doble
    // si pusiste la segunda (y al revés si la quitaste), y si
    // cambiaste alguna contraseña se reescribe todo con las
    // nuevas. Cada archivo reescrito se guarda en el wdcat al
    // momento (subida troceada + pushCatalog) y solo después se
    // borran sus trozos antiguos; al final el wdcat se republica
    // con las contraseñas actuales aunque no hubiera nada que
    // reescribir. Los errores se listan y no paran el resto.
    fun resyncRewrite(ctx: Context, chatId: Long, cat: Catalog,
                      progress: (String) -> Unit): String {
        val password = Store.effectivePassword(ctx, chatId)
        require(password.isNotEmpty()) {
            "Falta la contraseña de cifrado de este canal (propia o general) en Ajustes" }
        val password2 = Store.effectivePassword2(ctx, chatId)
        val changed = passwordsChanged(ctx, chatId)
        // Formato deseado, el de cloudtel: WDFD con segunda
        // contraseña y WDF1 sin ella. Un trozo antiguo en WDF2
        // también se reescribe para quedar 100 % compatible.
        val desired = if (password2.isNotEmpty()) "WDFD" else "WDF1"
        fun partNeeds(format: String?): Boolean = format != desired
        var rewritten = 0; var already = 0
        val errors = mutableListOf<String>()
        for (e in cat.entries.toList()) {
            val needs = changed || !e.encrypted ||
                e.parts.any { partNeeds(it.format) } ||
                (e.parts.isEmpty() && partNeeds(e.format))
            if (!needs) { already++; continue }
            val tmpDir = File(ctx.cacheDir, "resync").apply { mkdirs() }
            try {
                progress("Reescribiendo ${e.title} con el cifrado actual…")
                val plain = downloadEntry(ctx, chatId, e, tmpDir) { progress(it) }
                if (e.size > 0 && plain.length() != e.size)
                    throw Exception("descargado ${plain.length()} bytes y la ficha dice ${e.size}")
                val oldParts = e.parts.map { it.messageId }
                val oldPreview = e.previewMessageId
                val fresh = upload(ctx, chatId, cat, plain, e.title,
                    e.mimeType, forceEncrypt = true, progress = progress)
                // La ficha nueva conserva la identidad y los datos
                // de uso de la antigua; solo cambian trozos,
                // preview y formato de cifrado.
                fresh.id = e.id; fresh.artist = e.artist; fresh.type = e.type
                fresh.uploadedAt = e.uploadedAt; fresh.tags = e.tags
                fresh.userText = e.userText; fresh.favorite = e.favorite
                fresh.positionSec = e.positionSec; fresh.playlists = e.playlists
                fresh.groupId = e.groupId; fresh.groupTitle = e.groupTitle
                fresh.manualCoverId = e.manualCoverId
                fresh.manualCoverTitle = e.manualCoverTitle
                fresh.parentId = e.parentId
                if (e.createdAt > 0) fresh.createdAt = e.createdAt
                fresh.lastPlayedAt = e.lastPlayedAt
                if (e.coverSmall != null) fresh.coverSmall = e.coverSmall
                if (e.coverNormal != null) fresh.coverNormal = e.coverNormal
                if (e.durationSec > 0) fresh.durationSec = e.durationSec
                cat.entries.remove(e)
                pushCatalog(ctx, chatId, cat)
                try { Td.deleteMessages(chatId,
                    (oldParts + listOf(oldPreview)).filter { it != 0L }
                        .distinct().toLongArray()) } catch (x: Exception) { }
                plain.delete(); rewritten++
                progress("Reescrito ${e.title}: wdcat actualizado " +
                    "($rewritten reescrito(s), $already ya correcto(s))")
            } catch (x: Exception) {
                errors.add("${e.title}: ${x.message}")
                progress("Error reescribiendo ${e.title}: ${x.message}")
            }
        }
        pushCatalog(ctx, chatId, cat)
        if (errors.isEmpty()) {
            Store.put(ctx, "resync_done_$chatId", passwordsHash(ctx, chatId))
            Store.putSecret(ctx, "channel_password_prev_$chatId", "")
            Store.putSecret(ctx, "channel_password_2_prev_$chatId", "")
        }
        val fmt = if (password2.isNotEmpty()) "doble cifrado WDFD" else "cifrado simple"
        return "Sincronizado todo: $rewritten archivo(s) reescrito(s) con $fmt, " +
            "$already ya correcto(s), wdcat guardado en el canal" +
            if (errors.isEmpty()) "."
            else ". Errores (${errors.size}): " + errors.take(5).joinToString(" · ")
    }

    // «Sincronizar todo y reescribir wdcat», sin cifrar: para
    // canales cuyo contenido no está cifrado (o mezclado) y la
    // estructura ya se muestra pero mal ordenada. Como wdmedia
    // en «media»: fuerza el escaneo del canal por tandas en
    // orden de mensaje (sin ordenar por el número inicial del
    // nombre), reagrupa Multimedia como portada + archivos
    // siguientes hasta la próxima portada y reescribe el índice
    // wdcat con todas las portadas y vídeos en ese orden. No
    // cifra nada, no resube archivos y no borra mensajes: solo
    // se reescribe el wdcat al final de cada tanda y otra vez
    // al terminar con la biblioteca reconstruida.
    fun resyncRewriteWdcat(ctx: Context, chatId: Long, cat: Catalog,
                           progress: (String) -> Unit): String {
        progress("Sincronizando todo y reescribiendo wdcat sin cifrar: " +
            "escaneando el canal en orden de mensaje, como wdmedia…")
        // Sin cifrar manda el nombre de archivo real, como en el
        // índice de wdmedia, no la descripción: si el título era
        // el caption sin extensión, se restaura el nombre y la
        // descripción queda en el texto del usuario.
        for (e in cat.entries) if (!e.encrypted) {
            val fn = plainFileName(e)
            if (fn != null && fn != e.title) {
                if (e.userText.isBlank()) e.userText = e.title
                e.title = fn
            }
        }
        cat.syncCursor = 0; cat.syncComplete = false; cat.syncScanned = 0
        val batch = maxSync(ctx, chatId)
        var addedTotal = 0; var rounds = 0
        while (!cat.syncComplete && rounds < 200) {
            val limit = maxOf(batch, cat.entries.size + batch)
            addedTotal += syncAll(ctx, chatId, cat, true, limit, progress)
            rounds++
            progress("Tanda $rounds: ${cat.entries.size} fichas en el wdcat" +
                if (cat.syncComplete) ", canal completo."
                else ", quedan mensajes más antiguos: sigo escaneando…")
            if (!cat.syncComplete) try { Thread.sleep(2000) } catch (x: Exception) { }
        }
        // Reagrupado final por secuencia de escaneo, como
        // wdmedia: se quitan los grupos guardados (pueden venir
        // del orden erróneo), se deduplica por mensaje y manda
        // el orden del canal, portada y archivos detrás. La
        // carátula elegida a mano se conserva.
        for (e in cat.entries) { e.groupId = null; e.groupTitle = null }
        val ordered = seriesOrder(dedupeEntries(cat.entries))
        cat.entries.clear(); cat.entries.addAll(ordered)
        val result = rebuildMultimediaLibrary(cat.entries)
        val covers = result.groups.count { it.headIsCover }
        val content = result.groups.sumOf { it.content.size }
        progress("Reescribiendo el índice wdcat: $covers portada(s), " +
            "$content archivo(s) dentro, ${cat.entries.size} fichas en total…")
        pushCatalog(ctx, chatId, cat)
        return "Sincronizado todo sin cifrar y wdcat reescrito: " +
            "${cat.entries.size} fichas, $covers portada(s) con " +
            "$content archivo(s) dentro, $addedTotal nuevo(s) en el escaneo" +
            (if (cat.syncComplete) ", canal completo."
             else ". Quedan mensajes más antiguos por escanear: vuelve a darle para seguir.") +
            if (result.errors.isEmpty()) ""
            else " Errores (${result.errors.size}): " +
                result.errors.take(5).joinToString(" · ")
    }
    fun downloadGroup(ctx: Context, chatId: Long, cat: Catalog, groupId: String, progress: (String) -> Unit): File {
        // Misma regla que la galería Multimedia (orden de canal,
        // imagen abre grupo), también para grupos derivados de la
        // secuencia sin groupId guardado.
        var members = multimediaGroups(cat.entries)
            .firstOrNull { it.key == groupId }?.members ?: emptyList()
        if (members.isEmpty()) members = cat.entries.filter { it.groupId == groupId }
        require(members.isNotEmpty()) { "Grupo vacío" }
        val name = (members.first().groupTitle
            ?: members.first().title.substringBeforeLast('.')).replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().ifEmpty { "grupo" }
        val dir = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), name)
        dir.mkdirs()
        members.first().coverNormal?.let { try { File(dir, "portada.webp").writeBytes(Base64.decode(it, Base64.NO_WRAP)) } catch (e: Exception) { } }
        for (e in members) downloadEntry(ctx, chatId, e, dir, progress)
        return dir
    }

    // Sincronizar por tandas con cursor en wdcat (comportamiento
    // de siempre, restaurado): la primera sincronización indexa
    // hasta «Número máximo de sincronizados» mensajes (defecto
    // 1000) desde el más reciente, guarda en el wdcat el cursor
    // (mensaje más antiguo de la tanda) y al volver a sincronizar
    // sigue con los siguientes 1000 más antiguos, y así hasta el
    // principio, sin duplicar (lo indexado se reconoce por su
    // mensaje) ni saltar ninguno (el cursor solo avanza sobre
    // mensajes ya revisados). Además, en cada sincronización se
    // miran primero los mensajes más recientes por si hay
    // archivos nuevos desde la última sesión (hasta 100, o hasta
    // el límite si no queda tanda antigua pendiente) y se añaden
    // sin tocar el cursor de la tanda antigua.
    // Multimedia igual cifrado y sin cifrar: la imagen que abre
    // grupo es una ficha más del catálogo (como en la subida
    // cifrada) y los archivos siguientes entran en su grupo hasta
    // la próxima imagen; tras cada tanda se ordena el catálogo
    // por mensaje y se reagrupa por secuencia, porque las tandas
    // llegan de nuevo a viejo y la portada puede venir en una
    // tanda posterior a sus vídeos.
    // Sincronizar todo por tandas: cada tanda es el máximo de
    // mensajes de Ajustes (1000 por defecto), con pausa entre
    // tandas para no arriesgar un baneo, actualizando y
    // sobrescribiendo el wdcat al final de cada tanda hasta
    // completar el canal. Portadas y archivos, cifrado y sin
    // cifrar, agrupado Multimedia incluido.
    // Modo Telegram en tiempo real, sin wdcat: carga la siguiente
    // tanda de mensajes más antiguos del canal y los añade a la
    // galería en memoria, como el scroll de Telegram hasta el
    // principio. No publica ni modifica el wdcat.
    fun loadOlderTelegram(ctx: Context, chatId: Long, cat: Catalog): Int {
        val known = HashSet<Long>()
        for (e in cat.entries) {
            known.add(e.originalMessageId); known.add(e.previewMessageId)
            for (part in e.parts) known.add(part.messageId) }
        var from = known.filter { it != 0L }.minOrNull() ?: 0L
        val limit = maxSync(ctx, chatId)
        var scanned = 0; var added = 0
        while (scanned < limit) {
            val batch = Td.history(chatId, from, minOf(100, limit - scanned))
            if (batch.isEmpty()) break
            var fresh = 0
            for (m in batch) {
                if (m.id == from) continue
                scanned++; fresh++; from = m.id
                if (m.id in known) continue
                val name = docName(m.content)
                if (isWdcatName(name, caption(m.content))) continue
                val file = Td.fileOf(m.content) ?: continue
                if (isDeadName(name)) continue
                val cap = caption(m.content).trim()
                val mime = when (val c = m.content) {
                    is TdApi.MessageVideo -> c.video?.mimeType
                    is TdApi.MessageDocument -> c.document?.mimeType
                    is TdApi.MessageAudio -> c.audio?.mimeType
                    is TdApi.MessagePhoto -> "image/jpeg"
                    is TdApi.MessageAnimation -> c.animation?.mimeType
                    is TdApi.MessageSticker -> "image/webp"
                    is TdApi.MessageVideoNote -> "video/mp4"
                    else -> null }
                val type = when (m.content) {
                    is TdApi.MessageVideo, is TdApi.MessageVideoNote -> "video"
                    is TdApi.MessageAnimation ->
                        if (typeOf(name ?: "", mime) == "image") "image" else "video"
                    is TdApi.MessageAudio -> "audio"
                    is TdApi.MessagePhoto, is TdApi.MessageSticker -> "image"
                    else -> typeOf(name ?: cap, mime) }
                val size = if (file.size > 0) file.size else file.expectedSize
                cat.entries.add(Entry(id = "tg-" + m.id,
                    title = cap.ifEmpty { name ?: "Archivo ${m.id}" },
                    type = type, size = size, uploadedAt = nowIso(),
                    encrypted = false, chatId = chatId,
                    streaming = type in listOf("video", "audio"),
                    mimeType = mime, originalMessageId = m.id,
                    parts = mutableListOf(Part(m.id, file.remote?.id,
                        file.remote?.uniqueId, name, size, size, null))))
                known.add(m.id); added++
            }
            if (fresh == 0 || batch.size < 100) break
        }
        val ordered = seriesOrder(cat.entries)
        cat.entries.clear(); cat.entries.addAll(ordered)
        return added
    }
    // limitOverride va antes de progress: si fuera después, la
    // lambda final de los llamadores de siempre se enlazaría a él.
    fun syncAll(ctx: Context, chatId: Long, cat: Catalog, firstImageCover: Boolean,
                limitOverride: Int? = null, progress: (String) -> Unit): Int {
        // Primero se busca el wdcat entre los últimos mensajes
        // (500/1000 según Ajustes): si existe, la galería parte
        // de él y se completa desde ese mensaje hasta el último
        // y hacia el inicio por tandas; si no existe, se
        // reconstruye sincronizando y el wdcat queda publicado
        // como último archivo del canal al final de cada tanda.
        progress("Buscando wdcat.bin entre los últimos ${maxSync(ctx, chatId)} mensajes…")
        try {
            val remote = fetchCatalog(ctx, chatId)
            if (remote != null) {
                val merged = mergeCatalogs(cat, remote)
                cat.entries.clear(); cat.entries.addAll(merged.entries)
                cat.playlists.clear(); cat.playlists.addAll(merged.playlists)
                cat.revision = merged.revision
                if (cat.syncCursor == 0L && remote.syncCursor != 0L) {
                    cat.syncCursor = remote.syncCursor
                    cat.syncComplete = remote.syncComplete }
                progress("wdcat.bin encontrado: ${cat.entries.size} fichas. " +
                    "Completando la galería desde ahí hasta el último mensaje y hacia el inicio…")
            } else progress("Sin wdcat.bin en los últimos mensajes: " +
                "sincronizando y reconstruyendo la galería; el wdcat quedará como último archivo.")
        } catch (e: Throwable) {
            progress("No se pudo leer el wdcat (${e.message}); sigo sincronizando la galería.")
        }
        // Una sincronización = novedades de arriba + ampliar
        // hacia el final hasta el número máximo de Ajustes:
        // con 1000 quedan 1000 en la galería; si se amplía a
        // 2000 y se sincroniza, se agregan los 1000 siguientes
        // al wdcat. No se escanea todo el canal de una vez.
        progress("Leyendo mensajes del canal (máximo ${maxSync(ctx, chatId)} en la galería)…")
        val total = syncOpen(ctx, chatId, cat, firstImageCover, limitOverride, false, progress)
        progress("Sincronización terminada: $total archivos nuevos, " +
            "${cat.entries.size} fichas en la galería, wdcat actualizado al final del canal." +
            if (cat.syncComplete) " Canal completo." else
            " Amplía el número máximo y vuelve a sincronizar para seguir hacia el principio.")
        return total
    }
    fun syncOpen(ctx: Context, chatId: Long, cat: Catalog, firstImageCoverIn: Boolean,
                 limitOverride: Int? = null, newOnly: Boolean = false,
                 progress: (String) -> Unit): Int {
        val firstImageCover = firstImageCoverIn ||
            normalizeTypeFilter(Store.channels(ctx)
                .find { it.chatId == chatId }?.typeFilter) == "multimedia"
        val limit = limitOverride ?: maxSync(ctx, chatId)
        val known = HashSet<Long>()
        val knownByMsg = HashMap<Long, Entry>()
        for (e in cat.entries) {
            known.add(e.originalMessageId); known.add(e.previewMessageId)
            knownByMsg[e.originalMessageId] = e
            for (part in e.parts) { known.add(part.messageId); knownByMsg[part.messageId] = e }
        }
        val maxKnown = known.maxOrNull() ?: 0L
        val collected = LinkedHashMap<Long, TdApi.Message>()
        var scannedNew = 0; var scannedOld = 0
        var reachedFrontier = false; var reachedEnd = false
        var newOldest = 0L; var oldOldest = 0L
        // Fase de novedades: desde el mensaje más reciente hasta
        // llegar a uno ya conocido (frontera) o agotar el cupo.
        val newCap = limit
        run {
            var from = 0L
            while (scannedNew < newCap) {
                val want = minOf(100, newCap - scannedNew)
                // +1 si TDLib va a repetir el mensaje cursor.
                val batch = Td.history(chatId, from, if (from != 0L) minOf(100, want + 1) else want)
                if (batch.isEmpty()) { reachedEnd = true; break }
                var stop = false; var freshInBatch = 0
                for (m in batch) {
                    if (m.id == from) continue
                    scannedNew++; freshInBatch++; from = m.id; newOldest = m.id
                    if (maxKnown > 0 && m.id <= maxKnown) { reachedFrontier = true; stop = true; break }
                    collected[m.id] = m
                }
                if (stop) break
                if (freshInBatch == 0 || batch.size < want) { reachedEnd = true; break }
            }
        }
        // Tanda antigua: exactamente hasta el límite de mensajes
        // desde el cursor guardado, ni uno más ni uno menos.
        // Ampliar hacia el final solo hasta el máximo de
        // Ajustes: lo que falte entre lo ya indexado y el límite.
        val oldCap = if (newOnly) 0 else maxOf(0, limit - cat.entries.size)
        if (cat.syncCursor != 0L && oldCap > 0) {
            var from = cat.syncCursor
            while (scannedOld < oldCap) {
                val want = minOf(100, oldCap - scannedOld)
                val batch = Td.history(chatId, from, minOf(100, want + 1))
                if (batch.isEmpty()) { reachedEnd = true; break }
                var freshInBatch = 0
                for (m in batch) {
                    // TDLib repite el mensaje cursor al principio de
                    // cada tanda: no cuenta ni se reprocesa.
                    if (m.id == from) continue
                    scannedOld++; freshInBatch++; from = m.id; oldOldest = m.id
                    collected[m.id] = m
                }
                if (freshInBatch == 0 || batch.size < want) { reachedEnd = true; break }
            }
        }
        progress("Mensajes leídos en esta tanda: ${scannedNew + scannedOld}; agrupando portadas y archivos…")
        val msgs = collected.values.sortedBy { it.id } // cronológico
        var added = 0
        var groupId: String? = cat.syncGroupId; var groupTitle: String? = cat.syncGroupTitle
        var groupSmall: String? = cat.syncGroupSmall; var groupNormal: String? = cat.syncGroupNormal
        for (m in msgs) {
            val name = docName(m.content)
            val cap = caption(m.content).trim()
            if (m.id in known) {
                val ke = knownByMsg[m.id]
                // Ficha ya indexada sin cifrar: se corrige con el
                // mensaje real (nombre de archivo como título,
                // como el índice de wdmedia), porque una ficha
                // vieja con la descripción como título rompía el
                // tipo y el agrupado aunque se resincronizara.
                if (firstImageCover && ke != null && !ke.encrypted &&
                    name != null && name != ke.title) {
                    if (ke.userText.isBlank() && cap.isNotEmpty() &&
                        cap != name) ke.userText = cap
                    else if (ke.userText.isBlank()) ke.userText = ke.title
                    ke.title = name
                    ke.parts.firstOrNull { it.messageId == m.id }
                        ?.let { it.remoteName = name }
                }
                if (firstImageCover && ke != null && isCoverImage(ke)) {
                    groupId = ke.groupId ?: ("g-" + ke.id)
                    groupTitle = ke.groupTitle ?: cleanEpisodeTitle(ke.title)
                    groupSmall = ke.coverSmall; groupNormal = ke.coverNormal
                } else if (firstImageCover && ke?.groupId != null) {
                    groupId = ke.groupId; groupTitle = ke.groupTitle
                    groupSmall = ke.coverSmall; groupNormal = ke.coverNormal
                }
                continue
            }
            if (isWdcatName(name, cap)) continue
            val file = Td.fileOf(m.content) ?: continue
            val contentMime = when (val c = m.content) {
                is TdApi.MessageVideo -> c.video?.mimeType
                is TdApi.MessageDocument -> c.document?.mimeType
                is TdApi.MessageAudio -> c.audio?.mimeType
                is TdApi.MessagePhoto -> "image/jpeg"
                is TdApi.MessageAnimation -> c.animation?.mimeType
                is TdApi.MessageSticker -> "image/webp"
                is TdApi.MessageVideoNote -> "video/mp4"
                else -> null }
            // Todo lo que Telegram muestra como imagen puede ser
            // portada: foto, documento de imagen (jpg/png/webp/
            // gif/heic/avif…), sticker webp/png y animación GIF.
            // La animación MP4 es vídeo, no portada.
            // Vídeo con previsualización (MessageVideo/VideoNote
            // y animación MP4) es archivo de vídeo, nunca imagen
            // ni portada, aunque en Telegram parezca una foto.
            val isImage = when (m.content) {
                is TdApi.MessageVideo, is TdApi.MessageVideoNote -> false
                is TdApi.MessagePhoto, is TdApi.MessageSticker -> true
                else -> typeOf(name ?: "", contentMime) == "image" }
            // Trozos cifrados huérfanos no se indexan: son archivos
            // muertos (se buscan desde ⋮), no fichas sin sentido.
            if (isDeadName(name)) continue
            // Escaneo Multimedia sin cifrar como wdmedia: solo
            // se indexa imagen, vídeo/audio o nombre con prefijo
            // numérico; txt, subtítulos y demás no entran en el
            // índice ni desplazan la secuencia portada/archivos.
            if (firstImageCover && !isImage &&
                typeOf(name ?: "", contentMime) == "other" &&
                !Regex("^\\d+_").containsMatchIn(name ?: "")) continue
            // Título = nombre de archivo, como wdmedia; la
            // descripción queda en el texto del usuario.
            val title = if (firstImageCover && name != null) name
                else cap.ifEmpty { name ?: "Archivo ${m.id}" }
            // Tipo y MIME por el contenido real del mensaje, no
            // solo por la extensión: un vídeo sin nombre de archivo
            // o con descripción sin extensión no debe quedar como
            // «other» y luego no reproducir desde el menú.
            val mime = contentMime ?: if (isImage) "image/jpeg" else null
            val type = when (m.content) {
                is TdApi.MessageVideo, is TdApi.MessageVideoNote -> "video"
                is TdApi.MessageAnimation ->
                    if (isImage) "image" else "video"
                is TdApi.MessageAudio -> "audio"
                is TdApi.MessagePhoto, is TdApi.MessageSticker -> "image"
                else -> if (isImage) "image" else typeOf(name ?: title, mime) }
            var small: String? = null; var normal: String? = null
            if (isImage) {
                // La portada se descarga entera (es una imagen) para
                // guardarla embebida como en la subida cifrada.
                try { val f = Td.downloadWhole(chatId, m.id)
                    val bmp = BitmapFactory.decodeFile(f.absolutePath)
                    small = coverB64(bmp, 320); normal = coverB64(bmp, 720) } catch (e: Exception) { }
            } else try { val thumb = when (val c = m.content) {
                    is TdApi.MessageVideo -> c.video?.thumbnail?.file
                    is TdApi.MessageDocument -> c.document?.thumbnail?.file
                    is TdApi.MessageAudio -> c.audio?.albumCoverThumbnail?.file
                    is TdApi.MessageAnimation -> c.animation?.thumbnail?.file
                    is TdApi.MessageSticker -> c.sticker?.thumbnail?.file
                    is TdApi.MessageVideoNote -> c.videoNote?.thumbnail?.file
                    else -> null }
                if (thumb != null) { val f = Td.downloadWholeById(thumb.id); val bmp = BitmapFactory.decodeFile(f.absolutePath)
                    small = coverB64(bmp, 320); normal = coverB64(bmp, 720) }
            } catch (e: Exception) { }
            if (firstImageCover && isImage) {
                groupId = "g-" + m.id; groupTitle = title.substringBeforeLast('.')
                groupSmall = small; groupNormal = normal
            } else if (firstImageCover && groupId != null) {
                if (groupSmall != null) small = groupSmall
                if (groupNormal != null) normal = groupNormal
            }
            val size = if (file.size > 0) file.size else file.expectedSize
            val dur = when (val c = m.content) { is TdApi.MessageVideo -> c.video?.duration?.toLong() ?: 0
                is TdApi.MessageVideoNote -> c.videoNote?.duration?.toLong() ?: 0
                is TdApi.MessageAudio -> c.audio?.duration?.toLong() ?: 0; else -> 0 }
            cat.entries.add(Entry(id = UUID.randomUUID().toString(), title = title, type = type, durationSec = dur,
                size = size, uploadedAt = nowIso(), encrypted = false, chatId = chatId, streaming = type in listOf("video", "audio"),
                mimeType = mime, originalMessageId = m.id, parts = mutableListOf(Part(m.id, file.remote?.id, file.remote?.uniqueId, name, size, size, null)),
                coverSmall = small, coverNormal = normal,
                userText = if (cap.isNotEmpty() && cap != title) cap else "",
                groupId = if (firstImageCover) groupId else null,
                groupTitle = if (firstImageCover) groupTitle else null))
            known.add(m.id); added++
            if (added % 25 == 0) { Store.saveCatalog(ctx, chatId, cat)
                progress("Sincronizando: $added añadidos (${msgs.size} mensajes en esta tanda)") }
        }
        // Orden de escaneo del catálogo y reagrupado Multimedia
        // por secuencia, como wdmedia: imagen abre grupo y los
        // archivos siguientes van dentro hasta la próxima
        // imagen, sin ordenar por el número inicial del nombre.
        val ordered = seriesOrder(dedupeEntries(cat.entries))
        cat.entries.clear(); cat.entries.addAll(ordered)
        if (firstImageCover) {
            rebuildMultimediaLibrary(cat.entries)
            val last = multimediaGroups(cat.entries).lastOrNull()
            groupId = last?.key; groupTitle = last?.title
            groupSmall = last?.head?.coverSmall
            groupNormal = last?.head?.coverNormal
        }
        val scanned = scannedNew + scannedOld
        val complete = reachedEnd || (cat.syncCursor == 0L && reachedFrontier)
        if (newOnly) {
            // Solo novedades: el cursor y el avance de la
            // sincronización por tandas quedan como estaban.
            lastSyncInfo = "Nuevos archivos: $added añadido(s) de " +
                "$scannedNew mensajes recientes revisados."
        } else if (complete) {
            cat.syncScanned += scanned
            lastSyncInfo = "Sincronización completa: ${cat.syncScanned} mensajes revisados en total, $added nuevos en esta tanda."
            cat.syncCursor = 0; cat.syncComplete = true; cat.syncScanned = 0
        } else {
            cat.syncScanned += scanned
            cat.syncCursor = if (oldOldest != 0L) oldOldest else newOldest
            cat.syncComplete = false
            lastSyncInfo = "Tanda de $scanned mensajes ($added nuevos; ${cat.syncScanned} revisados en total). " +
                "Quedan mensajes más antiguos por sincronizar: vuelve a sincronizar para seguir desde donde quedó."
        }
        cat.syncGroupId = groupId; cat.syncGroupTitle = groupTitle
        cat.syncGroupSmall = groupSmall; cat.syncGroupNormal = groupNormal
        progress("Guardando wdcat actualizado en el canal (${cat.entries.size} fichas)…")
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

    // Patrón de troceo al reconstruir/contar: el de este canal
    // (75 MB por defecto, como al subir). En el timeline:
    // 75, 75, 75… y un trozo por debajo de 75 cierra un
    // archivo completo.
    fun rebuildChunkMb(ctx: Context, chatId: Long): Int =
        Store.channelChunkMb(ctx, chatId)

    // Primer bloque en claro de un trozo cifrado (WDF1, WDF2 o
    // WDFD de doble cifrado, con contraseñas actuales o
    // anteriores), para detectar el tipo al reconstruir.
    private fun plainHeadOf(ctx: Context, chatId: Long, messageId: Long): ByteArray {
        val (fileId, remoteSize) = Td.fileRef(chatId, messageId)
        val head = Td.downloadRange(fileId, 0, minOf(80L, remoteSize).toInt())
        var lastError: Exception? = null
        for ((p1, p2) in passwordCandidates(ctx, chatId)) {
            try {
                return when {
                    Crypto.isWdfd(head) -> {
                        require(p2.isNotEmpty()) { "Falta la segunda contraseña" }
                        val outer = Crypto.GcmCtr(p2, head.copyOfRange(8, 24),
                            head.copyOfRange(24, 36))
                        val innerHead = outer.decrypt(0,
                            head.copyOfRange(36, minOf(head.size, 80)))
                        when {
                            Crypto.isWdf2(innerHead) -> {
                                val h = Crypto.parse2(innerHead, remoteSize - 52)
                                val cipher = Td.downloadRange(fileId,
                                    36 + h.cipherOff(0), h.plainLen(0) + 16)
                                Crypto.Dec2(h, p1).chunk(0,
                                    outer.decrypt(h.cipherOff(0), cipher))
                            }
                            Crypto.isWdf1(innerHead) -> {
                                val out = java.io.ByteArrayOutputStream()
                                Td.downloadWhole(chatId, messageId)
                                    .inputStream().use { i ->
                                        Crypto.decodeTo(i, out, p1, p2) }
                                out.toByteArray()
                            }
                            else -> innerHead
                        }
                    }
                    Crypto.isWdf2(head) -> {
                        val h = Crypto.parse2(head, remoteSize)
                        Crypto.Dec2(h, p1).chunk(0,
                            Td.downloadRange(fileId, h.cipherOff(0),
                                h.plainLen(0) + 16))
                    }
                    Crypto.isWdf1(head) -> {
                        val out = java.io.ByteArrayOutputStream()
                        Td.downloadWhole(chatId, messageId)
                            .inputStream().use { i ->
                                Crypto.decodeTo(i, out, p1, p2) }
                        out.toByteArray()
                    }
                    else -> head
                }
            } catch (e: Exception) { lastError = e }
        }
        throw lastError ?: Exception("No se pudo descifrar el primer trozo")
    }
    // «Reconstruir wdcat»: si el wdcat del canal no descifra o
    // está roto, se lista el canal por tandas (máximo de
    // sincronizados mensajes) y se reconstruye el catálogo:
    // archivos sin cifrar e imágenes como en Sincronizar, y
    // trozos cifrados agrupados por su preview y por tamaño de
    // trozo, con la portada descargada de la preview. El wdcat
    // antiguo no se borra hasta que el nuevo está publicado al
    // final (pushCatalog). Los títulos cifrados no se pueden
    // inventar: quedan como «Archivo recuperado N» con la
    // extensión detectada al descifrar el primer trozo.
    fun rebuildCatalog(ctx: Context, chatId: Long, cat: Catalog,
                       firstCover: Boolean, progress: (String) -> Unit): String {
        Td.openChat(chatId)
        val remote = try { fetchCatalog(ctx, chatId) } catch (e: Throwable) { null }
        if (remote != null) {
            val merged = mergeCatalogs(cat, remote)
            cat.entries.clear(); cat.entries.addAll(merged.entries)
            cat.playlists.clear(); cat.playlists.addAll(merged.playlists)
            cat.revision = merged.revision
            val scannedAt = lastCatalogScanned
            pushCatalog(ctx, chatId, cat)
            return "El wdcat sí se pudo leer (${remote.entries.size} fichas, " +
                "encontrado tras revisar $scannedAt mensajes) y quedó " +
                "republicado al final del canal. No hizo falta reconstruirlo."
        }
        val password = Store.effectivePassword(ctx, chatId)
        val limit = maxSync(ctx, chatId)
        val known = HashSet<Long>()
        for (e in cat.entries) {
            known.add(e.originalMessageId); known.add(e.previewMessageId)
            for (part in e.parts) known.add(part.messageId)
        }
        val collected = LinkedHashMap<Long, TdApi.Message>()
        var from = 0L; var scanned = 0; var reachedEnd = false
        while (scanned < limit) {
            val batch = Td.history(chatId, from, minOf(100, limit - scanned))
            if (batch.isEmpty()) { reachedEnd = true; break }
            for (m in batch) {
                if (m.id == from) continue
                scanned++; from = m.id; collected[m.id] = m
            }
            progress("Reconstruyendo wdcat: $scanned mensajes listados")
            if (batch.size < 100) { reachedEnd = true; break }
        }
        val msgs = collected.values.sortedBy { it.id }
        var recovered = 0; var covers = 0
        var pendingPreview = 0L
        var curParts = mutableListOf<Part>()
        var curPreview = 0L
        var curPlain = 0L
        var curTitle = ""
        fun sniff(head: ByteArray): Pair<String, String> {
            fun at(off: Int, txt: String) = head.size >= off + txt.length &&
                String(head, off, txt.length) == txt
            return when {
                at(8, "avif") || at(8, "avis") -> "image" to "avif"
                at(8, "heic") || at(8, "heix") || at(8, "hevc") ||
                    at(8, "mif1") || at(8, "msf1") -> "image" to "heic"
                at(4, "ftyp") -> "video" to "mp4"
                head.size > 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() -> "video" to "mkv"
                at(0, "ID3") || (head.size > 1 && head[0] == 0xFF.toByte() &&
                    (head[1].toInt() and 0xE0) == 0xE0) -> "audio" to "mp3"
                at(0, "fLaC") -> "audio" to "flac"
                at(0, "OggS") -> "audio" to "ogg"
                head.size > 3 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() -> "image" to "jpg"
                at(1, "PNG") -> "image" to "png"
                at(0, "GIF8") -> "image" to "gif"
                at(0, "RIFF") && at(8, "WEBP") -> "image" to "webp"
                at(0, "BM") -> "image" to "bmp"
                at(0, "II*") || at(0, "MM\u0000*") -> "image" to "tiff"
                head.size > 2 && head[0] == 0xFF.toByte() &&
                    head[1] == 0x0A.toByte() -> "image" to "jxl"
                at(0, "%PDF") -> "other" to "pdf"
                at(0, "PK") -> "other" to "epub"
                else -> "other" to "bin"
            }
        }
        fun flushEncrypted() {
            if (curParts.isEmpty()) return
            recovered++
            var type = "other"; var ext = "bin"
            var small: String? = null; var normal: String? = null
            // Primera pasada sin preview: el wdcat se reconstruye
            // aunque no haya imágenes; las portadas se descargan
            // en la segunda pasada, ya con el catálogo publicado.
            // Tipo real descifrando el primer bloque del primer trozo.
            if (password.isNotEmpty()) try {
                val plainHead = plainHeadOf(ctx, chatId, curParts.first().messageId)
                val (t, x) = sniff(plainHead); type = t; ext = x
            } catch (e: Exception) { }
            val cleanTitle = curTitle.trim()
                .takeIf { it.isNotEmpty() && it.lowercase() !in
                    listOf("preview.bin", "preview.jpg", "wdcat.bin", "wdcat.json") }
            val title = when {
                cleanTitle == null -> "Archivo recuperado $recovered.$ext"
                cleanTitle.substringAfterLast('.', "").length in 2..5 -> cleanTitle
                ext != "bin" -> "$cleanTitle.$ext"
                else -> cleanTitle
            }
            val entry = Entry(id = UUID.randomUUID().toString(),
                title = title, type = type,
                size = curPlain, uploadedAt = nowIso(), encrypted = true,
                chunkMb = rebuildChunkMb(ctx, chatId),
                chatId = chatId, streaming = type in listOf("video", "audio"),
                format = if (curParts.size > 1) "PARTS" else curParts.first().format,
                originalMessageId = curParts.first().messageId,
                previewMessageId = curPreview,
                parts = curParts.toMutableList(),
                coverSmall = small, coverNormal = normal)
            cat.entries.add(entry)
            Store.saveCatalog(ctx, chatId, cat)
            progress("Reconstruyendo wdcat: $recovered archivos cifrados recuperados")
            curParts = mutableListOf(); curPreview = 0; curPlain = 0; curTitle = ""
        }
        for (m in msgs) {
            if (m.id in known) continue
            val name = docName(m.content)
            if (isWdcatName(name, caption(m.content))) { flushEncrypted(); continue }
            val file = Td.fileOf(m.content) ?: continue
            val lower = (name ?: "").lowercase()
            when {
                lower == "preview.bin" || lower == "preview.jpg" -> {
                    flushEncrypted(); pendingPreview = m.id
                    curTitle = caption(m.content).trim()
                }
                isDeadName(name) && !Regex(".*\\.part\\d{3}$").matches(lower) -> {
                    if (password.isEmpty())
                        throw Exception("Hay trozos cifrados pero falta la contraseña de este canal en Ajustes: " +
                            "sin ella no se puede reconstruir el wdcat.")
                    if (curParts.isEmpty()) curPreview = pendingPreview
                    pendingPreview = 0
                    // Título del texto del mensaje o del nombre
                    // del archivo cuando no es el trozo opaco.
                    if (curTitle.isEmpty()) curTitle = caption(m.content).trim()
                        .ifEmpty { if (isDeadName(name)) "" else name ?: "" }
                    val remoteSize = if (file.size > 0) file.size else file.expectedSize
                    var format: String? = null; var plainSize = remoteSize
                    try {
                        val head = Td.downloadRange(file.id, 0, minOf(80L, remoteSize).toInt())
                        when {
                            Crypto.isWdfd(head) -> { format = "WDFD"
                                plainSize = maxOf(0, remoteSize - 100)
                                // Tamaño en claro exacto del WDF2
                                // interior, para el patrón de troceo.
                                for ((p1, p2) in passwordCandidates(ctx, chatId)) {
                                    if (p2.isEmpty()) continue
                                    try {
                                        val outer = Crypto.GcmCtr(p2,
                                            head.copyOfRange(8, 24),
                                            head.copyOfRange(24, 36))
                                        val innerHead = outer.decrypt(0,
                                            head.copyOfRange(36, minOf(head.size, 80)))
                                        if (Crypto.isWdf2(innerHead))
                                            plainSize = Crypto.parse2(innerHead,
                                                remoteSize - 52).plainSize
                                        break
                                    } catch (e: Exception) { }
                                } }
                            Crypto.isWdf2(head) -> { format = "WDF2"
                                plainSize = Crypto.parse2(head, remoteSize).plainSize }
                            Crypto.isWdf1(head) -> { format = "WDF1"
                                plainSize = maxOf(0, remoteSize - 48) }
                        }
                    } catch (e: Exception) { }
                    curParts.add(Part(m.id, file.remote?.id, file.remote?.uniqueId,
                        name, plainSize, remoteSize, format,
                        curParts.size, chatId))
                    curPlain += plainSize
                    // Patrón 75, 75, 75…: trozo por debajo del
                    // tamaño de troceo = último de ese archivo.
                    val chunkBytes = rebuildChunkMb(ctx, chatId).toLong() * 1024 * 1024
                    if (plainSize < chunkBytes) flushEncrypted()
                }
                else -> { flushEncrypted(); pendingPreview = 0 }
            }
        }
        flushEncrypted()
        // Archivos sin cifrar, imágenes/portadas y agrupado
        // Multimedia: la misma sincronización de siempre, que
        // además publica el wdcat nuevo al final. El antiguo
        // roto solo se retira tras esa publicación.
        cat.syncCursor = 0; cat.syncScanned = 0; cat.syncComplete = false
        val plainAdded = syncAll(ctx, chatId, cat, firstCover, null, progress)
        // Segunda pasada: portadas que falten, descargando la
        // imagen de cada archivo (preview/miniatura; captura si
        // es razonable), ya con el wdcat reconstruido publicado.
        var moreCovers = 0
        for (e in cat.entries.filter { it.coverSmall == null && it.coverNormal == null }) {
            try { if (fetchPreview(ctx, chatId, e)) moreCovers++ } catch (e: Exception) { }
        }
        if (moreCovers > 0) pushCatalog(ctx, chatId, cat)
        return "wdcat reconstruido: $scanned mensajes listados" +
            (if (reachedEnd) " (canal entero)" else " (tanda de $limit; vuelve a reconstruir/sincronizar para seguir hacia atrás)") +
            ", $recovered archivos completos cifrados recuperados, $plainAdded sin cifrar añadidos, " +
            "${covers + moreCovers} portadas descargadas en la segunda pasada. El wdcat nuevo quedó al final del canal."
    }
    // «Reconstruir wdcat parcialmente»: reconstruye el número
    // de archivos pedido y guarda el avance (segmento y último
    // mensaje procesado); al darle otra vez continúa desde ahí
    // hacia adelante sin repetir. La galería se va cargando
    // según reconstruye (progreso + catálogo local guardado).
    fun rebuildCatalogPartial(ctx: Context, chatId: Long, cat: Catalog,
                              firstCover: Boolean, maxFiles: Int,
                              progress: (String) -> Unit): String {
        Td.openChat(chatId)
        val want = maxFiles.coerceIn(1, 100000)
        val password = Store.effectivePassword(ctx, chatId)
        val limit = maxSync(ctx, chatId)
        var top = Store.get(ctx, "partial_top_$chatId").toLongOrNull() ?: 0L
        var nextId = Store.get(ctx, "partial_next_$chatId").toLongOrNull() ?: 0L
        val known = HashSet<Long>()
        for (e in cat.entries) {
            known.add(e.originalMessageId); known.add(e.previewMessageId)
            for (part in e.parts) known.add(part.messageId)
        }
        val collected = LinkedHashMap<Long, TdApi.Message>()
        var from = top; var scanned = 0; var reachedEnd = false
        while (scanned < limit) {
            val batch = Td.history(chatId, from, minOf(100, limit - scanned))
            if (batch.isEmpty()) { reachedEnd = true; break }
            for (m in batch) {
                if (m.id == from) continue
                scanned++; from = m.id; collected[m.id] = m
            }
            if (batch.size < 100) { reachedEnd = true; break }
        }
        val msgs = collected.values.filter { it.id > nextId }.sortedBy { it.id }
        var done = 0; var lastProcessed = nextId
        var pendingPreview = 0L; var curParts = mutableListOf<Part>()
        var curPreview = 0L; var curPlain = 0L; var curTitle = ""
        var groupId: String? = null; var groupTitle: String? = null
        var groupSmall: String? = null; var groupNormal: String? = null
        fun flushEncrypted(): Boolean {
            if (curParts.isEmpty()) return false
            var type = "other"; var ext = "bin"
            if (password.isNotEmpty()) try {
                val plainHead = plainHeadOf(ctx, chatId, curParts.first().messageId)
                val txt = String(plainHead, Charsets.ISO_8859_1)
                when {
                    txt.length > 12 && txt.substring(8, 12) in
                        listOf("avif", "avis") -> { type = "image"; ext = "avif" }
                    txt.length > 12 && txt.substring(8, 12) in
                        listOf("heic", "heix", "hevc", "mif1", "msf1") ->
                        { type = "image"; ext = "heic" }
                    txt.length > 8 && txt.substring(4, 8) == "ftyp" -> { type = "video"; ext = "mp4" }
                    plainHead.size > 4 && plainHead[0] == 0x1A.toByte() -> { type = "video"; ext = "mkv" }
                    txt.startsWith("ID3") -> { type = "audio"; ext = "mp3" }
                    txt.startsWith("fLaC") -> { type = "audio"; ext = "flac" }
                    txt.startsWith("OggS") -> { type = "audio"; ext = "ogg" }
                    plainHead.size > 3 && plainHead[0] == 0xFF.toByte() &&
                        plainHead[1] == 0xD8.toByte() -> { type = "image"; ext = "jpg" }
                    txt.length > 4 && txt.substring(1, 4) == "PNG" -> { type = "image"; ext = "png" }
                    txt.startsWith("GIF8") -> { type = "image"; ext = "gif" }
                    txt.startsWith("RIFF") && txt.length > 12 &&
                        txt.substring(8, 12) == "WEBP" -> { type = "image"; ext = "webp" }
                    txt.startsWith("BM") -> { type = "image"; ext = "bmp" }
                    txt.startsWith("%PDF") -> { type = "other"; ext = "pdf" }
                }
            } catch (e: Exception) { }
            val clean = curTitle.trim().takeIf { it.isNotEmpty() &&
                it.lowercase() !in listOf("preview.bin", "preview.jpg", "wdcat.bin", "wdcat.json", "null") }
            val title = when {
                clean == null -> "Archivo recuperado ${done + 1}.$ext"
                clean.substringAfterLast('.', "").length in 2..5 -> clean
                ext != "bin" -> "$clean.$ext"
                else -> clean }
            cat.entries.add(Entry(id = UUID.randomUUID().toString(), title = title,
                type = type, size = curPlain, uploadedAt = nowIso(), encrypted = true,
                chunkMb = rebuildChunkMb(ctx, chatId), chatId = chatId,
                streaming = type in listOf("video", "audio"),
                format = if (curParts.size > 1) "PARTS" else curParts.first().format,
                originalMessageId = curParts.first().messageId,
                previewMessageId = curPreview, parts = curParts.toMutableList(),
                groupId = groupId, groupTitle = groupTitle,
                coverSmall = groupSmall, coverNormal = groupNormal))
            curParts = mutableListOf(); curPreview = 0; curPlain = 0; curTitle = ""
            done++; Store.saveCatalog(ctx, chatId, cat)
            progress("Reconstruyendo parcialmente: $done de $want archivos en la galería")
            return true
        }
        for (m in msgs) {
            if (done >= want) break
            lastProcessed = m.id
            if (m.id in known) continue
            val name = docName(m.content)
            if (isWdcatName(name, caption(m.content))) { flushEncrypted(); continue }
            val file = Td.fileOf(m.content) ?: continue
            val lower = (name ?: "").lowercase()
            when {
                lower == "preview.bin" || lower == "preview.jpg" -> {
                    flushEncrypted(); pendingPreview = m.id
                    curTitle = caption(m.content).trim() }
                isDeadName(name) && !Regex(".*\\.part\\d{3}$").matches(lower) -> {
                    if (password.isEmpty()) throw Exception(
                        "Hay trozos cifrados pero falta la contraseña de este canal en Ajustes.")
                    if (curParts.isEmpty()) curPreview = pendingPreview
                    pendingPreview = 0
                    if (curTitle.isEmpty()) curTitle = caption(m.content).trim()
                    val remoteSize = if (file.size > 0) file.size else file.expectedSize
                    var format: String? = null; var plainSize = remoteSize
                    try {
                        val head = Td.downloadRange(file.id, 0, minOf(80L, remoteSize).toInt())
                        when {
                            Crypto.isWdfd(head) -> { format = "WDFD"
                                plainSize = maxOf(0, remoteSize - 100)
                                // Tamaño en claro exacto del WDF2
                                // interior, para el patrón de troceo.
                                for ((p1, p2) in passwordCandidates(ctx, chatId)) {
                                    if (p2.isEmpty()) continue
                                    try {
                                        val outer = Crypto.GcmCtr(p2,
                                            head.copyOfRange(8, 24),
                                            head.copyOfRange(24, 36))
                                        val innerHead = outer.decrypt(0,
                                            head.copyOfRange(36, minOf(head.size, 80)))
                                        if (Crypto.isWdf2(innerHead))
                                            plainSize = Crypto.parse2(innerHead,
                                                remoteSize - 52).plainSize
                                        break
                                    } catch (e: Exception) { }
                                } }
                            Crypto.isWdf2(head) -> { format = "WDF2"
                                plainSize = Crypto.parse2(head, remoteSize).plainSize }
                            Crypto.isWdf1(head) -> { format = "WDF1"
                                plainSize = maxOf(0, remoteSize - 48) }
                        }
                    } catch (e: Exception) { }
                    curParts.add(Part(m.id, file.remote?.id, file.remote?.uniqueId,
                        name, plainSize, remoteSize, format,
                        curParts.size, chatId))
                    curPlain += plainSize
                    val chunkBytes = rebuildChunkMb(ctx, chatId).toLong() * 1024 * 1024
                    if (plainSize < chunkBytes) flushEncrypted()
                }
                else -> {
                    flushEncrypted(); pendingPreview = 0
                    if (done >= want) break
                    val cap = caption(m.content).trim()
                    val title = cap.ifEmpty { name ?: "Archivo ${m.id}" }
                    val mime = when (val c = m.content) {
                        is TdApi.MessageVideo -> c.video?.mimeType
                        is TdApi.MessageDocument -> c.document?.mimeType
                        is TdApi.MessageAudio -> c.audio?.mimeType
                        is TdApi.MessagePhoto -> "image/jpeg"
                        else -> null }
                    val isImage = m.content is TdApi.MessagePhoto ||
                        typeOf(name ?: "", mime) == "image"
                    val type = when (m.content) {
                        is TdApi.MessageVideo, is TdApi.MessageAnimation -> "video"
                        is TdApi.MessageAudio -> "audio"
                        is TdApi.MessagePhoto -> "image"
                        else -> if (isImage) "image" else typeOf(name ?: title, mime) }
                    var small: String? = null; var normal: String? = null
                    if (isImage) try {
                        val f = Td.downloadWhole(chatId, m.id)
                        val bmp = BitmapFactory.decodeFile(f.absolutePath)
                        small = coverB64(bmp, 320); normal = coverB64(bmp, 720)
                    } catch (e: Exception) { }
                    if (firstCover && isImage) {
                        groupId = "g-" + m.id
                        groupTitle = title.substringBeforeLast('.')
                        groupSmall = small; groupNormal = normal
                    } else if (firstCover && groupId != null) {
                        if (groupSmall != null) small = groupSmall
                        if (groupNormal != null) normal = groupNormal
                    }
                    val size = if (file.size > 0) file.size else file.expectedSize
                    val dur = when (val c = m.content) {
                        is TdApi.MessageVideo -> c.video?.duration?.toLong() ?: 0
                        is TdApi.MessageAudio -> c.audio?.duration?.toLong() ?: 0
                        else -> 0 }
                    cat.entries.add(Entry(id = UUID.randomUUID().toString(),
                        title = title, type = type, durationSec = dur, size = size,
                        uploadedAt = nowIso(), encrypted = false, chatId = chatId,
                        streaming = type in listOf("video", "audio"), mimeType = mime,
                        originalMessageId = m.id,
                        parts = mutableListOf(Part(m.id, file.remote?.id,
                            file.remote?.uniqueId, name, size, size, null)),
                        coverSmall = small, coverNormal = normal,
                        groupId = if (firstCover) groupId else null,
                        groupTitle = if (firstCover) groupTitle else null))
                    done++; Store.saveCatalog(ctx, chatId, cat)
                    progress("Reconstruyendo parcialmente: $done de $want archivos en la galería")
                }
            }
        }
        if (done < want) flushEncrypted()
        val segmentDone = msgs.all { it.id <= lastProcessed } || done < want
        if (segmentDone) {
            if (reachedEnd) { top = 0; nextId = 0 }
            else { top = collected.keys.minOrNull() ?: 0; nextId = 0 }
        } else nextId = lastProcessed
        Store.put(ctx, "partial_top_$chatId", top.toString())
        Store.put(ctx, "partial_next_$chatId", nextId.toString())
        // Portadas de lo reconstruido en esta pasada.
        var covers = 0
        for (e in cat.entries.filter { it.coverSmall == null && it.coverNormal == null }) {
            try { if (fetchPreviewCheap(ctx, chatId, e)) covers++ } catch (e: Exception) { } }
        pushCatalog(ctx, chatId, cat)
        return "Reconstrucción parcial: $done archivo(s) reconstruidos de $want pedidos, " +
            "$covers portadas. " + if (reachedEnd && segmentDone)
            "Canal completado: el avance volvió al principio."
            else "Avance guardado: dale otra vez a «Reconstruir wdcat parcialmente» para seguir desde donde quedó."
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
                if (isWdcatName(name, caption(m.content))) continue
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
    data class EncryptedCount(val scanned: Int, val limit: Int, val encryptedEntries: Int,
        val encryptedChunks: Int, val unloadedChunks: Int, val plainFiles: Int, val reachedEnd: Boolean, val totalEntries: Int,
        val encryptedFiles: Int = 0, val unloadedFiles: Int = 0)
    // «Saber el número de archivos»: escaneo por tandas (como
    // máximo «Número máximo de sincronizados» mensajes, para no
    // arriesgar un baneo) que cuenta los trozos cifrados del canal
    // y cuántos no están cargados en el wdcat. No modifica nada:
    // cargar/sincronizar es el paso siguiente, si Ángel quiere.
    fun countEncrypted(ctx: Context, chatId: Long, cat: Catalog, progress: (String) -> Unit): EncryptedCount {
        Td.openChat(chatId)
        val refs = cat.entries.flatMap { e -> e.parts.map { it.messageId } + listOf(e.originalMessageId, e.previewMessageId) }.toSet()
        val limit = maxSync(ctx, chatId)
        var from = 0L; var scanned = 0; var chunks = 0; var unloaded = 0; var plain = 0
        var reachedEnd = false
        val collected = mutableListOf<TdApi.Message>()
        while (scanned < limit) {
            val batch = Td.history(chatId, from, minOf(100, limit - scanned))
            if (batch.isEmpty()) { reachedEnd = true; break }
            for (m in batch) {
                if (m.id == from) continue
                scanned++; from = m.id; collected.add(m)
                val name = docName(m.content)
                if (isWdcatName(name, caption(m.content))) continue
                if (Td.fileOf(m.content) == null) continue
                if (isDeadName(name) && !(name ?: "").lowercase().endsWith(".jpg")) {
                    if (!Regex(".*\\.part\\d{3}$").matches((name ?: "").lowercase())) {
                        chunks++; if (m.id !in refs) unloaded++
                    }
                } else if ((name ?: "").lowercase() != "preview.jpg") plain++
            }
            progress("Escaneando canal: $scanned mensajes revisados, $chunks trozos cifrados")
            if (batch.size < 100) { reachedEnd = true; break }
        }
        // Archivos completos cifrados, no trozos sueltos: en orden
        // de canal, la preview abre archivo y los trozos opacos
        // siguientes son suyos hasta la próxima preview, un
        // archivo sin cifrar, el wdcat o un trozo no lleno.
        var files = 0; var unloadedFiles = 0
        var inFile = false; var fileLoaded = false; var lastWasFull = false
        fun closeFile() {
            if (inFile) { files++; if (!fileLoaded) unloadedFiles++ }
            inFile = false; fileLoaded = false; lastWasFull = false
        }
        for (m in collected.sortedBy { it.id }) {
            val name = docName(m.content); val lower = (name ?: "").lowercase()
            when {
                isWdcatName(name, caption(m.content)) -> closeFile()
                lower == "preview.bin" || lower == "preview.jpg" -> closeFile()
                isDeadName(name) && !Regex(".*\\.part\\d{3}$").matches(lower) -> {
                    if (!inFile || !lastWasFull) { closeFile(); inFile = true }
                    if (m.id in refs) fileLoaded = true
                    val f = Td.fileOf(m.content)
                    val remote = if ((f?.size ?: 0) > 0) f!!.size else f?.expectedSize ?: 0
                    lastWasFull = remote >= rebuildChunkMb(ctx, chatId).toLong() * 1024 * 1024
                }
                Td.fileOf(m.content) != null -> closeFile()
            }
        }
        closeFile()
        return EncryptedCount(scanned, limit, cat.entries.count { it.encrypted },
            chunks, unloaded, plain, reachedEnd, cat.entries.size, files, unloadedFiles)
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
                var bytes: ByteArray? = null
                if (!Crypto.isWdf1(head) && !Crypto.isWdfd(head)) bytes = f.readBytes()
                else for ((p1, p2) in passwordCandidates(ctx, chatId)) {
                    try { val out = java.io.ByteArrayOutputStream()
                        f.inputStream().use { i -> Crypto.decodeTo(i, out, p1, p2) }
                        bytes = out.toByteArray(); break
                    } catch (x: Exception) { }
                }
                if (bytes != null &&
                    applyBmp(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)))
                    return true }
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
