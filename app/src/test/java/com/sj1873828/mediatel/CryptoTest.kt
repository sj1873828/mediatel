package com.sj1873828.mediatel

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

// Doble cifrado WDFD/WDCAT v2 como cloudtel. Autor: Ángel
class CryptoTest {
    private fun decode(data: ByteArray, p1: String, p2: String): ByteArray {
        val out = ByteArrayOutputStream()
        Crypto.decodeTo(ByteArrayInputStream(data), out, p1, p2)
        return out.toByteArray()
    }

    @Test fun wdfdInteriorWdf1() {
        val plain = ByteArray(200_000) { (it * 31 % 251).toByte() }
        val out = ByteArrayOutputStream()
        Crypto.EncryptOutputStream(out, "primera", "segunda")
            .use { it.write(plain) }
        val data = out.toByteArray()
        assertTrue(Crypto.isWdfd(data))
        assertArrayEquals(plain, decode(data, "primera", "segunda"))
    }

    @Test fun wdfdInteriorWdf2YSeekExterior() {
        val plain = ByteArray(Crypto.BLOCK * 2 + 12345) {
            (it * 17 % 241).toByte() }
        val out = ByteArrayOutputStream()
        Crypto.encrypt2Double(ByteArrayInputStream(plain), out,
            plain.size.toLong(), "primera", "segunda")
        val data = out.toByteArray()
        assertTrue(Crypto.isWdfd(data))
        assertArrayEquals(plain, decode(data, "primera", "segunda"))
        // Seek como el reproductor: capa exterior por rangos CTR
        // hasta el bloque WDF2 interior 1, sin leer desde el inicio.
        val outer = Crypto.GcmCtr("segunda", data.copyOfRange(8, 24),
            data.copyOfRange(24, 36))
        val innerHead = outer.decrypt(0, data.copyOfRange(36, 80))
        assertTrue(Crypto.isWdf2(innerHead))
        val h = Crypto.parse2(innerHead, (data.size - 52).toLong())
        val innerOff = h.cipherOff(1)
        val len = h.plainLen(1) + 16
        val outerCipher = data.copyOfRange((36 + innerOff).toInt(),
            (36 + innerOff + len).toInt())
        val block = Crypto.Dec2(h, "primera")
            .chunk(1, outer.decrypt(innerOff, outerCipher))
        assertArrayEquals(
            plain.copyOfRange(Crypto.BLOCK, Crypto.BLOCK * 2), block)
    }

    // Exportar: un write() de varios MB en una sola llamada (la
    // meta.json gigante) se cifra en trozos de 64 KiB y el
    // resultado sigue siendo WDF1 válido.
    @Test fun bloqueGrandeEnUnSoloWrite() {
        val plain = ByteArray(3_000_000) { (it * 7 % 253).toByte() }
        val out = ByteArrayOutputStream()
        Crypto.Encrypt1OutputStream(out, "primera").use { it.write(plain) }
        assertTrue(Crypto.isWdf1(out.toByteArray()))
        assertArrayEquals(plain, decode(out.toByteArray(), "primera", ""))
    }

    @Test fun simpleSigueCompatibleSinSegunda() {
        val plain = "hola".toByteArray()
        val out = ByteArrayOutputStream()
        Crypto.EncryptOutputStream(out, "primera", "").use { it.write(plain) }
        assertTrue(Crypto.isWdf1(out.toByteArray()))
        assertArrayEquals(plain, decode(out.toByteArray(), "primera", "segunda"))
    }

    @Test fun wdcatV1YV2() {
        val json = """{"format":"wdcat","entries":[]}"""
        val v1 = Crypto.wdcatEncode(json, "primera")
        assertEquals(1, v1[5].toInt())
        assertEquals(json, Crypto.wdcatDecode(v1, "primera"))
        assertEquals(json, Crypto.wdcatDecode(v1, "primera", "segunda"))
        val v2 = Crypto.wdcatEncode(json, "primera", "segunda")
        assertEquals(2, v2[5].toInt())
        assertEquals(json, Crypto.wdcatDecode(v2, "primera", "segunda"))
    }

    @Test fun gcmCtrRangoSuelto() {
        val plain = ByteArray(100_000) { (it * 13 % 239).toByte() }
        val data = Crypto.encrypt1(plain, "primera")
        val ctr = Crypto.GcmCtr("primera", data.copyOfRange(4, 20),
            data.copyOfRange(20, 32))
        val offset = 50_001
        val cipher = data.copyOfRange(32 + offset, 32 + offset + 5000)
        assertArrayEquals(plain.copyOfRange(offset, offset + 5000),
            ctr.decrypt(offset.toLong(), cipher))
    }
}
