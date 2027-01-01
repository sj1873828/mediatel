package com.sj1873828.mediatel

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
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
                        zip.write(collectMeta(context, selectedChatIds)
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
                                    file.inputStream().use { it.copyTo(zip) }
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
        // Claves originales de wdFotos importadas antes, tal cual.
        for ((key, value) in rawPrefs(context).all) {
            // Claves enormes heredadas (histórico/portadas en
            // prefs) hacían que meta.json pidiera >100 MB y la
            // exportación cerrara por OOM: no viajan, el histórico
            // va en su archivo y la configuración abajo.
            if (value is String && value.length > 200_000) continue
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
                put(JSONObject().put("chatId", it.chatId).put("title", it.title).put("customName", it.customName).put("typeFilter", it.typeFilter).put("maxSync", it.maxSync).put("chunkMb", Store.normalizeChunkMb(it.chunkMb)))
            }
        }.toString())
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
            if (value.isNotEmpty()) secure.put(key, value)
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
            .put("appVersion", "mediatel-1.0.59")
            .put("prefs", prefMap)
            .put("secure", secure)
    }

    // Histórico en el formato de ytdltel/wdFotos, desde los
    // catálogos locales de cada canal, escrito ficha a ficha:
    // con las portadas embebidas, el JSONArray entero en memoria
    // era otra de las causas del cierre al exportar.
    private fun writeHistory(out: OutputStream, context: Context,
                             selectedChatIds: Set<Long>?) {
        fun write(text: String) { out.write(text.toByteArray(Charsets.UTF_8)) }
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
                                String(input.readBytes(), Charsets.UTF_8))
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

    data class ImportResult(val channels: Int, val entries: Int, val hasSession: Boolean)

    // Descifra y valida primero: si la contraseña no es o el
    // archivo no es una copia .wdfotos, no se toca nada de la
    // instalación actual.
    fun importBytes(context: Context, data: ByteArray, password: String): ImportResult {
        if (!Crypto.isWdf1(data)) {
            throw Exception("El archivo no es una copia cifrada mediatel/.wdfotos (falta la cabecera WDF1)")
        }
        val zip = try {
            Crypto.decrypt1(data, password)
        } catch (e: AEADBadTagException) {
            throw Exception("Contraseña de la copia incorrecta: no se ha importado nada")
        }
        var meta: JSONObject? = null
        var history: ByteArray? = null
        val tdlibFiles = LinkedHashMap<String, ByteArray>()
        try {
            ZipInputStream(ByteArrayInputStream(zip)).use { input ->
                var entry = input.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val bytes = input.readBytes()
                        when {
                            entry.name == "meta.json" ->
                                meta = JSONObject(String(bytes, Charsets.UTF_8))
                            entry.name == "wdfotos_telegram.json" || entry.name == "mediatel_telegram.json" -> history = bytes
                            entry.name.startsWith("tdlib/") ->
                                tdlibFiles[entry.name.substring(6)] = bytes
                        }
                    }
                    entry = input.nextEntry
                }
            }
        } catch (e: Exception) {
            throw Exception("Copia dañada o no reconocida: ${e.message}")
        }
        val metaJson = meta ?: throw Exception("Copia no reconocida: falta meta.json")
        val app = metaJson.optString("app")
        if (app != "wdFotos" && app != "mediatel") {
            throw Exception("Copia no reconocida: no es de wdFotos/ytdltel/mediatel")
        }

        Td.close()
        try {
            if (tdlibFiles.isNotEmpty()) {
                val tdlibDir = File(context.filesDir, "tdlib")
                tdlibDir.deleteRecursively()
                tdlibDir.mkdirs()
                val base = tdlibDir.canonicalPath
                for ((rel, bytes) in tdlibFiles) {
                    val target = File(tdlibDir, rel)
                    if (!target.canonicalPath.startsWith(base)) continue
                    target.parentFile?.mkdirs()
                    target.writeBytes(bytes)
                }
            }
            applyMeta(context, metaJson)
            val entries = if (history != null) applyHistory(context, history) else 0
            return ImportResult(Store.channels(context).size, entries, tdlibFiles.isNotEmpty())
        } finally {
            if (Store.secret(context, "api_id").isNotEmpty()) Td.start(context)
        }
    }

    private fun applyMeta(context: Context, meta: JSONObject) {
        val prefMap = meta.optJSONObject("prefs")
        val raw = rawPrefs(context).edit()
        var targetId = 0L
        var targetTitle = ""
        var savedChannels: List<Channel>? = null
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
                                list.add(Channel(o.getLong("chatId"), o.optString("title"), o.optString("customName"), normalizeTypeFilter(o.optString("typeFilter", "video")), o.optInt("maxSync", 1000).coerceIn(10, 100000), Store.normalizeChunkMb(o.optInt("chunkMb", Store.DEFAULT_CHUNK_MB))))
                            }
                            if (list.isNotEmpty()) savedChannels = list
                        }
                    }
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

    // Histórico de ytdltel/wdFotos -> catálogo local de su canal,
    // fusionado por id sin duplicar.
    private fun applyHistory(context: Context, history: ByteArray): Int {
        val root = JSONObject(String(history, Charsets.UTF_8))
        val array = root.optJSONArray("entries") ?: return 0
        var count = 0
        val byChat = HashMap<Long, Catalog>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val chatId = if (o.isNull("chatId")) 0L else o.optLong("chatId")
            if (chatId == 0L) continue
            val entry = Entry(
                id = o.optString("key").ifEmpty { o.optString("localId") }
                    .ifEmpty { "hist-${o.optLong("originalMessageId")}" },
                title = o.optString("name").ifEmpty { o.optString("title") },
                artist = if (o.isNull("artist")) null else o.optString("artist").ifEmpty { null },
                type = Service.typeOf(o.optString("name").ifEmpty { o.optString("title") }, if (o.isNull("mimeType")) null else o.optString("mimeType")),
                durationSec = if (o.isNull("durationSec")) 0 else o.optLong("durationSec"),
                size = o.optLong("size"),
                uploadedAt = o.optString("uploadedAt").ifEmpty { o.optString("date") },
                encrypted = o.optBoolean("encrypted"),
                chunkMb = if (o.isNull("partSizeMb")) Store.DEFAULT_CHUNK_MB else Store.normalizeChunkMb(o.optInt("partSizeMb", Store.DEFAULT_CHUNK_MB)),
                mimeType = if (o.isNull("mimeType")) null else o.optString("mimeType").ifEmpty { null },
                chatId = chatId,
                viaClient = if (o.isNull("viaClient")) true else o.optBoolean("viaClient", true),
                format = if (o.isNull("format")) null else o.optString("format").ifEmpty { null },
                streaming = o.optBoolean("streaming"),
                originalMessageId = if (o.isNull("originalMessageId")) 0 else MsgId.td(o.optLong("originalMessageId")),
                previewMessageId = if (o.isNull("previewMessageId")) 0 else MsgId.td(o.optLong("previewMessageId")),
                tags = o.optString("tags").split(",").map { it.trim() }
                    .filter { it.isNotEmpty() }.toMutableList(),
                userText = o.optString("userText"),
                favorite = o.optBoolean("favorite"),
                positionSec = o.optLong("positionSec"),
                lastPlayedAt = o.optString("lastPlayedAt"),
                groupId = if (o.isNull("groupId")) null else o.optString("groupId").ifEmpty { null },
                groupTitle = if (o.isNull("groupTitle")) null else o.optString("groupTitle").ifEmpty { null },
                manualCoverId = if (o.isNull("manualCoverId")) null else o.optString("manualCoverId").ifEmpty { null },
                manualCoverTitle = if (o.isNull("manualCoverTitle")) null else o.optString("manualCoverTitle").ifEmpty { null },
                coverSmall = if (o.isNull("coverSmall")) null else o.optString("coverSmall").ifEmpty { null },
                coverNormal = if (o.isNull("coverNormal")) null else o.optString("coverNormal").ifEmpty { null }
            )
            val parts = o.optJSONArray("parts")
            if (parts != null) for (j in 0 until parts.length()) {
                entry.parts.add(Part.from(parts.getJSONObject(j)))
            }
            // Imagen heredada «other» con título .jpg y trozo
            // .bin: queda como imagen para abrir grupo.
            if (isCoverImage(entry)) entry.type = "image"
            val playlists = o.optJSONArray("playlists")
            if (playlists != null) for (j in 0 until playlists.length()) {
                entry.playlists.add(playlists.optString(j))
            }
            val catalog = byChat.getOrPut(chatId) { Store.loadCatalog(context, chatId) }
            val existing = catalog.entries.indexOfFirst { it.id == entry.id }
            if (existing >= 0) {
                // No pisar portadas que mediatel ya tenga en local.
                if (entry.coverSmall == null) entry.coverSmall = catalog.entries[existing].coverSmall
                if (entry.coverNormal == null) entry.coverNormal = catalog.entries[existing].coverNormal
                catalog.entries[existing] = entry
            } else {
                catalog.entries.add(entry)
            }
            count++
        }
        for ((chatId, catalog) in byChat) {
            val deduped = dedupeEntries(catalog.entries)
            catalog.entries.clear(); catalog.entries.addAll(deduped)
            Store.saveCatalog(context, chatId, catalog)
        }
        return count
    }
}
