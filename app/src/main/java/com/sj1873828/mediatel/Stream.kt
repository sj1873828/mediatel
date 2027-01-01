package com.sj1873828.mediatel

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException

// Lectura en streaming desde los trozos de Telegram, mismo mecanismo
// que ytdltel: bloques de 1 MiB con caché, ventana de descarga de
// TDLib con adelanto y clave derivada una sola vez por trozo.
// (Antes cada lectura pedía la cabecera y derivaba la clave PBKDF2
// de 120.000 iteraciones: el reproductor leía la duración pero se
// quedaba sin datos para reproducir.)
// Autor: Ángel

private class ChunkCache {
    private val cache = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>) = size > 12
    }
    fun get(i: Long): ByteArray? = synchronized(cache) { cache[i] }
    fun put(i: Long, b: ByteArray) { synchronized(cache) { cache[i] = b } }
}

// Ventana de descarga de TDLib para un archivo: apunta con adelanto
// y espera a que lo descargado cubra el rango pedido.
private class RangeDownloader(private val fileId: Int, private val fileSize: Long) {
    private var windowStart = -1L
    private var windowEnd = -1L
    private var completed = false

    fun downloadRange(offset: Long, length: Int): ByteArray {
        val neededEnd = offset + length
        val deadline = System.currentTimeMillis() + 180_000
        var lastRequest = 0L
        while (true) {
            val state = Td.fileState(fileId)
            val local = state.local
            val path = local?.path?.takeIf { it.isNotEmpty() }
            if (local != null && path != null && java.io.File(path).isFile) {
                if (local.isDownloadingCompleted) {
                    completed = true
                    return Td.readLocalRange(path, offset, length)
                }
                val coveredFrom = local.downloadOffset
                val coveredTo = local.downloadOffset + local.downloadedPrefixSize
                if (coveredFrom <= offset && coveredTo >= neededEnd)
                    return Td.readLocalRange(path, offset, length)
            }
            if (System.currentTimeMillis() > deadline)
                throw IOException("Telegram: el rango $offset..$neededEnd no llegó en 180 s")
            val aimed = !completed && windowStart in 0..offset && windowEnd >= neededEnd
            val inactive = local == null || !local.isDownloadingActive
            if (!aimed || (inactive && System.currentTimeMillis() - lastRequest > 2_000)) {
                val limit = if (fileSize > offset)
                    minOf(fileSize - offset, maxOf(length.toLong(), 8L * (Crypto.BLOCK + 16)))
                else length.toLong()
                Td.startDownloadRange(fileId, offset, limit)
                windowStart = offset; windowEnd = offset + limit
                lastRequest = System.currentTimeMillis()
            }
            Thread.sleep(120)
        }
    }
}

