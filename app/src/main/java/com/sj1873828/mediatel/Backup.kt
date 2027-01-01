package com.sj1873828.mediatel

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Copia completa mediatel (`.mediatel`; antes `.wdfotos`),
// idéntica por dentro a la de ytdltel/wdFotos:
// zip cifrado entero con WDF1 (AES-256-GCM + PBKDF2-HMAC-SHA256
// 120.000 iteraciones, AAD "wdFotos-telegram-v1") con
// meta.json {app:"wdFotos", kind:"full-backup", version:1,
// appVersion, prefs:{k:{t,v}}, secure}, wdfotos_telegram.json
// (histórico) y tdlib/** (sesión TDLib). Una copia de ytdltel o
// wdFotos se importa aquí y una de mediatel se importa allí: al
// importar se conservan además todas las claves originales
// (prefs y secretos) para que exportar de vuelta no pierda nada.
// Autor: Ángel
object WdFotosBackup {

    // secreto wdFotos -> secreto mediatel
    private val secureMap = mapOf(
        "telegram_bot_token" to "bot_token",
        "telegram_api_id" to "api_id",
        "telegram_api_hash" to "api_hash",
        "telegram_phone" to "phone",
        "encryption_password_secure" to "encryption_password",
        // Segunda contraseña del doble cifrado: viaja dentro de la
        // copia cifrada, como en cloudtel.
        "encryption_password_2_secure" to "encryption_password_2"
    )

    // Nombre con fecha y hora, como pidió Ángel:
    // 2027-01-01_23-56_mediatel.mediatel (con guion en la hora,
    // porque «:» no es válido en nombres de archivo).
    fun exportFileName(now: Date = Date()): String =
        SimpleDateFormat("yyyy-MM-dd_HH-mm'_mediatel.mediatel'",
            Locale.US).format(now)

    // Escribe en trozos de 64 KiB: un write() gigante atraviesa
    // los buffers y llega entero al cifrador (OOM al exportar).
    private fun writeChunked(out: OutputStream, bytes: ByteArray) {
        var pos = 0
        while (pos < bytes.size) {
            val n = minOf(64 * 1024, bytes.size - pos)
            out.write(bytes, pos, n); pos += n
        }
    }
    private fun readCapped(input: InputStream, cap: Int): ByteArray {
        val out = ByteArrayOutputStream(); val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf); if (n < 0) break
            if (out.size() + n > cap)
                throw Exception("meta.json demasiado grande en la copia")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun rawPrefs(context: Context) =
        context.getSharedPreferences("pho_prefs", Context.MODE_PRIVATE)

    // Canales a exportar: null = todos; si viene el conjunto de
    // ids marcados en el selector, solo esos, con sus
    // contraseñas y ajustes por canal y su histórico. Los
    // desmarcados no viajan en la copia.
    private fun selectedChannels(context: Context, selectedChatIds: Set<Long>?): List<Channel> {
        val all = Store.channels(context)
        return if (selectedChatIds == null) all
            else all.filter { it.chatId in selectedChatIds }
    }

