package com.sj1873828.mediatel

import org.junit.Assert.assertEquals
import org.junit.Test

// Autor: Ángel
class ChunkTest {
    @Test fun troceoPorDefecto75() {
        assertEquals(75, Store.DEFAULT_CHUNK_MB)
        assertEquals(75, Store.normalizeChunkMb(0))
        assertEquals(75, Store.normalizeChunkMb(1))
        assertEquals(75, Channel(1, "Canal").chunkMb)
        assertEquals(75, Entry(id = "x", title = "x").chunkMb)
    }

    @Test fun troceoConfiguradoSeRespeta() {
        assertEquals(50, Store.normalizeChunkMb(50))
        assertEquals(1900, Store.normalizeChunkMb(5000))
    }
}
