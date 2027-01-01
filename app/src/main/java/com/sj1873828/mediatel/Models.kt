package com.sj1873828.mediatel

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.io.Reader
import java.io.StringReader
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

// Autor: Ángel
// Ids de mensaje en wdcat: el formato común (ytdltel/wdFotos,
// viaClient) guarda el id de TDLib = id del servidor << 20.
// Linux (teleproto) usa el id del servidor a secas y hasta su
// 1.0.4 lo guardaba tal cual en wdcat: esas fichas no se
// encontraban en el móvil y las de Android no se encontraban en
// Linux, aunque el cifrado fuera correcto. Al leer se aceptan
// ambos y se normaliza a id TDLib.
// org.json devuelve el texto «null» al leer un JSON null con
// optString: sin esto, groupId/groupTitle quedaban como «null»
// y Multimedia colapsaba todo en un grupo llamado null.
internal fun JSONObject.strOrNull(k: String): String? =
    if (isNull(k)) null else optString(k).trim()
        .takeIf { it.isNotEmpty() && it.lowercase() != "null" }
internal fun JSONObject.str(k: String, d: String = ""): String =
    strOrNull(k) ?: d
object MsgId {
    fun td(id: Long): Long =
        if (id == 0L || (id >= 1_048_576L && id % 1_048_576L == 0L)) id else id shl 20
}
data class Channel(val chatId: Long, val title: String, var customName: String = "", var typeFilter: String = "video", var maxSync: Int = 1000,
    var chunkMb: Int = Store.DEFAULT_CHUNK_MB,
    // Visibilidad en mediatel (Ángel, 2027-01-01): agregar un
    // canal lo hace visible y quitarlo/ocultarlo hace que no
    // aparezca su galería, sin salir del canal en Telegram y
    // conservando su configuración por si se vuelve a mostrar.
    var visible: Boolean = true, var kind: String = "canal") {
    val displayName get() = customName.trim().ifEmpty { title }
}
data class Part(val messageId: Long, val fileId: String?, val uniqueId: String?, var remoteName: String?, val size: Long, val remoteSize: Long, val format: String?,
    // index y chatId son los campos de cloudtel en cada trozo:
    // se escriben siempre para que su wdcat y el de mediatel
    // sean el mismo archivo y cada app lea los trozos igual.
    var index: Int = 0, var chatId: Long = 0) {
    fun json() = JSONObject().put("index", index).put("chatId", chatId)
        .put("messageId", messageId).put("fileId", fileId ?: JSONObject.NULL)
        .put("fileUniqueId", uniqueId ?: JSONObject.NULL).put("remoteName", remoteName ?: JSONObject.NULL)
        .put("size", size).put("remoteSize", remoteSize).put("format", format ?: JSONObject.NULL)
    companion object { fun from(o: JSONObject) = Part(MsgId.td(o.optLong("messageId")), o.strOrNull("fileId"),
        o.strOrNull("fileUniqueId"), o.strOrNull("remoteName"),
        o.optLong("size"), o.optLong("remoteSize"), o.strOrNull("format"),
        o.optInt("index"), o.optLong("chatId")) }
}
data class Entry(
    var id: String, var title: String, var artist: String? = null, var type: String = "other",
    var durationSec: Long = 0, var size: Long = 0, var uploadedAt: String = "", var encrypted: Boolean = false,
    var chunkMb: Int = Store.DEFAULT_CHUNK_MB, var mimeType: String? = null, var chatId: Long = 0, var viaClient: Boolean = true,
    var format: String? = null, var streaming: Boolean = false, var originalMessageId: Long = 0,
    var previewMessageId: Long = 0, var tags: MutableList<String> = mutableListOf(), var userText: String = "",
    var parts: MutableList<Part> = mutableListOf(), var coverSmall: String? = null, var coverNormal: String? = null,
    var favorite: Boolean = false, var positionSec: Long = 0, var playlists: MutableList<String> = mutableListOf(),
    var groupId: String? = null, var groupTitle: String? = null, var lastPlayedAt: String = "",
    // Carátula elegida a mano en «Reordenar carátulas»: manda
    // sobre el orden del canal y viaja en el wdcat, para que la
    // corrección se vea en todos los dispositivos.
    var manualCoverId: String? = null, var manualCoverTitle: String? = null,
    // Campos de cloudtel: carpeta padre dentro de la nube,
    // SHA-256 del archivo en claro y fechas en milisegundos.
    // Viajan en la ficha y en el nodo para que un canal de
    // cloudtel se vea igual en mediatel y al revés.
    var parentId: String = "root", var sha256: String? = null,
    var createdAt: Long = 0, var modifiedAt: Long = 0
) {
    fun json(): JSONObject {
        val o = JSONObject()
        o.put("id", id); o.put("title", title); o.put("artist", artist ?: JSONObject.NULL); o.put("type", type)
        o.put("durationSec", durationSec); o.put("size", size); o.put("uploadedAt", uploadedAt); o.put("encrypted", encrypted)
        o.put("chunkMb", chunkMb); o.put("mimeType", mimeType ?: JSONObject.NULL); o.put("chatId", chatId); o.put("viaClient", viaClient)
        o.put("format", format ?: JSONObject.NULL); o.put("streaming", streaming); o.put("originalMessageId", originalMessageId)
        o.put("previewMessageId", previewMessageId); o.put("tags", JSONArray(tags)); o.put("userText", userText)
        o.put("parts", JSONArray().apply { parts.forEach { put(it.json()) } })
        o.put("coverSmall", coverSmall ?: JSONObject.NULL); o.put("coverNormal", coverNormal ?: JSONObject.NULL)
        o.put("favorite", favorite); o.put("positionSec", positionSec); o.put("playlists", JSONArray(playlists))
        o.put("groupId", groupId ?: JSONObject.NULL); o.put("groupTitle", groupTitle ?: JSONObject.NULL)
        o.put("lastPlayedAt", lastPlayedAt)
        o.put("manualCoverId", manualCoverId ?: JSONObject.NULL)
        o.put("manualCoverTitle", manualCoverTitle ?: JSONObject.NULL)
        o.put("parentId", parentId); o.put("sha256", sha256 ?: JSONObject.NULL)
        o.put("createdAt", createdAt); o.put("modifiedAt", modifiedAt)
        return o
    }
    companion object {
        fun from(o: JSONObject): Entry {
            fun arr(k: String) = mutableListOf<String>().apply { val a = o.optJSONArray(k); if (a != null) for (i in 0 until a.length()) add(a.optString(i)) }
            val e = Entry(o.str("id"), o.str("title"), o.strOrNull("artist"), o.str("type", "other"),
                o.optLong("durationSec"), o.optLong("size"), o.str("uploadedAt"), o.optBoolean("encrypted"),
                o.optInt("chunkMb", Store.DEFAULT_CHUNK_MB), o.strOrNull("mimeType"), o.optLong("chatId"), o.optBoolean("viaClient", true),
                o.strOrNull("format"), o.optBoolean("streaming"), MsgId.td(o.optLong("originalMessageId")), MsgId.td(o.optLong("previewMessageId")),
                arr("tags"), o.str("userText"), mutableListOf(), o.strOrNull("coverSmall"),
                o.strOrNull("coverNormal"), o.optBoolean("favorite"), o.optLong("positionSec"), arr("playlists"),
                o.strOrNull("groupId"), o.strOrNull("groupTitle"),
                o.str("lastPlayedAt"), o.strOrNull("manualCoverId"),
                o.strOrNull("manualCoverTitle"),
                o.str("parentId", "root"), o.strOrNull("sha256"),
                o.optLong("createdAt"), o.optLong("modifiedAt"))
            val p = o.optJSONArray("parts"); if (p != null) for (i in 0 until p.length()) e.parts.add(Part.from(p.getJSONObject(i)))
            return e
        }
    }
}
data class Playlist(val id: String, var name: String, val entryIds: MutableList<String> = mutableListOf())
data class Catalog(var revision: Long = 0, var updatedAt: String = "", val entries: MutableList<Entry> = mutableListOf(), val playlists: MutableList<Playlist> = mutableListOf(),
    // Avance de sincronización guardado en el propio wdcat:
    // cursor = mensaje más antiguo ya procesado (0 = empezar por
    // el más reciente), para seguir en la siguiente tanda sin
    // resincronizar lo ya indexado.
    var syncCursor: Long = 0, var syncScanned: Long = 0, var syncComplete: Boolean = false,
    var syncGroupId: String? = null, var syncGroupTitle: String? = null,
    var syncGroupSmall: String? = null, var syncGroupNormal: String? = null,
    // Compatibilidad total con cloudtel (Ángel, 2027-01-01):
    // el wdcat es UN solo archivo para las dos aplicaciones.
    // Lleva a la vez «nodes» y «config» de cloudtel (carpetas,
    // archivos, canales, principal, destino y troceo) y
    // «entries»/«playlists» de mediatel, con el mismo id en la
    // ficha y en el nodo. Si cloudtel republica solo sus nodos,
    // mediatel reconstruye las fichas desde ellos (los datos
    // propios de mediatel viajan en node.extra.mediatel, que
    // cloudtel conserva); si mediatel publica, regenera los
    // nodos y la config para que cloudtel vea lo mismo.
    var config: JSONObject? = null,
    val cloudNodes: MutableList<JSONObject> = mutableListOf()) {
    // JSON en streaming, ficha a ficha: con miles de fichas y
    // portadas embebidas, el JSONObject entero + toString()
    // pedía asignaciones de >100 MB y cerraba por OOM.
    fun writeJson(out: OutputStream) {
        fun w(t: String) { out.write(t.toByteArray(Charsets.UTF_8)) }
        w("{\"format\":\"cloudtel-wdcat\",\"version\":1,\"revision\":" + revision +
            ",\"updatedAt\":" + JSONObject.quote(updatedAt) +
            ",\"config\":" + (config?.toString() ?: "null") + ",\"nodes\":[")
        cloudNodeSequence().forEachIndexed { i, n -> if (i > 0) w(","); w(n.toString()) }
        w("],\"entries\":[")
        entries.forEachIndexed { i, e -> if (i > 0) w(","); w(e.json().toString()) }
        w("],\"playlists\":[")
        playlists.forEachIndexed { i, p -> if (i > 0) w(",")
            w(JSONObject().put("id", p.id).put("name", p.name)
                .put("entryIds", JSONArray(p.entryIds)).toString()) }
        w("],\"syncCursor\":" + syncCursor + ",\"syncScanned\":" + syncScanned +
            ",\"syncComplete\":" + syncComplete +
            ",\"syncGroupId\":" + (syncGroupId?.let { JSONObject.quote(it) } ?: "null") +
            ",\"syncGroupTitle\":" + (syncGroupTitle?.let { JSONObject.quote(it) } ?: "null") +
            ",\"syncGroupSmall\":" + (syncGroupSmall?.let { JSONObject.quote(it) } ?: "null") +
            ",\"syncGroupNormal\":" + (syncGroupNormal?.let { JSONObject.quote(it) } ?: "null") + "}")
        out.flush()
    }
    // Nodos de cloudtel generados desde las fichas, conservando
    // las carpetas y la papelera que ya hubiera en el wdcat.
    fun cloudNodeJsons(): List<JSONObject> = cloudNodeSequence().toList()
    // Nodos uno a uno al escribir: con miles de fichas, la lista
    // entera de JSONObject (con portadas) pedía >100 MB y
    // cerraba por OOM al guardar/publicar el wdcat.
    fun cloudNodeSequence(): Sequence<JSONObject> = sequence {
        val rawById = cloudNodes.associateBy { it.str("id") }
        val entryIds = entries.map { it.id }.toSet()
        for (n in cloudNodes) {
            // Carpetas y papelera de cloudtel se conservan tal
            // cual; un archivo que ya no está en las fichas se
            // borró en mediatel y no debe resucitar en cloudtel.
            if (n.optBoolean("isDir") || n.optBoolean("trashed")) yield(n)
            else if (n.str("id") !in entryIds && entries.isEmpty()) yield(n)
        }
        for (e in entries) {
            if (e.id.startsWith("tg-")) continue
            val raw = rawById[e.id]
            val now = System.currentTimeMillis()
            val extra = raw?.optJSONObject("extra")?.let {
                JSONObject(it.toString()) } ?: JSONObject()
            extra.put("mediatel", JSONObject()
                .put("type", e.type).put("durationSec", e.durationSec)
                .put("uploadedAt", e.uploadedAt).put("streaming", e.streaming)
                .put("format", e.format ?: JSONObject.NULL)
                .put("originalMessageId", e.originalMessageId)
                .put("previewMessageId", e.previewMessageId)
                .put("tags", JSONArray(e.tags)).put("userText", e.userText)
                .put("artist", e.artist ?: JSONObject.NULL)
                .put("positionSec", e.positionSec)
                .put("playlists", JSONArray(e.playlists))
                .put("groupId", e.groupId ?: JSONObject.NULL)
                .put("groupTitle", e.groupTitle ?: JSONObject.NULL)
                .put("manualCoverId", e.manualCoverId ?: JSONObject.NULL)
                .put("manualCoverTitle", e.manualCoverTitle ?: JSONObject.NULL)
                .put("lastPlayedAt", e.lastPlayedAt)
                .put("coverNormal", e.coverNormal ?: JSONObject.NULL)
                .put("viaClient", e.viaClient))
            val o = JSONObject()
            o.put("id", e.id); o.put("parentId", e.parentId.ifEmpty { "root" })
            o.put("name", e.title); o.put("isDir", false); o.put("size", e.size)
            o.put("mimeType", e.mimeType ?: JSONObject.NULL)
            o.put("createdAt", if (e.createdAt > 0) e.createdAt
                else raw?.optLong("createdAt")?.takeIf { it > 0 } ?: now)
            o.put("modifiedAt", if (e.modifiedAt > 0) e.modifiedAt
                else raw?.optLong("modifiedAt")?.takeIf { it > 0 } ?: now)
            o.put("trashed", false); o.put("favorite", e.favorite)
            o.put("chunkMb", e.chunkMb)
            o.put("sha256", e.sha256 ?: raw?.strOrNull("sha256") ?: JSONObject.NULL)
            o.put("encrypted", e.encrypted)
            o.put("sourceChatId", if (e.chatId != 0L) e.chatId
                else raw?.optLong("sourceChatId") ?: 0)
            o.put("extra", extra)
            o.put("preview", e.coverSmall ?: raw?.strOrNull("preview")
                ?: JSONObject.NULL)
            o.put("parts", JSONArray().apply {
                e.parts.forEachIndexed { i, p ->
                    val pj = p.json()
                    if (pj.optInt("index") == 0 && i > 0) pj.put("index", i)
                    if (pj.optLong("chatId") == 0L && e.chatId != 0L)
                        pj.put("chatId", e.chatId)
                    put(pj) } })
            yield(o)
        }
    }
    fun json(): String {
        val out = java.io.ByteArrayOutputStream()
        writeJson(out)
        return out.toString("UTF-8")
    }
    companion object {
        private fun typeOfNode(name: String, mime: String?): String {
            val ext = name.substringAfterLast('.', "").lowercase()
            return when {
                mime?.startsWith("video/") == true || ext in setOf(
                    "mp4","mkv","avi","mov","webm","m4v","ts","mpg","mpeg",
                    "3gp","wmv","flv") -> "video"
                mime?.startsWith("audio/") == true || ext in setOf(
                    "mp3","flac","ogg","opus","m4a","aac","wav","oga","mka",
                    "wma","aif","aiff","amr","awb") -> "audio"
                mime?.startsWith("image/") == true || ext in setOf(
                    "jpg","jpeg","png","gif","webp","bmp","heic","heif",
                    "avif","tiff","tif","svg","jxl","ico") -> "image"
                else -> "other"
            }
        }
        private fun isoOf(millis: Long): String {
            if (millis <= 0) return ""
            val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'",
                java.util.Locale.US)
            f.timeZone = java.util.TimeZone.getTimeZone("UTC")
            return f.format(java.util.Date(millis))
        }
        // Ficha de mediatel desde un nodo de cloudtel: si el nodo
        // trae extra.mediatel se restaura tal cual; si es un
        // archivo subido desde cloudtel, se construye de su
        // nombre, carpeta, portada y trozos.
        private fun entryFromNode(n: JSONObject,
                                  folderNames: Map<String, String>): Entry? {
            if (n.optBoolean("isDir") || n.optBoolean("trashed")) return null
            val name = n.str("name"); if (name.isEmpty()) return null
            val mime = n.strOrNull("mimeType")
            val extra = n.optJSONObject("extra")?.optJSONObject("mediatel")
            fun arr(k: String) = mutableListOf<String>().apply {
                val a = extra?.optJSONArray(k)
                if (a != null) for (i in 0 until a.length()) add(a.optString(i)) }
            val parts = mutableListOf<Part>()
            val pa = n.optJSONArray("parts")
            if (pa != null) for (i in 0 until pa.length())
                parts.add(Part.from(pa.getJSONObject(i)))
            parts.sortBy { it.index }
            val type = extra?.strOrNull("type") ?: typeOfNode(name, mime)
            val parentId = n.str("parentId", "root")
            val e = Entry(
                id = n.str("id").ifEmpty { java.util.UUID.randomUUID().toString() },
                title = name,
                artist = extra?.strOrNull("artist"),
                type = type,
                durationSec = extra?.optLong("durationSec") ?: 0,
                size = n.optLong("size"),
                uploadedAt = extra?.strOrNull("uploadedAt")
                    ?: isoOf(n.optLong("modifiedAt")),
                encrypted = n.optBoolean("encrypted", true),
                chunkMb = n.optInt("chunkMb", Store.DEFAULT_CHUNK_MB),
                mimeType = mime,
                chatId = n.optLong("sourceChatId")
                    .takeIf { it != 0L }
                    ?: parts.firstOrNull()?.chatId ?: 0,
                viaClient = extra?.optBoolean("viaClient", true) ?: true,
                format = extra?.strOrNull("format")
                    ?: if (parts.size > 1) "PARTS"
                       else parts.firstOrNull()?.format,
                streaming = extra?.optBoolean("streaming")
                    ?: (type == "video" || type == "audio"),
                originalMessageId = MsgId.td(
                    extra?.optLong("originalMessageId") ?: 0)
                    .takeIf { it != 0L }
                    ?: parts.firstOrNull()?.messageId ?: 0,
                previewMessageId = MsgId.td(
                    extra?.optLong("previewMessageId") ?: 0),
                tags = arr("tags"),
                userText = extra?.str("userText") ?: "",
                parts = parts,
                coverSmall = n.strOrNull("preview"),
                coverNormal = extra?.strOrNull("coverNormal")
                    ?: n.strOrNull("preview"),
                favorite = n.optBoolean("favorite"),
                positionSec = extra?.optLong("positionSec") ?: 0,
                playlists = arr("playlists"),
                groupId = extra?.strOrNull("groupId")
                    ?: parentId.takeIf { it != "root" },
                groupTitle = extra?.strOrNull("groupTitle")
                    ?: folderNames[parentId],
                lastPlayedAt = extra?.str("lastPlayedAt") ?: "",
                manualCoverId = extra?.strOrNull("manualCoverId"),
                manualCoverTitle = extra?.strOrNull("manualCoverTitle"),
                parentId = parentId,
                sha256 = n.strOrNull("sha256"),
                createdAt = n.optLong("createdAt"),
                modifiedAt = n.optLong("modifiedAt"))
            return e
        }
        fun parse(s: String): Catalog = parse(StringReader(s))

        // Parseo en streaming, ficha a ficha (1.0.64): el wdcat
        // con nodes+entries y portadas embebidas puede pasar de
        // 100 MB de JSON; cargarlo como String + JSONObject
        // entero pedía asignaciones de 268 MB (StringBuilder) y
        // cerraba por OutOfMemoryError al abrir/operar. Aquí el
        // texto nunca vive entero en memoria: solo cada ficha o
        // nodo mientras se convierte.
        fun parse(reader: Reader): Catalog {
            val c = Catalog()
            val jr = JsonReader(reader)
            fun readValue(): Any? = when (jr.peek()) {
                JsonToken.BEGIN_OBJECT -> {
                    val o = JSONObject(); jr.beginObject()
                    while (jr.hasNext()) {
                        val k = jr.nextName(); val v = readValue()
                        o.put(k, v ?: JSONObject.NULL)
                    }
                    jr.endObject(); o
                }
                JsonToken.BEGIN_ARRAY -> {
                    val a = JSONArray(); jr.beginArray()
                    while (jr.hasNext()) a.put(readValue() ?: JSONObject.NULL)
                    jr.endArray(); a
                }
                JsonToken.STRING -> jr.nextString()
                JsonToken.NUMBER -> {
                    val t = jr.nextString()
                    t.toLongOrNull() ?: t.toDoubleOrNull() ?: 0L
                }
                JsonToken.BOOLEAN -> jr.nextBoolean()
                JsonToken.NULL -> { jr.nextNull(); null }
                else -> { jr.skipValue(); null }
            }
            fun readObjectArray(onItem: (JSONObject) -> Unit) {
                if (jr.peek() != JsonToken.BEGIN_ARRAY) { jr.skipValue(); return }
                jr.beginArray()
                while (jr.hasNext()) {
                    val v = readValue()
                    if (v is JSONObject) onItem(v)
                }
                jr.endArray()
            }
            jr.beginObject()
            while (jr.hasNext()) {
                when (jr.nextName()) {
                    "revision" -> c.revision =
                        if (jr.peek() == JsonToken.NUMBER) jr.nextLong()
                        else { jr.skipValue(); 0L }
                    "updatedAt" -> c.updatedAt =
                        if (jr.peek() == JsonToken.STRING) jr.nextString()
                        else { jr.skipValue(); "" }
                    "syncCursor" -> c.syncCursor =
                        if (jr.peek() == JsonToken.NUMBER) jr.nextLong()
                        else { jr.skipValue(); 0L }
                    "syncScanned" -> c.syncScanned =
                        if (jr.peek() == JsonToken.NUMBER) jr.nextLong()
                        else { jr.skipValue(); 0L }
                    "syncComplete" -> c.syncComplete =
                        if (jr.peek() == JsonToken.BOOLEAN) jr.nextBoolean()
                        else { jr.skipValue(); false }
                    "syncGroupId" -> c.syncGroupId =
                        if (jr.peek() == JsonToken.STRING) jr.nextString()
                        else { jr.skipValue(); null }
                    "syncGroupTitle" -> c.syncGroupTitle =
                        if (jr.peek() == JsonToken.STRING) jr.nextString()
                        else { jr.skipValue(); null }
                    "syncGroupSmall" -> c.syncGroupSmall =
                        if (jr.peek() == JsonToken.STRING) jr.nextString()
                        else { jr.skipValue(); null }
                    "syncGroupNormal" -> c.syncGroupNormal =
                        if (jr.peek() == JsonToken.STRING) jr.nextString()
                        else { jr.skipValue(); null }
                    "config" -> c.config = readValue() as? JSONObject
                    "nodes" -> readObjectArray { c.cloudNodes.add(it) }
                    "entries" -> readObjectArray { c.entries.add(Entry.from(it)) }
                    "playlists" -> readObjectArray { x ->
                        val ids = mutableListOf<String>()
                        val a = x.optJSONArray("entryIds")
                        if (a != null) for (j in 0 until a.length())
                            ids.add(a.optString(j))
                        c.playlists.add(Playlist(
                            x.optString("id"), x.optString("name"), ids))
                    }
                    else -> jr.skipValue()
                }
            }
            jr.endObject()
            // Drenar hasta el final: verifica la etiqueta GCM del
            // wdcat cifrado (contraseña incorrecta no pasa).
            val drain = CharArray(8192)
            while (reader.read(drain) >= 0) { }
            // Nodos de cloudtel: si no hay fichas (wdcat publicado
            // por cloudtel) se reconstruyen; si hay fichas, los
            // nodos completan carpeta, SHA y portada, y un archivo
            // nuevo de cloudtel que la ficha aún no tenga entra
            // también en la galería.
            if (c.cloudNodes.isNotEmpty()) {
                val folderNames = c.cloudNodes
                    .filter { it.optBoolean("isDir") }
                    .associate { it.str("id") to it.str("name") }
                val byId = c.entries.associateBy { it.id }
                for (n in c.cloudNodes) {
                    val existing = byId[n.str("id")]
                    if (existing == null) {
                        entryFromNode(n, folderNames)?.let { c.entries.add(it) }
                    } else {
                        existing.parentId = n.str("parentId", "root")
                        if (existing.sha256 == null)
                            existing.sha256 = n.strOrNull("sha256")
                        if (existing.createdAt == 0L)
                            existing.createdAt = n.optLong("createdAt")
                        if (existing.modifiedAt == 0L)
                            existing.modifiedAt = n.optLong("modifiedAt")
                        if (existing.coverSmall == null)
                            existing.coverSmall = n.strOrNull("preview")
                        if (existing.coverNormal == null)
                            existing.coverNormal = n.strOrNull("preview")
                        if (existing.parts.isEmpty()) {
                            val pa = n.optJSONArray("parts")
                            if (pa != null) for (i in 0 until pa.length())
                                existing.parts.add(Part.from(pa.getJSONObject(i)))
                            existing.parts.sortBy { it.index }
                        }
                    }
                }
                // La portada del nodo duplica la de la ficha
                // (preview + extra.coverNormal): ya fusionada, no
                // se retiene otra copia en memoria; al publicar
                // se regenera desde la ficha.
                for (n in c.cloudNodes) if (!n.optBoolean("isDir")) {
                    n.remove("preview")
                    n.optJSONObject("extra")?.optJSONObject("mediatel")
                        ?.remove("coverNormal")
                }
            }
            return c
        }
    }
}

