package com.sj1873828.mediatel

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Backup local en Markdown y texto plano, pedido expresamente
// por Ángel. Contiene secretos en claro: solo se genera tras el
// aviso y la confirmación de Ajustes, se guarda donde elija en
// el selector de documentos y nunca se sube a ningún servidor.
// La contraseña de acceso a un canal no existe en claro en el
// dispositivo (solo su verificador PBKDF2), así que eso es lo
// que se anota. Autor: Ángel
object PlainBackup {
    fun fileName(now: Date = Date()): String =
        "mediatel-backup-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(now) + ".md"

    private fun fence(value: String): String {
        var longest = 0; var run = 0
        for (ch in value) { if (ch == '`') { run++; longest = maxOf(longest, run) } else run = 0 }
        return "`".repeat(maxOf(3, longest + 1))
    }
    private fun secret(out: StringBuilder, label: String, value: String) {
        out.append("- ").append(label).append(":\n\n")
        if (value.isEmpty()) out.append("  (sin guardar)\n\n")
        else { val f = fence(value); out.append(f).append("\n").append(value).append("\n").append(f).append("\n\n") }
    }
    private fun line(out: StringBuilder, label: String, value: Any?) {
        out.append("- ").append(label).append(": ")
            .append(value?.toString()?.ifEmpty { "(sin guardar)" } ?: "(sin guardar)").append("\n")
    }

    fun markdown(context: Context, now: Date = Date()): String {
        val out = StringBuilder()
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale("es", "ES")).format(now)
        out.append("# Backup de mediatel (Android)\n\n")
        out.append("> ⚠️ **Archivo en claro con secretos.** Contiene credenciales de Telegram y ")
            .append("contraseñas tal como están guardadas en este dispositivo. Guárdalo en un sitio ")
            .append("seguro, no lo compartas y no lo subas a Telegram ni a ningún servidor.\n\n")
        line(out, "Generado", stamp)
        line(out, "Aplicación", "mediatel " + Store.appVersion(context))
        line(out, "Tipo de dispositivo", Store.get(context, "device_type", "movil"))
        out.append("\n## Cuenta y credenciales de Telegram\n\n")
        secret(out, "api_id", Store.secret(context, "api_id"))
        secret(out, "api_hash", Store.secret(context, "api_hash"))
        secret(out, "Teléfono", Store.secret(context, "phone"))
        secret(out, "Token del bot de respaldo", Store.secret(context, "bot_token"))
        line(out, "Chat del bot (bot_chat_id)", Store.get(context, "bot_chat_id"))
        line(out, "Topic (topic_id)", Store.get(context, "topic_id"))
        line(out, "Id de dispositivo (device_id)", Store.get(context, "device_id"))
        val tdlib = File(context.filesDir, "tdlib")
        val tdlibFiles = if (tdlib.exists()) tdlib.walkTopDown().count { it.isFile } else 0
        line(out, "Estado de sesión TDLib", Td.authState)
        line(out, "Sesión TDLib en el dispositivo",
            if (tdlibFiles > 0) "guardada ($tdlibFiles archivo(s) binarios; no se pueden escribir en texto plano, para llevarla usa la copia cifrada .mediatel)"
            else "no guardada")
        out.append("\n## Cifrado, subida y WebDAV\n\n")
        line(out, "Cifrar al subir", if (Store.getBool(context, "encrypt", true)) "sí" else "no")
        secret(out, "Contraseña de cifrado general", Store.secret(context, "encryption_password"))
        secret(out, "Segunda contraseña general (doble cifrado)", Store.secret(context, "encryption_password_2"))
        line(out, "Tamaño de troceo general (MB)", Store.generalChunkMb(context))
        line(out, "Segundo de captura de preview", Store.getInt(context, "capture_sec", 30))
        line(out, "URL WebDAV", Store.get(context, "webdav_url"))
        line(out, "Usuario WebDAV", Store.get(context, "webdav_user"))
        secret(out, "Contraseña WebDAV", Store.secret(context, "webdav_password"))

        val channels = Store.channels(context)
        out.append("\n## Canales guardados (${channels.size})\n\n")
        if (channels.isEmpty()) out.append("Sin canales guardados.\n")
        channels.forEachIndexed { i, ch ->
            out.append("### ${i + 1}. ${ch.displayName}${if (i == 0) " ★ (por defecto)" else ""}\n\n")
            line(out, "Nombre original en Telegram", ch.title)
            line(out, "Nombre a mostrar", ch.customName)
            line(out, "Id del canal (chatId)", ch.chatId)
            line(out, "Tipo de archivos", ch.typeFilter)
            line(out, "Número máximo de sincronizados", ch.maxSync)
            line(out, "Tamaño de troceo de este canal (MB)", Store.normalizeChunkMb(ch.chunkMb))
            val own = Store.channelPassword(context, ch.chatId)
            if (own.isEmpty()) out.append("- Contraseña de cifrado propia: (sin guardar; usa la general)\n\n")
            else secret(out, "Contraseña de cifrado propia", own)
            val own2 = Store.channelPassword2(context, ch.chatId)
            if (own2.isEmpty()) out.append("- Segunda contraseña propia: (sin guardar; usa la segunda general si la hay)\n\n")
            else secret(out, "Segunda contraseña propia (doble cifrado)", own2)
            val access = Store.accessVerifier(context, ch.chatId)
            if (access.isEmpty()) out.append("- Contraseña de acceso: no está protegido\n\n")
            else {
                out.append("- Contraseña de acceso: protegido. La contraseña en claro no se guarda ")
                    .append("en el dispositivo, solo este verificador PBKDF2:\n\n")
                val f = fence(access); out.append(f).append("\n").append(access).append("\n").append(f).append("\n\n")
            }
        }

        val known = setOf("telegram_bot_token", "telegram_api_id", "telegram_api_hash",
            "telegram_phone", "encryption_password_secure", "mediatel_webdav_password", "telegram_chat_id")
        val extra = Store.rawSecretKeys(context).filter {
            it !in known && !it.startsWith("mediatel_channel_password_") &&
                !it.startsWith("mediatel_channel_password2_") &&
                !it.startsWith("mediatel_channel_access_")
        }.map { it to Store.secret(context, "raw_$it") }.filter { it.second.isNotEmpty() }
        if (extra.isNotEmpty()) {
            out.append("\n## Otros secretos guardados de copias importadas\n\n")
            for ((k, v) in extra) secret(out, k, v)
        }
        val rawPrefs = context.getSharedPreferences("pho_prefs", Context.MODE_PRIVATE).all
        if (rawPrefs.isNotEmpty()) {
            out.append("\n## Otros ajustes guardados de copias importadas\n\n")
            for ((k, v) in rawPrefs.toSortedMap()) line(out, k, v)
        }
        out.append("\n---\nAutor: Ángel\n")
        return out.toString()
    }
}
