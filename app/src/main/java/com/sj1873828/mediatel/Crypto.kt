package com.sj1873828.mediatel

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// Formatos compartidos con ytdltel/wdFotos. Autor: Ángel
object Crypto {
    private const val ITER = 120_000
    private val AAD1 = "wdFotos-telegram-v1".toByteArray()
    private val AAD2 = "wdFotos-telegram-v2".toByteArray()
    private val rnd = SecureRandom()
    const val BLOCK = 1_048_576

    fun key(password: String, salt: ByteArray): SecretKeySpec {
        var u = hmac(password.toByteArray(Charsets.UTF_8), salt + byteArrayOf(0,0,0,1))
        val out = u.copyOf()
        repeat(ITER - 1) { u = hmac(password.toByteArray(Charsets.UTF_8), u); for (i in out.indices) out[i] = (out[i].toInt() xor u[i].toInt()).toByte() }
        return SecretKeySpec(out, "AES")
    }
    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256"); m.init(SecretKeySpec(key, "HmacSHA256")); return m.doFinal(data)
    }
    fun isWdf1(b: ByteArray) = b.size >= 4 && String(b, 0, 4) == "WDF1"
    fun isWdf2(b: ByteArray) = b.size >= 4 && String(b, 0, 4) == "WDF2"
    // WDFD: doble cifrado opcional, mismo formato que cloudtel
    // (Ángel, 2027-01-01). Marca WDFD + WDF1 exterior con la
    // segunda contraseña envolviendo el interior con la primera:
    // WDF1 si no es streaming y WDF2 si es vídeo/audio, para que
    // el reproductor siga buscando por bloques sin descargar el
    // trozo entero. Sin segunda contraseña se sigue escribiendo
    // WDF1/WDF2 normal, compatible con ytdltel/wdFotos.
    fun isWdfd(b: ByteArray) = b.size >= 4 && String(b, 0, 4) == "WDFD"

    fun encrypt1(plain: ByteArray, password: String): ByteArray {
        val salt = ByteArray(16).also(rnd::nextBytes); val nonce = ByteArray(12).also(rnd::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key(password, salt), GCMParameterSpec(128, nonce)); c.updateAAD(AAD1)
        return "WDF1".toByteArray() + salt + nonce + c.doFinal(plain)
    }
    fun decrypt1(data: ByteArray, password: String): ByteArray {
        require(isWdf1(data)) { "No es un archivo cifrado WDF1" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(password, data.copyOfRange(4, 20)), GCMParameterSpec(128, data.copyOfRange(20, 32))); c.updateAAD(AAD1)
        return c.doFinal(data.copyOfRange(32, data.size))
    }
    // WDF1 en streaming, mismo formato exacto: la copia completa
    // ya no se carga entera en memoria (zip + cifrado + relectura
    // eran varias copias del archivo y la app se cerraba por
    // falta de memoria en canales grandes).
    class Encrypt1OutputStream(private val out: OutputStream,
                               password: String) : OutputStream() {
        private val cipher: Cipher
        private var finished = false
        init {
            val salt = ByteArray(16).also(rnd::nextBytes)
            val nonce = ByteArray(12).also(rnd::nextBytes)
            cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(password, salt),
                GCMParameterSpec(128, nonce))
            cipher.updateAAD(AAD1)
            out.write("WDF1".toByteArray()); out.write(salt); out.write(nonce)
        }
        override fun write(b: Int) { write(byteArrayOf(b.toByte())) }
        override fun write(b: ByteArray, off: Int, len: Int) {
            // Nunca pasar un bloque enorme a Cipher.update: Conscrypt
            // reserva otro bloque del mismo tamaño y una meta.json
            // de 271 MB cerraba la app por OutOfMemoryError al
            // exportar (Ángel, 2027-01-01). En trozos de 64 KiB el
            // formato WDF1 es idéntico y la memoria queda acotada.
            var pos = off; var left = len
            while (left > 0) {
                val n = minOf(64 * 1024, left)
                val enc = cipher.update(b, pos, n)
                if (enc != null && enc.isNotEmpty()) out.write(enc)
                pos += n; left -= n
            }
        }
        override fun flush() { out.flush() }
        fun finish() {
            if (finished) return; finished = true
            val tail = cipher.doFinal()
            if (tail.isNotEmpty()) out.write(tail)
            out.flush()
        }
        override fun close() { finish(); out.close() }
    }
    class Decrypt1InputStream(private val input: InputStream,
                              password: String) : InputStream() {
        private val cipher: Cipher
        private var plain = ByteArray(0); private var pos = 0
        private var ended = false
        init {
            val head = ByteArray(32); var read = 0
            while (read < 32) {
                val n = input.read(head, read, 32 - read)
                require(n > 0) { "No es un archivo cifrado WDF1" }; read += n
            }
            require(isWdf1(head)) { "No es un archivo cifrado WDF1" }
            cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,
                key(password, head.copyOfRange(4, 20)),
                GCMParameterSpec(128, head.copyOfRange(20, 32)))
            cipher.updateAAD(AAD1)
        }
        private fun fill(): Boolean {
            if (pos < plain.size) return true
            if (ended) return false
            val buf = ByteArray(64 * 1024)
            val n = input.read(buf)
            plain = if (n < 0) { ended = true; cipher.doFinal() }
                    else cipher.update(buf, 0, n) ?: ByteArray(0)
            pos = 0
            return plain.isNotEmpty() || fill()
        }
        override fun read(): Int =
            if (!fill()) -1 else plain[pos++].toInt() and 255
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!fill()) return -1
            val n = minOf(len, plain.size - pos)
            plain.copyInto(b, off, pos, pos + n); pos += n
            return n
        }
        override fun close() { input.close() }
    }

    // Cifra en WDF1 o, con segunda contraseña, en WDFD (exterior
    // con la segunda envolviendo un WDF1 interior con la primera),
    // en streaming y con el formato exacto de cloudtel.
    class EncryptOutputStream(out: OutputStream, password: String,
                              password2: String) : OutputStream() {
        private val outer: Encrypt1OutputStream?
        private val inner: Encrypt1OutputStream
        init {
            if (password2.isEmpty()) {
                outer = null; inner = Encrypt1OutputStream(out, password)
            } else {
                out.write("WDFD".toByteArray())
                outer = Encrypt1OutputStream(out, password2)
                inner = Encrypt1OutputStream(outer, password)
            }
        }
        override fun write(b: Int) { inner.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { inner.write(b, off, len) }
        override fun flush() { inner.flush() }
        override fun close() { inner.finish(); outer?.finish(); inner.close() }
    }
    // WDF2 con doble cifrado: interior WDF2 (bloques de 1 MiB con
    // su tag, acceso aleatorio) envuelto en el WDF1 exterior de la
    // segunda contraseña, con marca WDFD delante.
    fun encrypt2Double(input: InputStream, output: OutputStream,
                       plainSize: Long, password: String, password2: String) {
        output.write("WDFD".toByteArray())
        val outer = Encrypt1OutputStream(output, password2)
        encrypt2(input, outer, plainSize, password)
        outer.finish(); output.flush()
    }
    // Descifra WDF2 en streaming bloque a bloque.
    fun decrypt2To(input: InputStream, out: OutputStream, password: String) {
        val head = ByteArray(44); var read = 0
        while (read < 44) { val n = input.read(head, read, 44 - read)
            require(n > 0) { "No es un archivo cifrado WDF2" }; read += n }
        val h = parse2(head); val d = Dec2(h, password)
        for (i in 0 until h.chunks) {
            val buf = ByteArray(h.plainLen(i) + 16); var r = 0
            while (r < buf.size) { val n = input.read(buf, r, buf.size - r)
                require(n > 0) { "Archivo WDF2 truncado" }; r += n }
            out.write(d.chunk(i, buf))
        }
        out.flush()
    }
    // Descifra un trozo entero a out sea cual sea su formato:
    // claro, WDF1, WDF2 o WDFD (interior WDF1 o WDF2). Los WDF1/
    // WDF2 antiguos se leen solo con la primera contraseña aunque
    // haya segunda puesta; WDFD exige la segunda.
    fun decodeTo(input: InputStream, out: OutputStream,
                 password: String, password2: String) {
        val buffered = java.io.BufferedInputStream(input)
        val head = ByteArray(4); buffered.mark(8); var read = 0
        while (read < 4) { val n = buffered.read(head, read, 4 - read)
            if (n < 0) break; read += n }
        when {
            isWdfd(head) -> {
                require(password2.isNotEmpty()) {
                    "Este archivo lleva doble cifrado: pon la segunda " +
                    "contraseña en Ajustes" }
                decodeTo(Decrypt1InputStream(buffered, password2), out,
                    password, "")
            }
            isWdf1(head) -> { buffered.reset()
                Decrypt1InputStream(buffered, password).use { it.copyTo(out) } }
            isWdf2(head) -> { buffered.reset(); decrypt2To(buffered, out, password) }
            else -> { buffered.reset(); buffered.copyTo(out) }
        }
        out.flush()
    }
    // AES-GCM es CTR por dentro: con la clave derivada se puede
    // descifrar un rango suelto sin leer desde el principio
    // (contador = nonce + 2 + bloque). Sirve para atravesar la
    // capa exterior WDF1 del WDFD y llegar al bloque WDF2
    // interior, cuyo tag sí verifica el contenido al reproducir.
    class GcmCtr(password: String, salt: ByteArray, private val nonce: ByteArray) {
        private val k = key(password, salt)
        fun decrypt(offset: Long, cipher: ByteArray): ByteArray {
            val out = ByteArray(cipher.size)
            val ecb = Cipher.getInstance("AES/ECB/NoPadding")
            ecb.init(Cipher.ENCRYPT_MODE, k)
            var done = 0
            while (done < cipher.size) {
                val pos = offset + done
                val counter = ByteArray(16); nonce.copyInto(counter)
                p32(counter, 12, 2 + pos / 16)
                val stream = ecb.doFinal(counter)
                val within = (pos % 16).toInt()
                val n = minOf(16 - within, cipher.size - done)
                for (j in 0 until n)
                    out[done + j] = (cipher[done + j].toInt() xor
                        stream[within + j].toInt()).toByte()
                done += n
            }
            return out
        }
    }
    fun encryptFile1(input: File, output: File, password: String) { output.writeBytes(encrypt1(input.readBytes(), password)) }
    fun decryptFile1(input: File, output: File, password: String) { output.writeBytes(decrypt1(input.readBytes(), password)) }

    class H2(val raw: ByteArray, val salt: ByteArray, val prefix: ByteArray, val chunk: Int, val plainSize: Long) {
        val chunks get() = if (plainSize == 0L) 0 else (plainSize + chunk - 1) / chunk
        val cipherSize get() = 44 + plainSize + chunks * 16
        fun plainLen(i: Long) = minOf(chunk.toLong(), plainSize - i * chunk).toInt()
        fun cipherOff(i: Long) = 44 + i * (chunk.toLong() + 16)
    }
    private fun u32(b: ByteArray, o: Int) = ((b[o].toLong() and 255) shl 24) or ((b[o+1].toLong() and 255) shl 16) or ((b[o+2].toLong() and 255) shl 8) or (b[o+3].toLong() and 255)
    private fun u64(b: ByteArray, o: Int) = (u32(b, o) shl 32) or u32(b, o + 4)
    private fun p32(b: ByteArray, o: Int, v: Long) { for (i in 0..3) b[o+i] = (v ushr (24 - 8*i)).toByte() }
    private fun p64(b: ByteArray, o: Int, v: Long) { p32(b, o, v ushr 32); p32(b, o+4, v) }
    fun parse2(head: ByteArray, cipherSize: Long = -1): H2 {
        require(head.size >= 44 && isWdf2(head)) { "No es WDF2" }
        val raw = head.copyOf(44); val chunk = u32(raw, 28).toInt()
        fun make(ps: Long) = H2(raw, raw.copyOfRange(4,20), raw.copyOfRange(20,28), chunk, ps)
        val h = make(u64(raw, 32))
        if (cipherSize > 0 && h.cipherSize != cipherSize) { val a = make(u64(raw, 36)); if (a.cipherSize == cipherSize) return a }
        return h
    }
    private fun cipher2(mode: Int, k: SecretKeySpec, h: H2, i: Long, len: Int): Cipher {
        val nonce = ByteArray(12); h.prefix.copyInto(nonce); p32(nonce, 8, i)
        val aad = ByteArray(AAD2.size + 44 + 12); AAD2.copyInto(aad); h.raw.copyInto(aad, AAD2.size)
        p64(aad, AAD2.size + 44, i); p32(aad, AAD2.size + 52, len.toLong())
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(mode, k, GCMParameterSpec(128, nonce)); c.updateAAD(aad); return c
    }
    fun encrypt2(input: InputStream, output: OutputStream, plainSize: Long, password: String) {
        val salt = ByteArray(16).also(rnd::nextBytes); val prefix = ByteArray(8).also(rnd::nextBytes)
        val raw = ByteArray(44); "WDF2".toByteArray().copyInto(raw); salt.copyInto(raw, 4); prefix.copyInto(raw, 20)
        p32(raw, 28, BLOCK.toLong()); p64(raw, 32, plainSize); output.write(raw)
        val h = H2(raw, salt, prefix, BLOCK, plainSize); val k = key(password, salt)
        var i = 0L; var left = plainSize
        while (left > 0) { val len = minOf(BLOCK.toLong(), left).toInt(); val buf = ByteArray(len); var read = 0
            while (read < len) { val n = input.read(buf, read, len - read); require(n > 0) { "Archivo truncado" }; read += n }
            output.write(cipher2(Cipher.ENCRYPT_MODE, k, h, i, len).doFinal(buf)); left -= len; i++ }
    }
    class Dec2(val h: H2, password: String) {
        private val k = key(password, h.salt)
        fun chunk(i: Long, cipher: ByteArray): ByteArray = cipher2(Cipher.DECRYPT_MODE, k, h, i, h.plainLen(i)).doFinal(cipher)
    }
    fun decrypt2File(input: File, output: File, password: String) {
        val head = ByteArray(44); input.inputStream().use { it.read(head) }
        val h = parse2(head, input.length()); val d = Dec2(h, password)
        java.io.RandomAccessFile(input, "r").use { raf -> output.outputStream().use { out ->
            for (i in 0 until h.chunks) { val buf = ByteArray(h.plainLen(i) + 16); raf.seek(h.cipherOff(i)); raf.readFully(buf); out.write(d.chunk(i, buf)) } } }
    }
    // wdcat.bin: "WDCAT" + versión + 2 reserva + JSON cifrado.
    // Versión 1 = WDF1 con la primera contraseña; versión 2 =
    // doble cifrado como cloudtel: WDF1 exterior con la segunda
    // envolviendo un WDF1 interior con la primera (sin marca
    // WDFD dentro, lo indica el byte de versión).
    fun wdcatEncode(json: String, password: String,
                    password2: String = ""): ByteArray =
        if (password2.isEmpty())
            "WDCAT".toByteArray() + byteArrayOf(1, 0, 0) +
                encrypt1(json.toByteArray(Charsets.UTF_8), password)
        else
            "WDCAT".toByteArray() + byteArrayOf(2, 0, 0) +
                encrypt1(encrypt1(json.toByteArray(Charsets.UTF_8), password),
                    password2)
    fun wdcatDecode(data: ByteArray, password: String,
                    password2: String = ""): String {
        require(data.size > 8 && String(data, 0, 5) == "WDCAT") { "No es wdcat.bin" }
        val payload = data.copyOfRange(8, data.size)
        val plain = when {
            data[5].toInt() >= 2 -> {
                require(password2.isNotEmpty()) {
                    "Este wdcat lleva doble cifrado: pon la segunda " +
                    "contraseña en Ajustes" }
                decrypt1(decrypt1(payload, password2), password)
            }
            isWdfd(payload) -> {
                require(password2.isNotEmpty()) {
                    "Este wdcat lleva doble cifrado: pon la segunda " +
                    "contraseña en Ajustes" }
                decrypt1(decrypt1(payload.copyOfRange(4, payload.size),
                    password2), password)
            }
            else -> decrypt1(payload, password)
        }
        return String(plain, Charsets.UTF_8)
    }
    // wdcat en streaming desde archivo (1.0.34): el catálogo de
    // Marc pesa ~36 MB cifrado; descifrarlo entero en memoria
    // hacía varias copias de 36 MB y el Fire TV normal (heap
    // 128 MB) cerraba la app con OutOfMemoryError al cargar la
    // configuración. Así solo vive el texto JSON resultante.
    // Acepta lo mismo que cloudtel: WDCAT v1/v2, WDF1 o WDFD
    // directo y un wdcat.json antiguo en claro.
    fun wdcatDecodeFile(file: File, password: String,
                        password2: String = ""): String =
        wdcatReader(file, password, password2).use { it.readText() }

    // Lector en streaming del JSON del wdcat (1.0.64): el texto
    // nunca vive entero en memoria. Antes se acumulaba en un
    // StringBuilder y con un catálogo grande pedía una
    // asignación de 268 MB: OutOfMemoryError al abrir/operar.
    // El llamante cierra el lector.
    fun wdcatReader(file: File, password: String,
                    password2: String = ""): java.io.Reader {
        val head = ByteArray(8)
        file.inputStream().buffered().use { input ->
            var read = 0
            while (read < 8) {
                val n = input.read(head, read, 8 - read)
                if (n < 0) break; read += n
            }
        }
        val first = head.firstOrNull {
            it != ' '.code.toByte() && it != '\n'.code.toByte() &&
            it != '\r'.code.toByte() && it != '\t'.code.toByte() }
        if (first == '{'.code.toByte())
            return file.inputStream().buffered().reader(Charsets.UTF_8)
        val input = file.inputStream().buffered()
        try {
            val isWdcat = String(head, 0, 5) == "WDCAT"
            if (isWdcat) {
                var skipped = 0
                while (skipped < 8) {
                    val n = input.skip((8 - skipped).toLong()).toInt()
                    require(n > 0) { "No es wdcat cifrado" }; skipped += n
                }
            } else require(isWdf1(head) || isWdfd(head)) {
                "No es wdcat cifrado" }
            val double = (isWdcat && head[5].toInt() >= 2) || isWdfd(head)
            val plain: InputStream = if (double) {
                require(password2.isNotEmpty()) {
                    "Este wdcat lleva doble cifrado: pon la segunda " +
                    "contraseña en Ajustes" }
                if (isWdfd(head)) {
                    var skipped = 0
                    while (skipped < 4) {
                        val n = input.skip((4 - skipped).toLong()).toInt()
                        require(n > 0) { "No es wdcat cifrado" }; skipped += n
                    }
                }
                Decrypt1InputStream(Decrypt1InputStream(input, password2),
                    password)
            } else Decrypt1InputStream(input, password)
            return plain.bufferedReader(Charsets.UTF_8)
        } catch (e: Exception) {
            try { input.close() } catch (x: Exception) { }
            throw e
        }
    }

}
