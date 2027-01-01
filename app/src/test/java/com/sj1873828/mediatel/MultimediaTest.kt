package com.sj1873828.mediatel

import org.junit.Assert.assertEquals
import org.junit.Test

// Autor: Ángel
class MultimediaTest {
    private fun e(id: String, title: String, type: String, msg: Long = 0,
                  groupId: String? = null, groupTitle: String? = null,
                  encrypted: Boolean = false, partMsg: Long = 0,
                  remoteName: String? = null, mime: String? = null) = Entry(
        id = id, title = title, type = type, originalMessageId = msg,
        groupId = groupId, groupTitle = groupTitle, encrypted = encrypted,
        mimeType = mime,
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

    @Test fun ejemploDeAngelCifradoHeredado() {
        // Fichas reales cifradas/heredadas: imagen «other», sin
        // MIME, título con extensión y trozo opaco .bin. Antes
        // mandaba el trozo y se veían las cuatro sueltas.
        val bin = "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4.bin"
        val groups = multimediaGroups(listOf(
            e("v2", "video2.mp4", "other", 40, encrypted = true,
                partMsg = 40, remoteName = bin),
            e("i1", "portada.jpg", "other", 10, encrypted = true,
                partMsg = 10, remoteName = bin),
            e("v1", "video1.mp4", "other", 20, encrypted = true,
                partMsg = 20, remoteName = bin),
            e("i2", "archivo.png", "other", 30, encrypted = true,
                partMsg = 30, remoteName = bin)))
        assertEquals(listOf("portada", "archivo"), groups.map { it.title })
        assertEquals(listOf(listOf("video1.mp4"), listOf("video2.mp4")),
            groups.map { g -> g.content.map { it.title } })
    }

    @Test fun imagenConCincoVideos() {
        val entries = mutableListOf(e("i", "serie.jpg", "image", 1))
        for (n in 1..5) entries.add(
            e("v$n", "cap$n.mkv", "video", 1L + n))
        val groups = multimediaGroups(entries.reversed())
        assertEquals(1, groups.size)
        assertEquals("serie", groups[0].title)
        assertEquals((1..5).map { "cap$it.mkv" },
            groups[0].content.map { it.title })
    }

    @Test fun fotoSinExtensionYPortadaHeredadaSinSenal() {
        val foto = multimediaGroups(listOf(
            e("i", "Mi película", "other", 10, partMsg = 10,
                mime = "image/jpeg"),
            e("v", "pelicula.mp4", "video", 20)))
        assertEquals(1, foto.size)
        assertEquals(listOf("pelicula.mp4"),
            foto[0].content.map { it.title })
        val heredada = multimediaGroups(listOf(
            e("i", "Portada", "other", 10, groupId = "g1",
                groupTitle = "Portada", encrypted = true,
                partMsg = 10, remoteName = "aaaa.bin"),
            e("v", "video1.mp4", "video", 20, groupId = "g1",
                groupTitle = "Portada", encrypted = true),
            e("i2", "Otra", "other", 30, groupId = "g2",
                groupTitle = "Otra", encrypted = true,
                partMsg = 30, remoteName = "bbbb.bin"),
            e("v2", "video2.mp4", "video", 40, groupId = "g2",
                groupTitle = "Otra", encrypted = true)))
        assertEquals(listOf("Portada", "Otra"), heredada.map { it.title })
        assertEquals(listOf(listOf("video1.mp4"), listOf("video2.mp4")),
            heredada.map { g -> g.content.map { it.title } })
    }

    @Test fun duplicadosEIdsMezclados() {
        val groups = multimediaGroups(listOf(
            e("i1-vieja", "portada.jpg", "other", 10),
            e("v1", "video1.mp4", "video", 11L * 1048576),
            e("i1", "portada.jpg", "image", 10L * 1048576),
            e("i2", "archivo.png", "image", 12),
            e("v2", "video2.mp4", "video", 13L * 1048576)))
        assertEquals(listOf("portada", "archivo"), groups.map { it.title })
        assertEquals(listOf(listOf("video1.mp4"), listOf("video2.mp4")),
            groups.map { g -> g.content.map { it.title } })
    }

    @Test fun grupoNullNoColapsaYErrorSaltaAlSiguiente() {
        // JSON null leído como texto «null» en groupId/groupTitle
        // colapsaba todo en un grupo «null» sin mostrar más.
        val r = multimediaResult(listOf(
            e("i1", "portada.jpg", "image", 10, groupId = "null", groupTitle = "null"),
            e("v1", "video1.mp4", "video", 20, groupId = "null", groupTitle = "null"),
            e("bad", "null", "video", 25, groupId = "null", groupTitle = "null"),
            e("i2", "archivo.png", "image", 30, groupId = "null", groupTitle = "null"),
            e("v2", "video2.mp4", "video", 40, groupId = "null", groupTitle = "null",
                encrypted = true)))
        assertEquals(listOf("portada", "archivo"), r.groups.map { it.title })
        assertEquals(listOf(listOf("video1.mp4"), listOf("video2.mp4")),
            r.groups.map { g -> g.content.map { it.title } })
        assertEquals(1, r.errors.size)
    }

    @Test fun seriesNumeradasQueReinicianYSueltos() {
        val groups = multimediaGroups(listOf(
            e("a0", "000_SerieA.jpg", "image", 10),
            e("a1", "001_Uno.mp4", "video", 20),
            e("a2", "002_Dos.mp4", "video", 30),
            e("b0", "000_SerieB.jpg", "image", 40),
            e("b1", "001_Uno.mp4", "video", 50)))
        assertEquals(listOf("SerieA", "SerieB"), groups.map { it.title })
        assertEquals(listOf(2, 1), groups.map { it.content.size })
        // Sin cifrar, como wdmedia: el archivo antes de la
        // primera imagen no se muestra suelto en la galería.
        val sueltos = multimediaGroups(listOf(
            e("x", "suelto.mp4", "video", 5),
            e("i", "portada.jpg", "image", 10),
            e("v", "video1.mp4", "video", 20)))
        assertEquals(1, sueltos.size)
        assertEquals(listOf("video1.mp4"),
            sueltos[0].content.map { it.title })
        assertEquals("todos", normalizeTypeFilter("all"))
        assertEquals("multimedia", normalizeTypeFilter(" Multimedia "))
    }

    @Test fun reordenarCaratulasDiezYRebuild() {
        // 13 carátulas con su vídeo; el vídeo de la séptima se
        // mueve a mano a la segunda y la biblioteca se reconstruye.
        val entries = mutableListOf<Entry>()
        for (i in 0 until 13) {
            entries.add(e("p$i", "portada$i.jpg", "image", (i * 20 + 10).toLong()))
            entries.add(e("v$i", "video$i.mp4", "video", (i * 20 + 20).toLong()))
        }
        val target = entries.find { it.id == "v6" }!!
        val (candidates, anchor) = coverCandidates(entries, target)
        assertEquals(6, anchor)
        assertEquals(13, candidates.size)
        assertEquals("portada0", candidates.first().title)
        assertEquals("portada12", candidates.last().title)
        target.manualCoverId = "p1"; target.manualCoverTitle = "portada1.jpg"
        val result = rebuildMultimediaLibrary(entries)
        val groups = result.groups
        assertEquals(13, groups.size)
        assertEquals(listOf("video1.mp4", "video6.mp4"),
            groups[1].content.map { it.title })
        assertEquals(emptyList<String>(), groups[6].content.map { it.title })
        // Reconstruida en las fichas para el wdcat.
        assertEquals("portada-p1", target.groupId)
        assertEquals("portada1", target.groupTitle)
        // Los siguientes no se mueven con él.
        assertEquals(listOf("video7.mp4"), groups[7].content.map { it.title })
    }

    @Test fun velocidadesReproductor() {
        assertEquals(listOf(0.75f, 0.8f, 0.9f, 0.95f, 1f, 1.1f, 1.2f,
            1.3f, 1.4f, 1.5f, 1.6f, 1.7f, 1.8f, 1.9f, 2f), PLAYBACK_SPEEDS)
        assertEquals("1×", speedLabel(1f))
        assertEquals("0.75×", speedLabel(0.75f))
        assertEquals("1.5×", speedLabel(1.5f))
        assertEquals("2×", speedLabel(2f))
    }

    @Test fun cualquierFormatoDeImagenEsCaratula() {
        // JPG, PNG, WebP, GIF y cualquier otro formato de imagen
        // abre grupo como carátula principal en Multimedia.
        val formatos = listOf("jpg", "png", "webp", "gif", "avif",
            "heic", "bmp", "tiff", "svg", "jxl", "ico")
        val entries = mutableListOf<Entry>()
        formatos.forEachIndexed { i, ext ->
            entries.add(e("p$i", "portada.$ext", "other", (i * 20 + 10).toLong()))
            entries.add(e("v$i", "video$i.mp4", "video", (i * 20 + 20).toLong()))
        }
        val groups = multimediaGroups(entries)
        assertEquals(formatos.size, groups.size)
        groups.forEachIndexed { i, g ->
            assertEquals(listOf("video$i.mp4"), g.content.map { it.title }) }
    }

    @Test fun numeracionPublicacionMandaSoloCifrado() {
        // Numeración de cada mensaje enviado (14960_, 14961_…):
        // portada y archivo corresponden aunque el título sea la
        // descripción sin número, el número vaya en el nombre del
        // archivo y los trozos cifrados se hayan resubido al final
        // con message_id nuevos que ya no son su posición.
        val groups = multimediaGroups(listOf(
            e("v2", "14963_pelicula2.mp4", "video", 999999, encrypted = true,
                partMsg = 999999, remoteName = "bbbb.bin"),
            e("i1", "Película uno", "image", 888888, encrypted = true,
                partMsg = 888888, remoteName = "14960_photo.jpeg"),
            e("v1", "14961_pelicula1.mp4", "video", 777777, encrypted = true,
                partMsg = 777777, remoteName = "aaaa.bin"),
            e("i2", "14962_photo.jpeg", "image", 666666, encrypted = true,
                partMsg = 666666, remoteName = "14962_photo.jpeg")))
        assertEquals(listOf("Película uno", "photo"), groups.map { it.title })
        assertEquals(listOf(listOf("14961_pelicula1.mp4"),
            listOf("14963_pelicula2.mp4")),
            groups.map { g -> g.content.map { it.title } })
        assertEquals(14960, publicationNumber(groups[0].head))
    }

    @Test fun wdmediaMediaSinCifrarMandaOrdenDeEscaneo() {
        // Como wdmedia en «media»: no se ordena por el número
        // inicial; manda el orden de escaneo del canal
        // (message_id), cada imagen abre grupo y los siguientes
        // van dentro, aunque la numeración reinicie o vaya al
        // revés. El txt entre medias no desplaza la secuencia y
        // dos archivos con el mismo prefijo no se colapsan.
        val groups = multimediaGroups(listOf(
            e("v2", "14960_pelicula2.mp4", "video", 40),
            e("i1", "14962_photo.jpeg", "image", 10),
            e("t", "14961_indice.txt", "other", 25),
            e("v1", "14960_pelicula1.mp4", "video", 20),
            e("i2", "14961_photo.jpeg", "image", 30)))
        assertEquals(listOf("photo", "photo"), groups.map { it.title })
        assertEquals(listOf(listOf("14960_pelicula1.mp4"),
            listOf("14960_pelicula2.mp4")),
            groups.map { g -> g.content.map { it.title } })
        assertEquals("14962_photo.jpeg", groups[0].head.title)
        assertEquals("14961_photo.jpeg", groups[1].head.title)
    }

    @Test fun wdmediaNombreDeArchivoMandaSobreDescripcion() {
        // Título = descripción sin extensión, nombre real en el
        // trozo: la portada y el vídeo se reconocen por el nombre.
        val groups = multimediaGroups(listOf(
            e("i", "Mi película", "other", 10, partMsg = 10,
                remoteName = "14960_photo.jpeg"),
            e("v", "Descripción larga", "other", 20, partMsg = 20,
                remoteName = "14961_pelicula.mp4")))
        assertEquals(1, groups.size)
        assertEquals(listOf("Descripción larga"),
            groups[0].content.map { it.title })
        assertEquals("14960_photo.jpeg", plainFileName(groups[0].head))
    }
}
