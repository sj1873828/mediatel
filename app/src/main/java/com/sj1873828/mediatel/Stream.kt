package com.sj1873828.mediatel

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException

// Lectura por rangos desde los trozos de Telegram, descifrando WDF2/WDF1.
// Autor: Ángel
class EntryDataSource(private val chatId: Long, private val entry: Entry, private val password: String) : BaseDataSource(false) {
    private var position = 0L
    private var remaining = 0L
    private var uri: Uri? = null
    private val plainCache = HashMap<String, ByteArray>()
    private val fileIds = HashMap<Long, Int>()

    override fun open(spec: DataSpec): Long {
        uri = spec.uri; position = spec.position
        val total = if (entry.size > 0) entry.size else entry.parts.sumOf { it.size }
        remaining = if (spec.length != C.LENGTH_UNSET.toLong()) spec.length else total - position
        if (remaining < 0) throw IOException("Posición fuera del archivo")
        transferInitializing(spec); transferStarted(spec)
        return remaining
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val want = minOf(length.toLong(), remaining, 512L * 1024).toInt()
        val bytes = readPlain(position, want)
        if (bytes.isEmpty()) return C.RESULT_END_OF_INPUT
        bytes.copyInto(buffer, offset); position += bytes.size; remaining -= bytes.size
        bytesTransferred(bytes.size); return bytes.size
    }
    override fun getUri(): Uri? = uri
    override fun close() { transferEnded() }

    private fun fileId(messageId: Long): Int = fileIds.getOrPut(messageId) { Td.fileRef(chatId, messageId).first }

    // Lee [pos, pos+len) en claro cruzando trozos.
    private fun readPlain(pos: Long, len: Int): ByteArray {
        if (entry.parts.isEmpty()) return readPart(Part(entry.originalMessageId, null, null, null, entry.size, 0, entry.format), 0, pos, len)
        var acc = 0L
        for ((idx, part) in entry.parts.withIndex()) {
            val partSize = if (part.size > 0) part.size else entry.size - acc
            if (pos < acc + partSize) {
                val within = pos - acc
                val take = minOf(len.toLong(), partSize - within).toInt()
                val first = readPart(part, idx, within, take)
                if (first.size >= len || idx == entry.parts.lastIndex) return first
                val rest = readPlain(pos + first.size, len - first.size)
                return first + rest
            }
            acc += partSize
        }
        return ByteArray(0)
    }
    // Rango con respaldo: si TDLib no sirve el rango, se descarga
    // el trozo entero (suelen ser de 1 MB) y se lee de ahí.
    private fun range(part: Part, fid: Int, offset: Long, length: Int): ByteArray =
        try { Td.downloadRange(fid, offset, length) }
        catch (e: Exception) {
            val f = Td.downloadWhole(chatId, part.messageId)
            java.io.RandomAccessFile(f, "r").use { raf ->
                val n = minOf(length.toLong(), maxOf(0L, raf.length() - offset)).toInt()
                val out = ByteArray(n); raf.seek(offset); raf.readFully(out); out }
        }
    private fun readPart(part: Part, partIdx: Int, within: Long, len: Int): ByteArray {
        val fid = fileId(part.messageId)
        val remoteSize = try { Td.fileRef(chatId, part.messageId).second } catch (e: Exception) { 0L }
        val headLen = if (remoteSize in 1..43) remoteSize.toInt() else 44
        val head = range(part, fid, 0, headLen)
        return when {
            Crypto.isWdf2(head) -> {
                val remote = Td.fileRef(chatId, part.messageId).second
                val h = Crypto.parse2(head, remote)
                val dec = Crypto.Dec2(h, password)
                val out = java.io.ByteArrayOutputStream(); var p = within; var left = len
                while (left > 0) {
                    val block = p / h.chunk; val inBlock = (p % h.chunk).toInt()
                    val key = "$partIdx-$block"
                    val plain = plainCache.getOrPut(key) {
                        if (plainCache.size > 8) plainCache.clear()
                        val cipher = range(part, fid, h.cipherOff(block), h.plainLen(block) + 16)
                        dec.chunk(block, cipher)
                    }
                    val take = minOf(left, plain.size - inBlock)
                    out.write(plain, inBlock, take); p += take; left -= take
                }
                out.toByteArray()
            }
            Crypto.isWdf1(head) -> {
                val key = "wdf1-$partIdx"
                val plain = plainCache.getOrPut(key) {
                    val f = Td.downloadWhole(chatId, part.messageId)
                    Crypto.decrypt1(f.readBytes(), password)
                }
                plain.copyOfRange(within.toInt(), minOf(plain.size.toLong(), within + len).toInt())
            }
            else -> range(part, fid, within, len)
        }
    }
}