// Lector de un trozo: detecta WDF2/WDF1/claro una sola vez y sirve
// bloques en claro de 1 MiB con caché.
private class PartReader(
    private val chatId: Long, private val part: Part, private val password: String,
    private val password2: String = ""
) {
    private val lock = Any()
    private val cache = ChunkCache()
    private var downloader: RangeDownloader? = null
    var fileId: Int = 0
        private set
    private var header: Crypto.H2? = null
    private var decryptor: Crypto.Dec2? = null
    private var wdf1Plain: ByteArray? = null
    // WDF1 simple (el formato de cloudtel, también en vídeo y
    // audio): se atraviesa por rangos CTR como la capa interior
    // del WDFD, sin descargar el trozo entero de 75 MB para
    // empezar a reproducir ni cargarlo en memoria.
    private var wdf1Ctr: Crypto.GcmCtr? = null
    private var wdf1Size = -1L
    // Doble cifrado WDFD: capa exterior WDF1 (segunda contraseña)
    // atravesada por rangos CTR hasta el interior WDF2/WDF1.
    private var outerCtr: Crypto.GcmCtr? = null
    private var innerCtr: Crypto.GcmCtr? = null
    private var doublePlainSize = -1L
    private var plain = false
    private var opened = false

    val plainSize: Long get() = when {
        header != null -> header!!.plainSize
        doublePlainSize >= 0 -> doublePlainSize
        wdf1Size >= 0 -> wdf1Size
        wdf1Plain != null -> wdf1Plain!!.size.toLong()
        part.size > 0 -> part.size
        else -> 0
    }

    private fun open() {
        if (opened) return
        val (fid, remoteSize) = Td.fileRef(chatId, part.messageId)
        fileId = fid
        val dl = RangeDownloader(fid, remoteSize); downloader = dl
        val headLen = if (remoteSize in 1..79) remoteSize.toInt() else 80
        val head = dl.downloadRange(0, headLen)
        when {
            Crypto.isWdfd(head) -> {
                require(password2.isNotEmpty()) {
                    "Este archivo lleva doble cifrado: pon la segunda " +
                    "contraseña en Ajustes" }
                val outer = Crypto.GcmCtr(password2, head.copyOfRange(8, 24),
                    head.copyOfRange(24, 36))
                outerCtr = outer
                val innerHead = outer.decrypt(0,
                    head.copyOfRange(36, minOf(head.size, 80)))
                when {
                    Crypto.isWdf2(innerHead) -> {
                        val h = Crypto.parse2(innerHead, remoteSize - 52)
                        header = h; decryptor = Crypto.Dec2(h, password)
                    }
                    Crypto.isWdf1(innerHead) -> {
                        innerCtr = Crypto.GcmCtr(password,
                            innerHead.copyOfRange(4, 20),
                            innerHead.copyOfRange(20, 32))
                        doublePlainSize = if (part.size > 0) part.size
                            else maxOf(0, remoteSize - 100)
                    }
                    else -> doublePlainSize = if (part.size > 0) part.size
                        else maxOf(0, remoteSize - 52)
                }
            }
            Crypto.isWdf2(head) -> {
                val h = Crypto.parse2(head, remoteSize)
                header = h; decryptor = Crypto.Dec2(h, password)
            }
            Crypto.isWdf1(head) -> {
                wdf1Ctr = Crypto.GcmCtr(password,
                    head.copyOfRange(4, 20), head.copyOfRange(20, 32))
                wdf1Size = if (part.size > 0) part.size
                    else maxOf(0, remoteSize - 48)
            }
            else -> plain = true
        }
        opened = true
    }

    fun chunk(index: Long): ByteArray {
        cache.get(index)?.let { return it }
        synchronized(lock) {
            cache.get(index)?.let { return it }
            open()
            val out: ByteArray = when {
                header != null && outerCtr != null -> {
                    // WDFD con WDF2 interior: rango exterior ->
                    // bloque interior -> claro verificado por su tag.
                    val h = header!!
                    val innerOff = h.cipherOff(index)
                    val len = h.plainLen(index) + 16
                    val outerCipher = downloader!!.downloadRange(36 + innerOff, len)
                    decryptor!!.chunk(index, outerCtr!!.decrypt(innerOff, outerCipher))
                }
                header != null -> {
                    val h = header!!
                    val cipher = downloader!!.downloadRange(h.cipherOff(index), h.plainLen(index) + 16)
                    decryptor!!.chunk(index, cipher)
                }
                outerCtr != null -> {
                    // WDFD con WDF1 interior (o claro): dos capas
                    // CTR por rangos, sin descargar el trozo entero.
                    val offset = index * Crypto.BLOCK
                    val len = minOf(Crypto.BLOCK.toLong(),
                        plainSize - offset).toInt()
                    val innerOff = if (innerCtr != null) 32 + offset else offset
                    val outerCipher = downloader!!.downloadRange(36 + innerOff, len)
                    val innerCipher = outerCtr!!.decrypt(innerOff, outerCipher)
                    innerCtr?.decrypt(offset, innerCipher) ?: innerCipher
                }
                wdf1Ctr != null -> {
                    val offset = index * Crypto.BLOCK
                    val len = minOf(Crypto.BLOCK.toLong(),
                        plainSize - offset).toInt()
                    val cipher = downloader!!.downloadRange(32 + offset, len)
                    wdf1Ctr!!.decrypt(offset, cipher)
                }
                wdf1Plain != null -> {
                    val all = wdf1Plain!!
                    val from = (index * Crypto.BLOCK).toInt()
                    all.copyOfRange(from, minOf(all.size, from + Crypto.BLOCK))
                }
                else -> {
                    val offset = index * Crypto.BLOCK
                    val len = minOf(Crypto.BLOCK.toLong(), plainSize - offset).toInt()
                    downloader!!.downloadRange(offset, len)
                }
            }
            cache.put(index, out)
            return out
        }
    }

    fun readAt(offset: Long, length: Int): ByteArray {
        val wanted = minOf(length.toLong(), plainSize - offset).toInt()
        if (wanted <= 0) return ByteArray(0)
        val out = ByteArray(wanted); var done = 0
        while (done < wanted) {
            val pos = offset + done
            val index = pos / Crypto.BLOCK
            val block = chunk(index)
            val within = (pos - index * Crypto.BLOCK).toInt()
            val count = minOf(wanted - done, block.size - within)
            if (count <= 0) break
            block.copyInto(out, done, within, within + count); done += count
            // Precarga del siguiente bloque en segundo plano: al
            // llegar el reproductor ya está en caché y no se para.
            val next = index + 1
            if (cache.get(next) == null && next * Crypto.BLOCK < plainSize) {
                Thread { try { chunk(next) } catch (e: Exception) { } }
                    .apply { isDaemon = true; name = "mediatel-prefetch" }.start()
            }
        }
        return if (done == wanted) out else out.copyOf(done)
    }
}