object Store {
    // Versión real instalada, leída del paquete (versionName de
    // build.gradle.kts): nunca un texto fijo en pantalla, que se
    // quedaba en una versión antigua al actualizar (Ángel,
    // 2027-01-01).
    @Suppress("DEPRECATION")
    fun appVersion(c: Context): String = try {
        c.packageManager.getPackageInfo(c.packageName, 0)
            .versionName?.takeIf { it.isNotBlank() } ?: "desconocida"
    } catch (e: Exception) { "desconocida" }
    private fun prefs(c: Context) = c.getSharedPreferences("mediatel", Context.MODE_PRIVATE)
    fun get(c: Context, k: String, d: String = "") = prefs(c).getString(k, d) ?: d
    fun put(c: Context, k: String, v: String) { prefs(c).edit().putString(k, v).commit() }
    fun getBool(c: Context, k: String, d: Boolean) = prefs(c).getBoolean(k, d)
    fun putBool(c: Context, k: String, v: Boolean) { prefs(c).edit().putBoolean(k, v).apply() }
    fun getInt(c: Context, k: String, d: Int) = prefs(c).getInt(k, d)
    fun putInt(c: Context, k: String, v: Int) { prefs(c).edit().putInt(k, v).apply() }

    // Secretos cifrados con clave del Android Keystore.
    private fun key(): javax.crypto.SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry("mediatel", null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder("mediatel", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return g.generateKey()
    }
    fun secret(c: Context, k: String): String {
        val raw = get(c, "sec_$k"); if (raw.isEmpty()) return ""
        return try { val b = Base64.decode(raw, Base64.NO_WRAP); val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b.copyOfRange(0, 12)))
            String(cipher.doFinal(b.copyOfRange(12, b.size)), Charsets.UTF_8) } catch (e: Exception) { "" }
    }
    fun putSecret(c: Context, k: String, v: String) {
        if (v.isEmpty()) { put(c, "sec_$k", ""); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key())
        put(c, "sec_$k", Base64.encodeToString(cipher.iv + cipher.doFinal(v.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
    }
    // Claves de secretos originales de una copia .wdfotos importada,
    // conservadas cifradas como raw_<clave> para reexportar igual.
    fun rawSecretKeys(c: Context): List<String> =
        get(c, "raw_secret_keys").split("\n").filter { it.isNotEmpty() }
    fun saveRawSecretKeys(c: Context, keys: List<String>) =
        put(c, "raw_secret_keys", keys.joinToString("\n"))
    fun channels(c: Context): MutableList<Channel> {
        val out = mutableListOf<Channel>(); try { val a = JSONArray(get(c, "channels", "[]"))
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); out.add(Channel(o.getLong("chatId"), o.optString("title"), o.optString("customName"), normalizeTypeFilter(o.optString("typeFilter", "video")), o.optInt("maxSync", 1000).coerceIn(10, 100000), normalizeChunkMb(o.optInt("chunkMb", DEFAULT_CHUNK_MB)), o.optBoolean("visible", true), o.optString("kind", "canal").ifEmpty { "canal" })) } } catch (e: Exception) { }
        return out
    }
    fun saveChannels(c: Context, list: List<Channel>) =
        put(c, "channels", JSONArray().apply { list.forEach { put(JSONObject().put("chatId", it.chatId).put("title", it.title).put("customName", it.customName).put("typeFilter", it.typeFilter).put("maxSync", it.maxSync).put("chunkMb", normalizeChunkMb(it.chunkMb)).put("visible", it.visible).put("kind", it.kind)) } }.toString())
    // Troceo al subir/consumir: 75 MB por defecto, general y en
    // cada canal. El antiguo defecto 1 MB era solo el valor de
    // fábrica que nunca se aplicó como 75: se interpreta como
    // «sin configurar» y pasa a 75, igual que ya hacía la
    // reconstrucción. Un valor mayor puesto por Ángel se respeta.
    const val DEFAULT_CHUNK_MB = 75
    fun normalizeChunkMb(v: Int): Int =
        if (v <= 1) DEFAULT_CHUNK_MB else v.coerceIn(2, 1900)
    fun generalChunkMb(c: Context): Int =
        normalizeChunkMb(getInt(c, "chunk_mb", DEFAULT_CHUNK_MB))
    fun channelChunkMb(c: Context, chatId: Long): Int =
        channels(c).find { it.chatId == chatId }?.chunkMb
            ?.let { normalizeChunkMb(it) } ?: generalChunkMb(c)
    // Contraseña de cifrado por canal: la propia si el usuario
    // puso una en Ajustes; si está vacía, la general para todos.
    fun channelPassword(c: Context, chatId: Long) = secret(c, "channel_password_$chatId")
    fun hasChannelPassword(c: Context, chatId: Long) = channelPassword(c, chatId).isNotEmpty()
    fun effectivePassword(c: Context, chatId: Long): String =
        channelPassword(c, chatId).ifEmpty { secret(c, "encryption_password") }
    // Segunda contraseña (doble cifrado WDFD/WDCAT v2, como
    // cloudtel): opcional, general o propia del canal. Vacía =
    // cifrado simple de siempre.
    fun channelPassword2(c: Context, chatId: Long) =
        secret(c, "channel_password_2_$chatId")
    fun effectivePassword2(c: Context, chatId: Long): String =
        channelPassword2(c, chatId).ifEmpty { secret(c, "encryption_password_2") }
    // Contraseñas anteriores: al cambiar una en Ajustes se guarda
    // la antigua aquí para que «Sincronizar todo y reescribir
    // cifrado» pueda abrir lo cifrado con ella y reescribirlo con
    // la nueva; se borra cuando la reescritura termina sin errores.
    fun putSecretCapturingPrev(c: Context, key: String, prevKey: String,
                               value: String) {
        val old = secret(c, key)
        if (old.isNotEmpty() && old != value) putSecret(c, prevKey, old)
        putSecret(c, key, value)
    }
    // Contraseña de acceso al canal (1.0.5): independiente de la
    // de cifrado. Nunca se guarda en claro: solo un verificador
    // PBKDF2-HMAC-SHA256 con sal, cifrado además con el Keystore.
    fun accessVerifier(c: Context, chatId: Long) = secret(c, "channel_access_$chatId")
    fun hasAccessPassword(c: Context, chatId: Long) = accessVerifier(c, chatId).isNotEmpty()
    fun setAccessPassword(c: Context, chatId: Long, pass: String) {
        if (pass.isEmpty()) { putSecret(c, "channel_access_$chatId", ""); return }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = deriveAccess(pass, salt)
        putSecret(c, "channel_access_$chatId",
            "v1:" + Base64.encodeToString(salt, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(hash, Base64.NO_WRAP))
    }
    fun putAccessVerifier(c: Context, chatId: Long, verifier: String) =
        putSecret(c, "channel_access_$chatId", verifier)
    fun checkAccessPassword(c: Context, chatId: Long, pass: String): Boolean {
        val parts = accessVerifier(c, chatId).split(":")
        if (parts.size != 3 || parts[0] != "v1") return false
        return try {
            val salt = Base64.decode(parts[1], Base64.NO_WRAP)
            val expected = Base64.decode(parts[2], Base64.NO_WRAP)
            MessageDigest.isEqual(expected, deriveAccess(pass, salt))
        } catch (e: Exception) { false }
    }
    private fun deriveAccess(pass: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pass.toCharArray(), salt, 120_000, 256)).encoded
    fun catalogFile(c: Context, chatId: Long) = File(c.filesDir, "catalog-$chatId.json")
    fun loadCatalog(c: Context, chatId: Long): Catalog {
        val f = catalogFile(c, chatId)
        return try {
            if (f.exists()) f.inputStream().buffered()
                .reader(Charsets.UTF_8).use { Catalog.parse(it) }
            else Catalog()
        } catch (e: Exception) { Catalog() }
    }
    fun saveCatalog(c: Context, chatId: Long, cat: Catalog) {
        catalogFile(c, chatId).outputStream().buffered().use { cat.writeJson(it) }
        // Resumen para la pantalla principal: contador y una
        // portada, sin parsear la galería entera al abrir la app
        // (la galería solo se carga al entrar en el canal).
        putInt(c, "summary_count_$chatId", cat.entries.size)
        val cover = cat.entries.firstOrNull {
            it.coverNormal != null || it.coverSmall != null }
        put(c, "summary_cover_$chatId",
            cover?.coverNormal ?: cover?.coverSmall ?: "")
        put(c, "summary_title_$chatId", cover?.title ?: "")
    }
    fun catalogSummary(c: Context, chatId: Long): Pair<Int, Entry?> {
        val count = getInt(c, "summary_count_$chatId", -1)
        if (count < 0) {
            // Sin resumen guardado aún (primera vez tras
            // actualizar): se parsea una vez y queda guardado.
            val cat = loadCatalog(c, chatId)
            if (catalogFile(c, chatId).exists()) saveCatalog(c, chatId, cat)
            return cat.entries.size to cat.entries.firstOrNull {
                it.coverNormal != null || it.coverSmall != null }
        }
        val cover = get(c, "summary_cover_$chatId")
        val entry = if (cover.isEmpty()) null else Entry(
            id = "summary-$chatId",
            title = get(c, "summary_title_$chatId"),
            type = "video", coverNormal = cover, coverSmall = cover)
        return count to entry
    }
}
