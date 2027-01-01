package com.sj1873828.mediatel

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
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
    var chunkMb: Int = Store.DEFAULT_CHUNK_MB) {
    val displayName get() = customName.trim().ifEmpty { title }
}
data class Part(val messageId: Long, val fileId: String?, val uniqueId: String?, var remoteName: String?, val size: Long, val remoteSize: Long, val format: String?) {
    fun json() = JSONObject().put("messageId", messageId).put("fileId", fileId ?: JSONObject.NULL)
        .put("fileUniqueId", uniqueId ?: JSONObject.NULL).put("remoteName", remoteName ?: JSONObject.NULL)
        .put("size", size).put("remoteSize", remoteSize).put("format", format ?: JSONObject.NULL)
    companion object { fun from(o: JSONObject) = Part(MsgId.td(o.optLong("messageId")), o.strOrNull("fileId"),
        o.strOrNull("fileUniqueId"), o.strOrNull("remoteName"),
        o.optLong("size"), o.optLong("remoteSize"), o.strOrNull("format")) }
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
    var manualCoverId: String? = null, var manualCoverTitle: String? = null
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
                o.strOrNull("manualCoverTitle"))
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
    var syncGroupSmall: String? = null, var syncGroupNormal: String? = null) {
    // JSON en streaming, ficha a ficha: con miles de fichas y
    // portadas embebidas, el JSONObject entero + toString()
    // pedía asignaciones de >100 MB y cerraba por OOM.
    fun writeJson(out: OutputStream) {
        fun w(t: String) { out.write(t.toByteArray(Charsets.UTF_8)) }
        w("{\"format\":\"wdcat\",\"version\":1,\"revision\":" + revision +
            ",\"updatedAt\":" + JSONObject.quote(updatedAt) + ",\"entries\":[")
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
    fun json(): String {
        val o = JSONObject().put("format", "wdcat").put("version", 1).put("revision", revision).put("updatedAt", updatedAt)
        o.put("entries", JSONArray().apply { entries.forEach { put(it.json()) } })
        o.put("playlists", JSONArray().apply { playlists.forEach { p -> put(JSONObject().put("id", p.id).put("name", p.name).put("entryIds", JSONArray(p.entryIds))) } })
        o.put("syncCursor", syncCursor); o.put("syncScanned", syncScanned); o.put("syncComplete", syncComplete)
        o.put("syncGroupId", syncGroupId ?: JSONObject.NULL); o.put("syncGroupTitle", syncGroupTitle ?: JSONObject.NULL)
        o.put("syncGroupSmall", syncGroupSmall ?: JSONObject.NULL); o.put("syncGroupNormal", syncGroupNormal ?: JSONObject.NULL)
        return o.toString()
    }
    companion object {
        fun parse(s: String): Catalog {
            val o = JSONObject(s); val c = Catalog(o.optLong("revision"), o.str("updatedAt"),
                syncCursor = o.optLong("syncCursor"), syncScanned = o.optLong("syncScanned"),
                syncComplete = o.optBoolean("syncComplete"),
                syncGroupId = o.strOrNull("syncGroupId"),
                syncGroupTitle = o.strOrNull("syncGroupTitle"),
                syncGroupSmall = o.strOrNull("syncGroupSmall"),
                syncGroupNormal = o.strOrNull("syncGroupNormal"))
            val e = o.optJSONArray("entries"); if (e != null) for (i in 0 until e.length()) c.entries.add(Entry.from(e.getJSONObject(i)))
            val p = o.optJSONArray("playlists"); if (p != null) for (i in 0 until p.length()) { val x = p.getJSONObject(i)
                val ids = mutableListOf<String>(); val a = x.optJSONArray("entryIds"); if (a != null) for (j in 0 until a.length()) ids.add(a.optString(j))
                c.playlists.add(Playlist(x.optString("id"), x.optString("name"), ids)) }
            return c
        }
    }
}

object Store {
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
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); out.add(Channel(o.getLong("chatId"), o.optString("title"), o.optString("customName"), normalizeTypeFilter(o.optString("typeFilter", "video")), o.optInt("maxSync", 1000).coerceIn(10, 100000), normalizeChunkMb(o.optInt("chunkMb", DEFAULT_CHUNK_MB)))) } } catch (e: Exception) { }
        return out
    }
    fun saveChannels(c: Context, list: List<Channel>) =
        put(c, "channels", JSONArray().apply { list.forEach { put(JSONObject().put("chatId", it.chatId).put("title", it.title).put("customName", it.customName).put("typeFilter", it.typeFilter).put("maxSync", it.maxSync).put("chunkMb", normalizeChunkMb(it.chunkMb))) } }.toString())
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
        val f = catalogFile(c, chatId); return try { if (f.exists()) Catalog.parse(f.readText()) else Catalog() } catch (e: Exception) { Catalog() }
    }
    fun saveCatalog(c: Context, chatId: Long, cat: Catalog) { catalogFile(c, chatId).outputStream().buffered().use { cat.writeJson(it) } }
}