    // Exporta a un archivo temporal en streaming: zip cifrado
    // WDF1 escrito trozo a trozo, sin cargar la copia entera en
    // memoria. Antes se construían el zip, el cifrado, la
    // relectura y la verificación como ByteArray completos (la
    // sesión TDLib y las portadas del histórico pesan mucho) y
    // la app se cerraba por falta de memoria o dejaba el archivo
    // a medias. Devuelve canales y fichas verificados dentro.
    fun exportToFile(context: Context, password: String,
                     selectedChatIds: Set<Long>?,
                     output: File): Pair<Int, Int> {
        require(password.isNotEmpty()) {
            "Escribe una contraseña para la copia" }
        val wasStarted = Td.started
        if (wasStarted && !Td.close())
            throw Exception("Telegram no terminó de cerrar su sesión: " +
                "espera unos segundos y repite la exportación, para " +
                "que la copia no salga incompleta")
        try {
            output.parentFile?.mkdirs()
            BufferedOutputStream(output.outputStream()).use { raw ->
                Crypto.Encrypt1OutputStream(raw, password).use { encrypted ->
                    ZipOutputStream(BufferedOutputStream(encrypted)).use { zip ->
                        zip.putNextEntry(ZipEntry("meta.json"))
                        writeChunked(zip, collectMeta(context, selectedChatIds)
                            .toString().toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                        zip.putNextEntry(ZipEntry("wdfotos_telegram.json"))
                        writeHistory(zip, context, selectedChatIds)
                        zip.closeEntry()
                        val tdlibDir = File(context.filesDir, "tdlib")
                        if (tdlibDir.exists()) {
                            tdlibDir.walkTopDown().filter { it.isFile }
                                .sortedBy { it.path }.forEach { file ->
                                    val rel = file.relativeTo(tdlibDir).path
                                    zip.putNextEntry(ZipEntry("tdlib/$rel"))
                                    file.inputStream().buffered().use { it.copyTo(zip, 64 * 1024) }
                                    zip.closeEntry()
                                }
                        }
                    }
                }
            }
            if (output.length() <= 32)
                throw Exception("La copia exportada quedó vacía")
            return output.inputStream().use {
                verifyExportStream(context, it, password, selectedChatIds) }
        } finally {
            if (wasStarted && Store.secret(context, "api_id").isNotEmpty())
                Td.start(context)
        }
    }

    private fun collectMeta(context: Context, selectedChatIds: Set<Long>?): JSONObject {
        val channels = selectedChannels(context, selectedChatIds)
        val prefMap = JSONObject()
        fun putPref(key: String, value: Any) {
            val item = JSONObject()
            when (value) {
                is String -> item.put("t", "s").put("v", value)
                is Boolean -> item.put("t", "b").put("v", value)
                is Int -> item.put("t", "i").put("v", value)
                is Long -> item.put("t", "i").put("v", value)
                is Float -> item.put("t", "d").put("v", value.toDouble())
                is Set<*> -> item.put("t", "l")
                    .put("v", JSONArray(value.map { it.toString() }))
                else -> return
            }
            prefMap.put(key, item)
        }
        // Claves originales de wdFotos importadas antes, tal cual,
        // pero acotadas: claves heredadas de histórico/portadas en
        // prefs hacían una meta.json de 271 MB y la exportación
        // cerraba por OutOfMemoryError en Cipher.update (Ángel,
        // 2027-01-01). La configuración real son valores pequeños;
        // el histórico va en su archivo y la estructura se
        // reconstruye del wdcat al importar.
        var rawBudget = 2_000_000
        for ((key, value) in rawPrefs(context).all) {
            if (value is String) {
                if (value.length > 20_000 || value.length > rawBudget)
                    continue
                rawBudget -= value.length
            }
            if (value != null) putPref(key, value)
        }
        // Estado actual de mediatel, en claves de wdFotos.
        val first = channels.firstOrNull()
        putPref("wd_telegram_target_chat_id", first?.chatId?.toString() ?: "")
        putPref("wd_telegram_target_chat_title", first?.title ?: "")
        putPref("wd_telegram_topic_id", Store.get(context, "topic_id"))
        putPref("wd_telegram_encrypt", Store.getBool(context, "encrypt", true))
        putPref("wd_device_id", Store.get(context, "device_id"))
        // Ajustes propios de mediatel (las demás apps los conservan
        // como claves originales al reexportar).
        putPref("mediatel_channels", JSONArray().apply {
            channels.forEach {
                put(JSONObject().put("chatId", it.chatId).put("title", it.title).put("customName", it.customName).put("typeFilter", it.typeFilter).put("maxSync", it.maxSync).put("chunkMb", Store.normalizeChunkMb(it.chunkMb)).put("visible", it.visible).put("kind", it.kind))
            }
        }.toString())
        // Los mismos canales en las claves de cloudtel, para que
        // una copia de mediatel se importe en cloudtel igual que
        // una suya: principal, destino y troceo incluidos.
        putPref("cloudtel_chats", JSONArray().apply {
            channels.forEach {
                put(JSONObject().put("chatId", it.chatId).put("title", it.title)
                    .put("kind", it.kind).put("customName", it.customName)
                    .put("typeFilter", it.typeFilter).put("maxSync", it.maxSync))
            }
        }.toString())
        putPref("cloudtel_primary_chat", first?.chatId ?: 0L)
        putPref("cloudtel_target_chat", first?.chatId ?: 0L)
        putPref("cloudtel_chunk_mb", Store.generalChunkMb(context))
        putPref("mediatel_chunk_mb", Store.generalChunkMb(context))
        putPref("mediatel_capture_sec", Store.getInt(context, "capture_sec", 30))
        putPref("mediatel_webdav_url", Store.get(context, "webdav_url"))
        putPref("mediatel_webdav_user", Store.get(context, "webdav_user"))
        // Resto de ajustes propios: la copia es completa también
        // en tipo de dispositivo, vista, orden y reproductor.
        putPref("mediatel_device_type", Store.get(context, "device_type", "movil"))
        putPref("mediatel_view", Store.get(context, "view", "Galería"))
        putPref("mediatel_sort", Store.get(context, "sort", "recientes"))
        putPref("mediatel_first_cover", Store.getBool(context, "first_cover", false))
        putPref("mediatel_external_player", Store.getBool(context, "external_player", false))
        putPref("mediatel_pref_audio_lang", Store.get(context, "pref_audio_lang", "es"))
        putPref("mediatel_pref_text_lang", Store.get(context, "pref_text_lang"))
        putPref("mediatel_playback_speed", Store.get(context, "playback_speed", "1"))

        val secure = JSONObject()
        // Secretos originales conservados de una importación anterior.
        for (key in Store.rawSecretKeys(context)) {
            // Las contraseñas por canal se exportan desde el estado
            // actual (abajo), no desde una copia anterior.
            if (key.startsWith("mediatel_channel_password_") ||
                key.startsWith("mediatel_channel_password2_") ||
                key.startsWith("mediatel_channel_access_") ||
                key.startsWith("mediatel_password_prev") ||
                key.startsWith("mediatel_password2_prev")) continue
            val value = Store.secret(context, "raw_$key")
            // Secretos reales (tokens, contraseñas) son cortos; un
            // valor enorme heredado no viaja y no revienta la copia.
            if (value.isNotEmpty() && value.length <= 20_000)
                secure.put(key, value)
        }
        // Contraseñas propias por canal, como claves extra que
        // ytdltel/wdFotos ignoran al importar (compatibilidad intacta).
        for (channel in channels) {
            val value = Store.channelPassword(context, channel.chatId)
            if (value.isNotEmpty()) secure.put("mediatel_channel_password_${channel.chatId}", value)
            val value2 = Store.channelPassword2(context, channel.chatId)
            if (value2.isNotEmpty()) secure.put("mediatel_channel_password2_${channel.chatId}", value2)
            // Contraseña de acceso: viaja solo su verificador
            // PBKDF2 (nunca la contraseña), como clave extra
            // dentro de la copia cifrada.
            val access = Store.accessVerifier(context, channel.chatId)
            if (access.isNotEmpty()) secure.put("mediatel_channel_access_${channel.chatId}", access)
        }
        for ((phoKey, storeKey) in secureMap) {
            val value = Store.secret(context, storeKey)
            if (value.isNotEmpty()) secure.put(phoKey, value)
        }
        // Contraseñas anteriores, para poder reescribir el cifrado
        // en el otro dispositivo tras importar.
        val prev = Store.secret(context, "encryption_password_prev")
        if (prev.isNotEmpty()) secure.put("mediatel_password_prev", prev)
        val prev2 = Store.secret(context, "encryption_password_2_prev")
        if (prev2.isNotEmpty()) secure.put("mediatel_password2_prev", prev2)
        val webdavPass = Store.secret(context, "webdav_password")
        if (webdavPass.isNotEmpty()) secure.put("mediatel_webdav_password", webdavPass)
        val botChat = Store.get(context, "bot_chat_id")
        if (botChat.isNotEmpty()) secure.put("telegram_chat_id", botChat)

        return JSONObject()
            .put("app", "wdFotos")
            .put("kind", "full-backup")
            .put("version", 1)
            .put("appVersion", "mediatel-1.0.62")
            .put("prefs", prefMap)
            .put("secure", secure)
    }

    // Histórico en el formato de ytdltel/wdFotos, desde los
    // catálogos locales de cada canal, escrito ficha a ficha:
    // con las portadas embebidas, el JSONArray entero en memoria
    // era otra de las causas del cierre al exportar.
    private fun writeHistory(out: OutputStream, context: Context,
                             selectedChatIds: Set<Long>?) {
        fun write(text: String) { writeChunked(out, text.toByteArray(Charsets.UTF_8)) }
        write("{\"app\":\"wdFotos\",\"kind\":\"telegram-history\"," +
            "\"version\":1,\"entries\":[")
        var first = true
        for (channel in selectedChannels(context, selectedChatIds)) {
            for (e in Store.loadCatalog(context, channel.chatId).entries) {
                if (!first) write(",")
                first = false
                write(historyEntry(context, channel, e).toString())
            }
        }
        write("]}")
    }
    private fun historyEntry(context: Context, channel: Channel, e: Entry) =
        JSONObject()
                    .put("key", e.id)
                    .put("localId", e.id)
                    .put("name", e.title)
                    .put("date", e.uploadedAt)
                    .put("uploadedAt", e.uploadedAt)
                    .put("deviceId", Store.get(context, "device_id"))
                    .put("deviceName", "mediatel")
                    .put("encrypted", e.encrypted)
                    .put("topicId", JSONObject.NULL)
                    .put("size", e.size)
                    .put("mimeType", e.mimeType ?: JSONObject.NULL)
                    .put("originalMessageId", if (e.originalMessageId != 0L) e.originalMessageId else JSONObject.NULL)
                    .put("originalFileId", JSONObject.NULL)
                    .put("originalFileUniqueId", JSONObject.NULL)
                    .put("previewMessageId", if (e.previewMessageId != 0L) e.previewMessageId else JSONObject.NULL)
                    .put("previewFileId", JSONObject.NULL)
                    .put("remoteName", e.parts.firstOrNull()?.remoteName ?: JSONObject.NULL)
                    .put("chatId", channel.chatId)
                    .put("chatTitle", channel.title)
                    .put("thumbFile", JSONObject.NULL)
                    .put("viaClient", e.viaClient)
                    .put("tags", e.tags.joinToString(","))
                    .put("userText", e.userText)
                    .put("format", e.format ?: JSONObject.NULL)
                    .put("streaming", e.streaming)
                    .put("parts", JSONArray().apply { e.parts.forEach { put(it.json()) } })
                    .put("partSizeMb", e.chunkMb)
                    .put("artist", e.artist ?: JSONObject.NULL)
                    .put("durationSec", e.durationSec)
                    .put("favorite", e.favorite)
                    .put("positionSec", e.positionSec)
                    .put("lastPlayedAt", e.lastPlayedAt)
                    .put("playlists", JSONArray(e.playlists))
                    .put("groupId", e.groupId ?: JSONObject.NULL)
                    .put("groupTitle", e.groupTitle ?: JSONObject.NULL)
                    .put("manualCoverId", e.manualCoverId ?: JSONObject.NULL)
                    .put("manualCoverTitle", e.manualCoverTitle ?: JSONObject.NULL)
                    .put("cloudtelParentId", e.parentId)
                    .put("cloudtelSha256", e.sha256 ?: JSONObject.NULL)
                    .put("cloudtelTrashed", false)
                    .put("coverSmall", e.coverSmall ?: JSONObject.NULL)
                    .put("coverNormal", e.coverNormal ?: JSONObject.NULL)

    // Verificación real de una copia recién exportada, en
    // streaming: se descifra con su contraseña (la etiqueta GCM
    // se comprueba al llegar al final), se lee el zip entrada a
    // entrada sin cargar la sesión ni el histórico enteros y se
    // comprueba que dentro van exactamente los canales marcados
    // (ni uno desmarcado, con sus contraseñas solo de los
    // marcados) y su histórico. Devuelve canales y fichas.
    fun verifyExportStream(context: Context, data: InputStream,
                           password: String,
                           selectedChatIds: Set<Long>? = null): Pair<Int, Int> {
        var meta: JSONObject? = null
        var entries = 0
        val historyChats = HashSet<Long>()
        var sawHistory = false
        Crypto.Decrypt1InputStream(BufferedInputStream(data), password).use { plain ->
            ZipInputStream(plain).use { input ->
                var entry = input.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        when (entry.name) {
                            "meta.json" -> meta = JSONObject(
                                String(readCapped(input, 16 * 1024 * 1024),
                                    Charsets.UTF_8))
                            "wdfotos_telegram.json", "mediatel_telegram.json" -> {
                                sawHistory = true
                                val (count, chats) = readHistoryIndex(input)
                                entries = count; historyChats.addAll(chats)
                            }
                            else -> skipFully(input)
                        }
                    }
                    entry = input.nextEntry
                }
                // Drenar hasta el final: así se comprueba la
                // etiqueta GCM de toda la copia.
                skipFully(plain)
            }
        }
        val metaJson = meta ?: throw Exception("La copia exportada no lleva meta.json")
        if (!sawHistory)
            throw Exception("La copia exportada no lleva el histórico")
        val wanted = selectedChannels(context, selectedChatIds).map { it.chatId }
        val insideText = metaJson.optJSONObject("prefs")
            ?.optJSONObject("mediatel_channels")?.optString("v") ?: "[]"
        val insideArray = JSONArray(insideText)
        val inside = (0 until insideArray.length())
            .map { insideArray.getJSONObject(it).getLong("chatId") }
        if (inside != wanted)
            throw Exception("La copia exportada no lleva los canales marcados")
        val secure = metaJson.optJSONObject("secure")
        if (secure != null) for (key in secure.keys()) {
            val id = key.removePrefix("mediatel_channel_password_")
                .removePrefix("mediatel_channel_access_").toLongOrNull()
            if ((key.startsWith("mediatel_channel_password_") ||
                    key.startsWith("mediatel_channel_access_")) &&
                id != null && id !in wanted)
                throw Exception("La copia exportada lleva secretos de un canal desmarcado")
        }
        if (historyChats.any { it != 0L && it !in wanted })
            throw Exception("La copia exportada lleva histórico de un canal desmarcado")
        return inside.size to entries
    }
    private fun skipFully(input: InputStream) {
        val buf = ByteArray(64 * 1024)
        while (input.read(buf) >= 0) { }
    }
    // Cuenta fichas e ids de canal del histórico sin cargarlo:
    // JsonReader en streaming sobre la entrada del zip.
    private fun readHistoryIndex(input: InputStream): Pair<Int, Set<Long>> {
        var count = 0; val chats = HashSet<Long>()
        val reader = JsonReader(input.reader(Charsets.UTF_8))
        reader.beginObject()
        while (reader.hasNext()) {
            if (reader.nextName() == "entries" &&
                reader.peek() == JsonToken.BEGIN_ARRAY) {
                reader.beginArray()
                while (reader.hasNext()) {
                    count++
                    reader.beginObject()
                    while (reader.hasNext()) {
                        if (reader.nextName() == "chatId" &&
                            reader.peek() == JsonToken.NUMBER)
                            chats.add(reader.nextLong())
                        else reader.skipValue()
                    }
                    reader.endObject()
                }
                reader.endArray()
            } else reader.skipValue()
        }
        reader.endObject()
        return count to chats
    }

    data class ImportResult(val channels: Int, val entries: Int,
                            val hasSession: Boolean,
                            val wdcatError: String = "")

    // Importa en streaming desde archivo, en dos pasadas y sin
    // cargar la copia entera en memoria (antes readBytes +
    // decrypt1 + zip + sesión en ByteArray cerraba la app por
    // OOM en copias grandes). Primera pasada: descifrar y
    // validar entero (etiqueta GCM incluida) sin tocar nada; si
    // la contraseña no es, la instalación queda como estaba.
    // Segunda: aplicar configuración/secretos y sesión tdlib
    // escribiendo en streaming. El histórico de la copia NO se
    // aplica: como en cloudtel, la estructura se reconstruye
    // leyendo el wdcat de cada canal en Telegram, que es la
    // fuente de verdad (Ángel, 2027-01-01).
    fun importFile(context: Context, file: File,
                   password: String): ImportResult {
        val head = ByteArray(4)
        file.inputStream().use { input ->
            var read = 0
            while (read < 4) {
                val n = input.read(head, read, 4 - read)
                if (n < 0) break; read += n
            }
        }
        if (!Crypto.isWdf1(head))
            throw Exception("El archivo no es una copia cifrada " +
                "mediatel/.wdfotos (falta la cabecera WDF1)")
        // Pasada 1: validar.
        var meta: JSONObject? = null
        var hasSession = false
        try {
            file.inputStream().buffered().use { raw ->
                Crypto.Decrypt1InputStream(raw, password).use { plain ->
                    ZipInputStream(plain).use { input ->
                        var entry = input.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory) when {
                                entry.name == "meta.json" -> meta =
                                    JSONObject(String(
                                        readCapped(input, 16 * 1024 * 1024),
                                        Charsets.UTF_8))
                                entry.name.startsWith("tdlib/") -> {
                                    hasSession = true; skipFully(input) }
                                else -> skipFully(input)
                            }
                            entry = input.nextEntry
                        }
                        skipFully(plain)
                    }
                }
            }
        } catch (e: AEADBadTagException) {
            throw Exception("Contraseña de la copia incorrecta: " +
                "no se ha importado nada")
        } catch (e: Exception) {
            if (e.message?.contains("meta.json") == true) throw e
            throw Exception("Copia dañada o no reconocida: ${e.message}")
        }
        val metaJson = meta
            ?: throw Exception("Copia no reconocida: falta meta.json")
        val app = metaJson.optString("app")
        if (app != "wdFotos" && app != "mediatel")
            throw Exception("Copia no reconocida: no es de " +
                "wdFotos/ytdltel/mediatel")

        // Pasada 2: aplicar. La sesión se escribe a una carpeta
        // temporal y solo sustituye a la actual cuando está
        // completa; el histórico se salta entero.
        Td.close()
        var appliedSession = false
        try {
            val staging = File(context.filesDir, "tdlib-import")
            staging.deleteRecursively()
            file.inputStream().buffered().use { raw ->
                Crypto.Decrypt1InputStream(raw, password).use { plain ->
                    ZipInputStream(plain).use { input ->
                        var entry = input.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory) when {
                                entry.name.startsWith("tdlib/") -> {
                                    val rel = entry.name.substring(6)
                                    val target = File(staging, rel)
                                    if (target.canonicalPath.startsWith(
                                            staging.canonicalPath)) {
                                        target.parentFile?.mkdirs()
                                        BufferedOutputStream(
                                            target.outputStream()).use { out ->
                                            input.copyTo(out, 64 * 1024) }
                                        appliedSession = true
                                    } else skipFully(input)
                                }
                                else -> skipFully(input)
                            }
                            entry = input.nextEntry
                        }
                        skipFully(plain)
                    }
                }
            }
            if (appliedSession) {
                val tdlibDir = File(context.filesDir, "tdlib")
                tdlibDir.deleteRecursively()
                if (!staging.renameTo(tdlibDir)) {
                    staging.copyRecursively(tdlibDir, overwrite = true)
                    staging.deleteRecursively()
                }
            } else staging.deleteRecursively()
            applyMeta(context, metaJson)
        } finally {
            if (Store.secret(context, "api_id").isNotEmpty())
                Td.start(context)
        }

        // Reconstruir desde el wdcat de cada canal, como
        // cloudtel: se borra el catálogo local del canal y manda
        // el wdcat de Telegram (si no hay, se crea vacío; si no
        // descifra, se avisa y no se usa el histórico importado).
        val channels = Store.channels(context)
        var entries = 0
        val errors = mutableListOf<String>()
        if (channels.isNotEmpty()) {
            if (Td.ensure(context, 30_000)) {
                for (ch in channels) {
                    try {
                        Store.saveCatalog(context, ch.chatId, Catalog())
                        val cat = Service.loadChannel(context, ch.chatId)
                        entries += cat.entries.size
                        if (Service.lastCatalogBroken)
                            errors.add("${ch.displayName}: " +
                                Service.lastCatalogError.ifEmpty {
                                    "no se pudo leer el wdcat" })
                    } catch (e: Throwable) {
                        errors.add("${ch.displayName}: ${e.message}")
                    }
                }
            } else errors.add("Sesión de Telegram no activa " +
                "(${Td.authState}): al abrir cada canal se leerá " +
                "su wdcat y se reconstruirá la galería")
        }
        return ImportResult(channels.size, entries, hasSession,
            errors.joinToString(" · "))
    }

    private fun applyMeta(context: Context, meta: JSONObject) {
        val prefMap = meta.optJSONObject("prefs")
        val raw = rawPrefs(context).edit()
        var targetId = 0L
        var targetTitle = ""
        var savedChannels: List<Channel>? = null
        var cloudChannels: List<Channel>? = null
        if (prefMap != null) {
            for (key in prefMap.keys()) {
                val item = prefMap.optJSONObject(key) ?: continue
                val value = item.opt("v")
                // Todas las claves originales quedan guardadas tal cual.
                when (item.optString("t")) {
                    "s" -> raw.putString(key, value?.toString() ?: "")
                    "b" -> raw.putBoolean(key, value == true)
                    "i" -> raw.putInt(key, (value as? Number)?.toInt() ?: 0)
                    "d" -> raw.putFloat(key, (value as? Number)?.toFloat() ?: 0f)
                    "l" -> {
                        val arr = value as? JSONArray
                        val set = HashSet<String>()
                        if (arr != null) {
                            for (i in 0 until arr.length()) set.add(arr.optString(i))
                        }
                        raw.putStringSet(key, set)
                    }
                }
                // Y las conocidas se aplican a mediatel.
                when (key) {
                    "wd_telegram_target_chat_id" ->
                        targetId = value?.toString()?.toLongOrNull() ?: 0L
                    "wd_telegram_target_chat_title" ->
                        targetTitle = value?.toString() ?: ""
                    "wd_telegram_topic_id" ->
                        Store.put(context, "topic_id", value?.toString() ?: "")
                    "wd_telegram_encrypt" ->
                        Store.putBool(context, "encrypt", value != false)
                    "wd_device_id" ->
                        Store.put(context, "device_id", value?.toString() ?: "")
                    "mediatel_channels" -> {
                        val text = value?.toString() ?: ""
                        if (text.isNotEmpty()) {
                            val a = JSONArray(text)
                            val list = mutableListOf<Channel>()
                            for (i in 0 until a.length()) {
                                val o = a.getJSONObject(i)
                                list.add(Channel(o.getLong("chatId"), o.optString("title"), o.optString("customName"), normalizeTypeFilter(o.optString("typeFilter", "video")), o.optInt("maxSync", 1000).coerceIn(10, 100000), Store.normalizeChunkMb(o.optInt("chunkMb", Store.DEFAULT_CHUNK_MB)), o.optBoolean("visible", true), o.optString("kind", "canal").ifEmpty { "canal" }))
                            }
                            if (list.isNotEmpty()) savedChannels = list
                        }
                    }
                    // Copia de cloudtel: sus canales se agregan
                    // visibles en mediatel si la copia no trae los
                    // de mediatel.
                    "cloudtel_chats" -> {
                        val text = value?.toString() ?: ""
                        if (text.isNotEmpty()) {
                            val a = JSONArray(text)
                            val list = mutableListOf<Channel>()
                            for (i in 0 until a.length()) {
                                val o = a.getJSONObject(i)
                                list.add(Channel(o.getLong("chatId"),
                                    o.optString("title"),
                                    o.optString("customName"),
                                    normalizeTypeFilter(o.optString("typeFilter", "video")),
                                    o.optInt("maxSync", 1000).coerceIn(10, 100000),
                                    Store.DEFAULT_CHUNK_MB, true,
                                    o.optString("kind", "canal").ifEmpty { "canal" }))
                            }
                            if (list.isNotEmpty()) cloudChannels = list
                        }
                    }
                    "cloudtel_chunk_mb" ->
                        Store.putInt(context, "chunk_mb",
                            Store.normalizeChunkMb((value as? Number)?.toInt() ?: Store.DEFAULT_CHUNK_MB))
                    "mediatel_chunk_mb" ->
                        Store.putInt(context, "chunk_mb",
                            Store.normalizeChunkMb((value as? Number)?.toInt() ?: Store.DEFAULT_CHUNK_MB))
                    "mediatel_capture_sec" ->
                        Store.putInt(context, "capture_sec",
                            ((value as? Number)?.toInt() ?: 30).coerceIn(0, 3600))
                    "mediatel_webdav_url" ->
                        Store.put(context, "webdav_url", value?.toString() ?: "")
                    "mediatel_webdav_user" ->
                        Store.put(context, "webdav_user", value?.toString() ?: "")
                    "mediatel_device_type" ->
                        Store.put(context, "device_type", value?.toString() ?: "movil")
                    "mediatel_view" ->
                        Store.put(context, "view", value?.toString() ?: "Galería")
                    "mediatel_sort" ->
                        Store.put(context, "sort", value?.toString() ?: "recientes")
                    "mediatel_first_cover" ->
                        Store.putBool(context, "first_cover", value == true)
                    "mediatel_external_player" ->
                        Store.putBool(context, "external_player", value == true)
                    "mediatel_pref_audio_lang" ->
                        Store.put(context, "pref_audio_lang", value?.toString() ?: "es")
                    "mediatel_pref_text_lang" ->
                        Store.put(context, "pref_text_lang", value?.toString() ?: "")
                    "mediatel_playback_speed" ->
                        Store.put(context, "playback_speed", value?.toString() ?: "1")
                }
            }
        }
        raw.apply()
        // Canales: los guardados de mediatel si vienen; si no, el
        // canal destino de ytdltel/wdFotos como primero, sin perder
        // los demás canales que ya hubiera en mediatel.
        val current = Store.channels(context)
        val merged = when {
            savedChannels != null -> savedChannels!!
            cloudChannels != null -> cloudChannels!!
            targetId != 0L -> {
                val head = Channel(targetId, targetTitle.ifEmpty { "Canal" })
                listOf(head) + current.filter { it.chatId != targetId }
            }
            else -> current
        }
        if (merged.isNotEmpty()) Store.saveChannels(context, merged)

        val secure = meta.optJSONObject("secure")
        if (secure != null) {
            val rawKeys = mutableListOf<String>()
            for (key in secure.keys()) {
                val value = secure.optString(key)
                if (value.isEmpty()) continue
                // Todo secreto original se conserva para reexportar.
                Store.putSecret(context, "raw_$key", value)
                rawKeys.add(key)
                when {
                    key == "telegram_chat_id" -> Store.put(context, "bot_chat_id", value)
                    key == "mediatel_webdav_password" ->
                        Store.putSecret(context, "webdav_password", value)
                    key.startsWith("mediatel_channel_password2_") ->
                        key.removePrefix("mediatel_channel_password2_").toLongOrNull()?.let {
                            Store.putSecretCapturingPrev(context,
                                "channel_password_2_$it",
                                "channel_password_2_prev_$it", value) }
                    key.startsWith("mediatel_channel_password_") ->
                        key.removePrefix("mediatel_channel_password_").toLongOrNull()?.let {
                            Store.putSecretCapturingPrev(context,
                                "channel_password_$it",
                                "channel_password_prev_$it", value) }
                    key == "mediatel_password_prev" ->
                        Store.putSecret(context, "encryption_password_prev", value)
                    key == "mediatel_password2_prev" ->
                        Store.putSecret(context, "encryption_password_2_prev", value)
                    key.startsWith("mediatel_channel_access_") ->
                        key.removePrefix("mediatel_channel_access_").toLongOrNull()?.let {
                            Store.putAccessVerifier(context, it, value) }
                    secureMap.containsKey(key) -> {
                        val target = secureMap[key]!!
                        if (target.startsWith("encryption_password"))
                            Store.putSecretCapturingPrev(context, target,
                                target + "_prev", value)
                        else Store.putSecret(context, target, value)
                    }
                    key == "encryption_password" ->
                        Store.putSecretCapturingPrev(context,
                            "encryption_password",
                            "encryption_password_prev", value)
                    key == "encryption_password_2" ->
                        Store.putSecretCapturingPrev(context,
                            "encryption_password_2",
                            "encryption_password_2_prev", value)
                }
            }
            Store.saveRawSecretKeys(context, rawKeys)
        }
    }

}
