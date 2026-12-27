package com.sj1873828.mediatel

import org.junit.Assert.assertEquals
import org.junit.Test

// Autor: Ángel
class MultimediaTest {
    private fun e(id: String, title: String, type: String, msg: Long = 0,
                  groupId: String? = null, groupTitle: String? = null,
                  encrypted: Boolean = false, partMsg: Long = 0,
                  remoteName: String? = null) = Entry(
        id = id, title = title, type = type, originalMessageId = msg,
        groupId = groupId, groupTitle = groupTitle, encrypted = encrypted,
        parts = if (partMsg != 0L) mutableListOf(
            Part(partMsg, null, null, remoteName, 1, 1, null)) else mutableListOf())

    @Test fun ejemploDeAngelSinCifrar() {
        // Catálogo desordenado (tandas de nuevo a viejo): manda el
        // message_id ascendente, imagen abre y resto dentro.
        val groups = multimediaGroups(listOf(
            e("5", "v2.mkv", "video", 60), e("2", "video2.mp4", "video", 30),
            e("0", "portada.jpg", "image", 10), e("4", "vide1.mkv", "video", 50),
            e("1", "video1.mp4", "video", 20), e("3", "archivo.png", "image", 40)))
        assertEquals(listOf("portada", "archivo"), groups.map { it.title })
        assertEquals(listOf("video1.mp4", "video2.mp4"),
            groups[0].content.map { it.title })
        assertEquals(listOf("vide1.mkv", "v2.mkv"),
            groups[1].content.map { it.title })
    }

    @Test fun ejemploDeAngelCifradoSinOriginal() {
        // Fichas cifradas de wdcat sin originalMessageId: manda el
        // primer trozo de cada ficha.
        val groups = multimediaGroups(listOf(
            e("2", "video2.mp4", "video", encrypted = true, partMsg = 300),
            e("0", "portada.jpg", "image", encrypted = true, partMsg = 100),
            e("3", "archivo.png", "image", encrypted = true, partMsg = 400),
            e("1", "video1.mp4", "video", encrypted = true, partMsg = 200),
            e("4", "vide1.mkv", "video", encrypted = true, partMsg = 500)))
        assertEquals(listOf("portada", "archivo"), groups.map { it.title })
        assertEquals(listOf("video1.mp4", "video2.mp4"),
            groups[0].content.map { it.title })
        assertEquals(listOf("vide1.mkv"), groups[1].content.map { it.title })
    }

    @Test fun unSoloArchivoDirectoYVariosDetalle() {
        val uno = multimediaGroups(listOf(
            e("0", "portada.jpg", "image", 10), e("1", "pelicula.mp4", "video", 20)))
        assertEquals(1, uno[0].content.size)
        val varios = multimediaGroups(listOf(
            e("0", "portada.jpg", "image", 10), e("1", "a.mp4", "video", 20),
            e("2", "b.mp3", "audio", 30), e("3", "c.epub", "other", 40)))
        assertEquals(listOf("a.mp4", "b.mp3", "c.epub"),
            varios[0].content.map { it.title })
    }

    @Test fun imagenOtherPorNombreDelTrozoAbreGrupo() {
        val groups = multimediaGroups(listOf(
            e("0", "Portada", "other", 10, partMsg = 10, remoteName = "portada.jpg"),
            e("1", "video1.mp4", "video", 20)))
        assertEquals("Portada", groups[0].title)
        assertEquals(listOf("video1.mp4"), groups[0].content.map { it.title })
    }

    @Test fun numeroInicialSoloSiTodosLoLlevan() {
        val numerados = multimediaGroups(listOf(
            e("0", "000_Serie.jpg", "image"), e("3", "003_Tres.mp4", "video"),
            e("1", "001_Uno.mp4", "video"), e("2", "002_Dos.mkv", "video")))
        assertEquals(listOf("001_Uno.mp4", "002_Dos.mkv", "003_Tres.mp4"),
            numerados[0].content.map { it.title })
        // Mezclados manda el canal: el sin número no salta primero.
        val mezclados = multimediaGroups(listOf(
            e("0", "portada.jpg", "image", 10), e("1", "002_Dos.mp4", "video", 20),
            e("2", "extra.mp4", "video", 30)))
        assertEquals(listOf("002_Dos.mp4", "extra.mp4"),
            mezclados[0].content.map { it.title })
    }

    @Test fun sinImagenPreviaMandaGroupId() {
        val groups = multimediaGroups(listOf(
            e("1", "video1.mp4", "video", groupId = "g1", groupTitle = "portada"),
            e("2", "video2.mp4", "video", groupId = "g1", groupTitle = "portada"),
            e("3", "vide1.mkv", "video", groupId = "g2", groupTitle = "archivo")))
        assertEquals(listOf("portada", "archivo"), groups.map { it.title })
        assertEquals(2, groups[0].content.size)
    }
}