// Archivo completo (uno o varios trozos) como un solo flujo en claro.
class EntryReader(private val chatId: Long, private val entry: Entry,
                  private val password: String, private val password2: String = "") {
    private val parts: List<Part> = entry.parts.ifEmpty {
        listOf(Part(entry.originalMessageId, null, null, null, entry.size, 0, entry.format))
    }
    private val starts = LongArray(parts.size).also { a ->
        var acc = 0L; parts.forEachIndexed { i, p -> a[i] = acc; acc += p.size }
    }
    private val readers = arrayOfNulls<PartReader>(parts.size)
    private val lock = Any()

    val plainSize: Long = if (entry.size > 0) entry.size else parts.sumOf { it.size }
    val chunkSize: Int = Crypto.BLOCK

    private fun readerFor(i: Int): PartReader =
        readers[i] ?: PartReader(chatId, parts[i], password, password2).also { readers[i] = it }
    // Al avanzar a un trozo nuevo, el anterior ya reproducido se
    // borra de la caché de TDLib en segundo plano: streaming real,
    // sin acumular la película entera en el almacenamiento.
    private var lastPart = -1
    private fun notePart(pi: Int) {
        if (pi == lastPart) return
        val previous = lastPart; lastPart = pi
        if (previous in readers.indices) {
            val fid = readers[previous]?.fileId ?: 0
            readers[previous] = null
            if (fid != 0) Thread { Td.deleteDownloaded(fid) }
                .apply { isDaemon = true; name = "mediatel-cache" }.start()
        }
    }

    // Lectura exacta del rango pedido, sin copiar el bloque de
    // 1 MiB entero en cada lectura del reproductor (antes cada
    // read de ExoPlayer copiaba 1 MiB aunque pidiera 64 KiB).
    fun readAt(offset: Long, length: Int): ByteArray {
        val wanted = minOf(length.toLong(), plainSize - offset).toInt()
        if (wanted <= 0) return ByteArray(0)
        synchronized(lock) {
            val out = ByteArray(wanted); var done = 0
            while (done < wanted) {
                val pos = offset + done
                var pi = starts.indexOfLast { it <= pos }; if (pi < 0) pi = 0
                val within = pos - starts[pi]
                val available = parts[pi].size - within
                if (available <= 0) break
                val count = minOf((wanted - done).toLong(), available).toInt()
                notePart(pi)
                val bytes = readerFor(pi).readAt(within, count)
                if (bytes.isEmpty()) break
                bytes.copyInto(out, done, 0, bytes.size); done += bytes.size
            }
            return if (done == wanted) out else out.copyOf(done)
        }
    }

    fun plainChunk(index: Long): ByteArray {
        val offset = index * chunkSize
        val length = minOf(chunkSize.toLong(), plainSize - offset).toInt()
        if (length <= 0) return ByteArray(0)
        synchronized(lock) {
            val out = ByteArray(length); var done = 0
            while (done < length) {
                val pos = offset + done
                var pi = starts.indexOfLast { it <= pos }; if (pi < 0) pi = 0
                val within = pos - starts[pi]
                val available = parts[pi].size - within
                if (available <= 0) break
                val count = minOf((length - done).toLong(), available).toInt()
                notePart(pi)
                val bytes = readerFor(pi).readAt(within, count)
                if (bytes.isEmpty()) break
                bytes.copyInto(out, done, 0, bytes.size); done += bytes.size
            }
            return if (done == length) out else out.copyOf(done)
        }
    }
}

class EntryDataSource(private val reader: EntryReader) : BaseDataSource(true) {
    private var uri: Uri? = null
    private var position = 0L
    private var remaining = 0L

    class Factory(private val reader: EntryReader) : DataSource.Factory {
        override fun createDataSource(): DataSource = EntryDataSource(reader)
    }

    override fun open(spec: DataSpec): Long {
        transferInitializing(spec)
        uri = spec.uri; position = spec.position
        val available = (reader.plainSize - position).coerceAtLeast(0)
        remaining = if (spec.length == C.LENGTH_UNSET.toLong()) available
            else minOf(spec.length, available)
        transferStarted(spec)
        return remaining
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0L || position >= reader.plainSize) return C.RESULT_END_OF_INPUT
        val want = minOf(length.toLong(), remaining).toInt()
        val bytes = try { reader.readAt(position, want) }
            catch (e: Exception) { throw IOException("Streaming Telegram: ${e.message}", e) }
        val count = bytes.size
        if (count <= 0) return C.RESULT_END_OF_INPUT
        bytes.copyInto(buffer, offset, 0, count)
        position += count; remaining -= count
        bytesTransferred(count)
        return count
    }
    override fun getUri(): Uri? = uri
    override fun close() { uri = null; transferEnded() }
}
