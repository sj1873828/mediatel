package com.sj1873828.mediatel

// Autor: Ángel
// Agrupado Multimedia (misma regla en Android y Linux, probada
// con tests), como wdmedia (index.html de Ángel) en su modo
// «media» sin cifrar: NO se ordena por el número inicial del
// nombre; manda el orden en que se escanea la fuente (en
// Telegram, message_id ascendente), cada imagen abre su grupo
// y los archivos siguientes van dentro hasta la próxima
// imagen, y la galería enseña solo las imágenes (invertidas
// para recientes). En wdmedia el escaneo solo indexa imágenes
// o nombres con prefijo numérico y el agrupado sigue el orden
// del índice tal cual; aquí el índice es el canal. Lo cifrado
// conserva la numeración de publicación como posición, porque
// al reescribir el cifrado los trozos se resuben al final.
// Orden ascendente del canal por message_id (mensaje
// original o primer trozo, normalizando ids heredados de Linux
// a id TDLib), cada imagen abre grupo y es su portada, y todos
// los archivos no-imagen siguientes quedan dentro hasta la
// próxima imagen. La galería muestra SOLO portadas: imagen,
// vídeo, imagen, vídeo en «todos» son dos portadas en Multimedia,
// cada una con su vídeo dentro; imagen + cinco vídeos es una
// portada con los cinco. Con un solo archivo dentro se reproduce
// directo y con varios se abre el detalle del grupo. Archivos
// antes de la primera imagen quedan sueltos o en su grupo sin
// portada, sin colapsar el resto.
//
// Por qué fallaba en real aunque los tests pasaban: las fichas
// reales no siempre traen type «image». Una imagen cifrada o
// heredada puede venir como «other», sin MIME y con el trozo
// opaco «….bin» como remoteName; antes se miraba solo ese nombre
// y nunca el título («portada.jpg»), así que la imagen no abría
// grupo y la galería enseñaba imagen, vídeo, imagen, vídeo.
// Ahora se miran tipo, MIME y TODOS los nombres (título y trozos),
// y una portada heredada sin ninguna señal se reconoce porque
// su groupTitle es su propio título y los siguientes comparten
// su groupId. Además: el número inicial «NNN_» ya no ordena todo
// el canal (con series que reinician la numeración entrelazaba
// los grupos; solo ordena dentro del grupo y como último recurso
// sin message_id), y las fichas duplicadas del mismo mensaje
// (caché local antigua fusionada con el wdcat) se deduplican por
// mensaje al leer, sin exigir resincronizar.
// Cualquier formato de imagen puede ser la carátula principal
// de un canal Multimedia: JPG, PNG, WebP, GIF y el resto.
internal val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp",
    "heic", "heif", "avif", "tif", "tiff", "jfif", "svg", "svgz", "jxl",
    "ico", "cur", "pnm", "pbm", "pgm", "ppm", "pam", "qoi", "dds", "exr",
    "hdr", "jp2", "j2k", "jpx", "jpf", "ktx", "ktx2", "pvr", "astc", "tga",
    "icb", "vda", "vst", "pcx", "xbm", "xpm", "wmf", "emf", "psd", "dng",
    "cr2", "cr3", "nef", "arw", "orf", "rw2", "raf", "apng", "mng",
    "flif", "heics", "avci", "jpe", "pjpeg", "tgs", "dng", "kdc", "mrw",
    "pef", "srw", "x3f", "erf", "mos", "ii", "fff", "rwl", "gpr")
// Todo contenedor de vídeo que Telegram acepta/muestra (como
// vídeo, animación, nota de vídeo o documento): en Multimedia
// va dentro del grupo de la imagen anterior, que es su portada.
internal val VIDEO_EXTS = setOf("mp4", "m4v", "mkv", "webm", "mov", "avi",
    "ts", "m2ts", "mts", "mpg", "mpeg", "mpe", "wmv", "flv", "ogv", "ogm",
    "f4v", "vob", "asf", "rm", "rmvb", "divx", "3g2", "3gp", "3gpp", "qt",
    "mxf", "wtv", "m2v", "mp2", "mpv", "m4p", "m4s", "ogx", "xvid", "vp6",
    "flc", "fli", "gifv", "tod", "mod", "vro", "dvr-ms", "viv", "vivo",
    "f4p", "h264", "h265", "hevc", "av1", "ivf", "vp8", "vp9", "mk3d",
    "wm", "wmp", "wmx", "wvx", "ram", "ra", "rv", "sdp", "smv", "swf")
internal val AUDIO_EXTS = setOf("mp3", "flac", "ogg", "opus", "m4a", "aac",
    "wav", "oga", "mka", "wma", "aif", "aiff", "amr", "awb", "m4b")
internal fun nameExt(name: String?): String {
    // Espacios en blanco y mayúsculas no rompen la extensión:
    // «Portada . JPG », «foto.JPG» y «portada jpg» indexan igual.
    var n = (name ?: "").trim().lowercase()
        .substringBefore('?').substringBefore('#').trim()
    n = n.replace(Regex("\\.part\\d+$"), "").trim()
    val i = n.lastIndexOf('.')
    if (i > 0) return n.substring(i + 1).trim()
        .filter { it.isLetterOrDigit() }
    val last = n.substringAfterLast(' ').substringAfterLast('_')
        .filter { it.isLetterOrDigit() }
    return if (last in IMAGE_EXTS || last in VIDEO_EXTS ||
        last in AUDIO_EXTS) last else ""
}
internal fun entryNames(e: Entry): List<String> =
    (listOf(e.title) + e.parts.mapNotNull { it.remoteName })
        .filter { it.isNotEmpty() }
internal fun episodeNumber(title: String): Int =
    Regex("^(\\d+)_").find(title)?.groupValues?.get(1)?.toIntOrNull() ?: 0
internal fun cleanEpisodeTitle(title: String): String =
    title.replace(Regex("^\\d+_"), "").replace(Regex("\\.[^/.]+$"), "")
internal fun isCoverImage(e: Entry): Boolean {
    // Un vídeo de Telegram con previsualización parece una
    // imagen en el timeline, pero es un archivo de vídeo: nunca
    // abre grupo ni es portada, va dentro de la portada anterior.
    // Antes una ficha así rompía toda la galería a partir de ahí.
    val t = e.type.trim().lowercase()
    if (t == "video" || t == "audio") return false
    val mime = (e.mimeType ?: "").trim().lowercase()
    if (mime.startsWith("video/") || mime.startsWith("audio/")) return false
    if (entryNames(e).any { nameExt(it) in VIDEO_EXTS || nameExt(it) in AUDIO_EXTS })
        return false
    // La extensión/tipo/MIME de imagen manda aunque la ficha
    // heredada traiga duración o streaming (GIF, foto cifrada):
    // eso rompía la portada y aglutinaba todo lo siguiente.
    if (t in setOf("image", "photo", "imagen", "picture")) return true
    if (mime.startsWith("image/")) return true
    if (entryNames(e).any { nameExt(it) in IMAGE_EXTS }) return true
    if (e.durationSec > 0 || e.streaming) return false
    // Título y trozos: el trozo cifrado es «….bin» y no dice
    // nada; el título «portada.jpg» sí. Antes mandaba el trozo y
    // la imagen heredada no abría grupo.
    return entryNames(e).any { nameExt(it) in IMAGE_EXTS }
}
// Portada heredada sin señal de imagen (type «other», título sin
// extensión, trozo .bin): al sincronizar/subir se guardó con
// groupTitle = su propio título y los archivos de su grupo
// comparten su groupId. Un vídeo no cumple esto (type, MIME,
// extensión, duración o streaming lo delatan).
internal fun isStoredHead(e: Entry, groupCounts: Map<String, Int>): Boolean {
    val gid = e.groupId ?: return false
    val gtitle = e.groupTitle ?: return false
    if ((groupCounts[gid] ?: 0) < 2) return false
    val t = e.type.trim().lowercase()
    if (t == "video" || t == "audio") return false
    val mime = (e.mimeType ?: "").trim().lowercase()
    if (mime.startsWith("video/") || mime.startsWith("audio/")) return false
    if (e.durationSec > 0 || e.streaming) return false
    if (entryNames(e).any { nameExt(it) in VIDEO_EXTS || nameExt(it) in AUDIO_EXTS })
        return false
    val own = cleanEpisodeTitle(e.title).trim().lowercase()
    return own.isNotEmpty() &&
        own == cleanEpisodeTitle(gtitle).trim().lowercase()
}
// Posición real en el canal: el mensaje más antiguo de la ficha
// (original o trozos), normalizado a id TDLib para que fichas
// heredadas de Linux (id de servidor) no se entrelacen con las
// de Android/ytdltel (id << 20).
// Número de publicación de Telegram delante del nombre
// (14960_photo.jpeg, 14961_...mp4): es la numeración de cada
// mensaje enviado y hace que la portada y sus archivos
// correspondan en Multimedia. Se busca en TODOS los nombres
// (título y trozos), cifrado o sin cifrar: el título puede ser
// la descripción sin número y el nombre del archivo llevarlo, y
// al reescribir el cifrado los trozos se resuben al final del
// canal con mensajes nuevos, así que el message_id ya no es la
// posición original y solo esta numeración la conserva.
internal fun publicationNumber(e: Entry): Int =
    entryNames(e).map { episodeNumber(it.trim()) }
        .filter { it >= 1000 }.minOrNull() ?: 0
internal fun channelOrderKey(e: Entry): Long {
    val ids = (listOf(e.originalMessageId) + e.parts.map { it.messageId })
        .map { MsgId.td(it) }.filter { it != 0L }
    val pub = publicationNumber(e)
    // Sin cifrar, como wdmedia en «media»: manda el orden de
    // escaneo del canal (message_id), nunca el número inicial
    // del nombre, que puede reiniciar o no seguir al canal y
    // entrelazaba portadas con archivos de otra. El número solo
    // es posición si no hay mensaje, y en lo cifrado, cuyos
    // trozos resubidos ya no están en su sitio original.
    if (!e.encrypted && ids.isNotEmpty()) return ids.min()
    if (pub >= 1000) return pub.toLong() shl 20
    return ids.minOrNull() ?: Long.MAX_VALUE
}
// Nombre de archivo real de una ficha sin cifrar, como el que
// wdmedia lee del índice: el del trozo/mensaje, no la
// descripción (caption), que puede no llevar extensión ni
// número y rompía tipo y agrupado.
internal fun plainFileName(e: Entry): String? =
    e.parts.mapNotNull { it.remoteName }.firstOrNull {
        it.isNotBlank() && !it.lowercase().endsWith(".bin") &&
            !Regex(".*\\.part\\d+$").matches(it.lowercase())
    } ?: e.title.takeIf { it.isNotBlank() }
// En el agrupado wdmedia solo cuentan imagen (portada) y
// vídeo/audio (contenido); el resto del índice (txt, json,
// subtítulos, nfo…) no abre grupo ni entra en ninguno. Aquí se
// conserva además cualquier archivo legible dentro de la
// portada (ebook, pdf…), como pidió Ángel antes.
internal val WDMEDIA_IGNORE_EXTS = setOf("txt", "json", "bin", "srt",
    "ass", "ssa", "vtt", "nfo", "xml", "html", "htm", "md", "log",
    "ini", "cfg", "tmp", "part")
internal fun isWdmediaIgnored(e: Entry): Boolean {
    if (e.encrypted || isCoverImage(e)) return false
    val exts = entryNames(e).map { nameExt(it) }.filter { it.isNotEmpty() }
    return exts.isNotEmpty() && exts.all { it in WDMEDIA_IGNORE_EXTS }
}
private fun entryScore(e: Entry): Int =
    (if (e.coverSmall != null) 2 else 0) +
    (if (e.coverNormal != null) 2 else 0) +
    (if (e.groupId != null) 1 else 0) +
    (if (e.type.trim().lowercase() in
        setOf("image", "photo", "video", "audio")) 1 else 0)
internal fun absorbEntry(dst: Entry, src: Entry): Entry {
    // La numeración de publicación no se pierde al fusionar: si
    // la ficha que manda no la lleva en el título y la otra sí,
    // se le pone delante para que el orden Multimedia se conserve
    // en el wdcat que se republica.
    val pub = publicationNumber(src)
    if (pub >= 1000 && publicationNumber(dst) < 1000)
        dst.title = "${pub}_" + dst.title
    if (dst.coverSmall == null) dst.coverSmall = src.coverSmall
    if (dst.coverNormal == null) dst.coverNormal = src.coverNormal
    if (dst.manualCoverId == null) {
        dst.manualCoverId = src.manualCoverId
        dst.manualCoverTitle = src.manualCoverTitle }
    if (src.favorite) dst.favorite = true
    if (src.lastPlayedAt > dst.lastPlayedAt) {
        dst.lastPlayedAt = src.lastPlayedAt; dst.positionSec = src.positionSec
    } else if (dst.lastPlayedAt.isEmpty() && src.positionSec > dst.positionSec)
        dst.positionSec = src.positionSec
    return dst
}
// Una ficha por mensaje: la caché local antigua y el wdcat
// pueden traer el mismo archivo con ids de ficha distintos y la
// galería lo enseñaba dos veces, rompiendo la secuencia
// imagen/vídeo. Manda la ficha más completa y se le conservan
// portadas, favorito y posición de la otra.
internal fun dedupeEntries(entries: List<Entry>): List<Entry> {
    // Una ficha por mensaje: se deduplica por mensajes que se
    // solapan (original o trozos, normalizados) o por id de
    // ficha, nunca por el número inicial del nombre: dos
    // archivos distintos con el mismo prefijo numérico son dos
    // fichas, y colapsarlos borraba portadas o vídeos.
    val out = mutableListOf<Entry>()
    val byMsg = HashMap<Long, Int>(); val byId = HashMap<String, Int>()
    fun msgIds(e: Entry) = (listOf(e.originalMessageId) +
        e.parts.map { it.messageId }).map { MsgId.td(it) }
        .filter { it != 0L }.distinct()
    for (e in entries) {
        var index = msgIds(e).firstNotNullOfOrNull { byMsg[it] }
        if (index == null && e.id.isNotEmpty()) index = byId[e.id]
        if (index == null) {
            index = out.size; out.add(e)
        } else if (entryScore(e) > entryScore(out[index])) {
            absorbEntry(e, out[index]); out[index] = e
        } else absorbEntry(out[index], e)
        for (id in msgIds(out[index])) byMsg[id] = index
        if (out[index].id.isNotEmpty()) byId[out[index].id] = index
        if (e.id.isNotEmpty()) byId[e.id] = index
    }
    return out
}
internal fun seriesOrder(entries: List<Entry>): List<Entry> {
    val list = dedupeEntries(entries)
    val indexed = list.withIndex().toList()
    if (list.any { channelOrderKey(it) != Long.MAX_VALUE }) {
        // Manda el canal, nunca el número inicial: dos series con
        // 000_/001_… se entrelazaban si ordenaba el número.
        return indexed.sortedWith(compareBy(
            { channelOrderKey(it.value) }, { it.value.uploadedAt },
            { it.index })).map { it.value }
    }
    if (list.size > 1 && list.all { it.uploadedAt.isNotEmpty() } &&
        list.map { it.uploadedAt }.toSet().size > 1)
        return indexed.sortedWith(compareBy(
            { it.value.uploadedAt }, { it.index })).map { it.value }
    if (list.size > 1 && list.all { Regex("^\\d+_").containsMatchIn(it.title) })
        return indexed.sortedWith(compareBy(
            { episodeNumber(it.value.title) }, { it.index })).map { it.value }
    return list
}
internal fun sortEpisodes(content: List<Entry>): List<Entry> =
    // Solo manda el número de episodio si TODOS lo llevan y es
    // número de episodio (< 1000); mezclados, o con numeración
    // de publicación de Telegram, manda el orden del canal
    // (antes un archivo sin número, o con número de episodio
    // pequeño junto a publicaciones 14961_, saltaba al principio
    // del grupo aunque en el canal fuera el último).
    if (content.size > 1 && content.all {
            Regex("^\\d+_").containsMatchIn(it.title) &&
                episodeNumber(it.title) in 1 until 1000 })
        content.withIndex()
            .sortedWith(compareBy({ episodeNumber(it.value.title) }, { it.index }))
            .map { it.value }
    else content
internal fun cleanGroupValue(v: String?): String? =
    v?.trim()?.takeIf { it.isNotEmpty() && it.lowercase() != "null" }
internal fun entryError(e: Entry): String? = when {
    e.id.isBlank() || e.id.lowercase() == "null" ->
        "Archivo sin identificador válido (mensaje ${e.originalMessageId})"
    cleanGroupValue(e.title) == null ->
        "Archivo sin título válido (mensaje ${e.originalMessageId})"
    else -> null
}
internal data class MultimediaResult(val groups: List<MultimediaGroup>,
                                     val errors: List<String>)
internal data class MultimediaGroup(val key: String, val head: Entry, val title: String,
                                    val members: List<Entry>, val content: List<Entry>,
                                    val headIsCover: Boolean = false)
internal fun multimediaGroups(entries: List<Entry>): List<MultimediaGroup> =
    multimediaResult(entries).groups
internal fun multimediaResult(entries: List<Entry>): MultimediaResult {
    // Un archivo/grupo con error no bloquea el resto: se salta,
    // se sigue con la siguiente imagen y sus multimedia, y los
    // errores se enseñan al final de la galería. Igual cifrado
    // y sin cifrar.
    val errors = mutableListOf<String>()
    val valid = mutableListOf<Entry>()
    for (e in entries) {
        e.groupId = cleanGroupValue(e.groupId)
        e.groupTitle = cleanGroupValue(e.groupTitle)
        e.manualCoverId = cleanGroupValue(e.manualCoverId)
        e.manualCoverTitle = cleanGroupValue(e.manualCoverTitle)
        val err = try { entryError(e) } catch (x: Exception) {
            "Archivo no válido: ${x.message}" }
        if (err == null) valid.add(e) else errors.add(err)
    }
    val list = seriesOrder(valid)
    val groupCounts = HashMap<String, Int>()
    for (e in list) e.groupId?.let { groupCounts[it] = (groupCounts[it] ?: 0) + 1 }
    // Carátulas conocidas antes de agrupar: un archivo movido a
    // mano puede ir a una carátula anterior o posterior a su
    // sitio en el canal.
    val coverHeads = list.filter { isCoverImage(it) || isStoredHead(it, groupCounts) }
        .associateBy { it.id }
    val groups = LinkedHashMap<String, MutableList<Entry>>()
    val heads = HashMap<String, Entry>(); val headCover = HashMap<String, Boolean>()
    var current: String? = null; var currentIsCover = false
    fun groupFor(key: String, head: Entry, isCover: Boolean): String {
        if (key !in groups) {
            groups[key] = mutableListOf(); heads[key] = head; headCover[key] = isCover
        }
        return key
    }
    for (e in list) {
        when {
            // Como wdmedia: lo que no es imagen ni contenido no
            // entra en ningún grupo ni desplaza la secuencia.
            isWdmediaIgnored(e) -> { }
            // Cada imagen abre SU grupo, siempre, aunque comparta
            // el groupId guardado con la anterior (colapso antiguo).
            isCoverImage(e) || isStoredHead(e, groupCounts) -> {
                current = groupFor("portada-" + e.id, e, true)
                currentIsCover = true
                groups[current!!]!!.add(e) }
            // «Reordenar carátulas»: la carátula elegida a mano
            // manda sobre la secuencia. No cambia el grupo en
            // curso: los archivos siguientes siguen con la
            // carátula que les toca por orden del canal.
            e.manualCoverId != null && coverHeads.containsKey(e.manualCoverId) -> {
                val head = coverHeads[e.manualCoverId]!!
                groups[groupFor("portada-" + head.id, head, true)]!!.add(e) }
            current != null && currentIsCover -> {
                if (e.manualCoverId != null) errors.add(
                    "«${e.title}»: la carátula elegida a mano ya no está " +
                    "en el canal; queda en la que le toca por orden")
                groups[current!!]!!.add(e) }
            e.groupId != null -> {
                // Sin imagen previa (portada consumida al
                // sincronizar en versiones antiguas): manda el
                // groupId guardado.
                current = groupFor(e.groupId!!, e, false)
                currentIsCover = false
                groups[current!!]!!.add(e) }
            current != null -> groups[current!!]!!.add(e)
            // Antes de la primera imagen, sin cifrar como
            // wdmedia: no se muestra suelto en la galería (queda
            // en el catálogo); al llegar su portada en una tanda
            // anterior y reagrupar, entra en su grupo. Lo cifrado
            // suelto se conserva visible, sin colapsar el resto.
            !e.encrypted -> { }
            else -> groups[groupFor("solo-" + e.id, e, false)]!!.add(e)
        }
    }
    // Orden de la galería: el de aparición al escanear, como
    // wdmedia (sus imágenes salen en orden del índice y la
    // galería las invierte para recientes). Reordenar aquí por
    // número o fecha volvía a entrelazar las portadas.
    val orderedGroups = groups.entries.toList()
    val groupsList = orderedGroups.map { (key, members) ->
        val head = heads[key] ?: members.first()
        val isCover = headCover[key] ?: false
        val rawTitle = cleanGroupValue(
            if (isCover) head.title
            else head.groupTitle ?: members.firstOrNull()?.groupTitle ?: head.title)
            ?: members.firstOrNull { cleanGroupValue(it.title) != null }?.title
            ?: "Sin título"
        MultimediaGroup(key, head,
            cleanEpisodeTitle(rawTitle).ifEmpty { rawTitle },
            members,
            // Contenido en orden de escaneo, como wdmedia; el
            // número de episodio solo ordena lo cifrado, donde
            // los trozos resubidos pierden su sitio.
            members.filter {
                !(it === head && isCover) && !isCoverImage(it) }
                .let { if (it.all { m -> m.encrypted }) sortEpisodes(it) else it },
            isCover)
    }
    return MultimediaResult(groupsList, errors)
}
// «Reordenar carátulas»: diez carátulas a la izquierda y diez
// a la derecha de la que hoy contiene el archivo (o de la más
// cercana por orden del canal si está suelto), para elegir a qué
// carátula va. Devuelve las candidatas y el índice global de la
// carátula de referencia dentro de todas.
internal fun coverCandidates(entries: List<Entry>, entry: Entry,
                             radius: Int = 10): Pair<List<MultimediaGroup>, Int> {
    val covers = multimediaGroups(entries).filter { it.headIsCover }
    if (covers.isEmpty()) return emptyList<MultimediaGroup>() to -1
    var anchor = covers.indexOfFirst { g -> g.members.any { it.id == entry.id } }
    if (anchor < 0) {
        val key = channelOrderKey(entry)
        anchor = covers.indexOfLast { channelOrderKey(it.head) <= key }
        if (anchor < 0) anchor = 0
    }
    val from = maxOf(0, anchor - radius)
    val to = minOf(covers.size, anchor + radius + 1)
    return covers.subList(from, to) to anchor
}
// Reconstruye toda la biblioteca Multimedia en las fichas: cada
// archivo queda con el groupId/groupTitle de su carátula (la
// elegida a mano si la hay) y hereda su portada si le falta. Al
// publicar el wdcat después, la biblioteca queda reconstruida
// igual en todos los dispositivos.
internal fun rebuildMultimediaLibrary(entries: List<Entry>): MultimediaResult {
    val result = multimediaResult(entries)
    // Lo que no entra en ningún grupo (antes de la primera
    // portada, txt y demás) no conserva un grupo viejo erróneo
    // en el wdcat reescrito.
    for (e in entries) { e.groupId = null; e.groupTitle = null }
    for (g in result.groups) for (e in g.members) {
        e.groupId = g.key; e.groupTitle = g.title
        if (g.headIsCover && e !== g.head) {
            if (e.coverSmall == null) e.coverSmall = g.head.coverSmall
            if (e.coverNormal == null) e.coverNormal = g.head.coverNormal
        }
    }
    return result
}
// Velocidades del reproductor: más despacio y más rápido.
internal val PLAYBACK_SPEEDS = listOf(0.75f, 0.8f, 0.9f, 0.95f, 1f,
    1.1f, 1.2f, 1.3f, 1.4f, 1.5f, 1.6f, 1.7f, 1.8f, 1.9f, 2f)
internal fun speedLabel(speed: Float): String =
    if (speed == speed.toInt().toFloat()) "${speed.toInt()}×"
    else ("%.2f".format(speed).trimEnd('0').trimEnd('.', ',')) + "×"
// Tipo de canal normalizado: Linux guarda «all» y Android
// «todos» para lo mismo; una copia importada del otro lado no
// debe dejar el canal sin tipo o con un filtro imposible.
internal fun normalizeTypeFilter(t: String?): String {
    val v = (t ?: "").trim().lowercase()
    if (v in setOf("all", "todos", "todo")) return "todos"
    return if (v in setOf("video", "image", "audio", "other", "multimedia", "telegram"))
        v else "video"
}
internal data class GroupSections(val ordered: List<Entry>, val continuar: List<Entry>,
    val pendientes: List<Entry>, val vistos: List<Entry>) {
    val total get() = ordered.size
    val vistosCount get() = vistos.size
    val pendientesCount get() = ordered.size - vistos.size
    val focus get() = continuar.firstOrNull() ?: pendientes.firstOrNull() ?: vistos.firstOrNull()
}
internal fun groupSections(content: List<Entry>): GroupSections {
    val ordered = sortEpisodes(content)
    var lastIndex = -1; var best = ""
    ordered.forEachIndexed { i, e ->
        if (e.lastPlayedAt.isNotEmpty() && e.lastPlayedAt > best) { best = e.lastPlayedAt; lastIndex = i } }
    if (lastIndex < 0) ordered.forEachIndexed { i, e -> if (e.positionSec > 0) lastIndex = i }
    return GroupSections(ordered,
        if (lastIndex >= 0) listOf(ordered[lastIndex]) else emptyList(),
        if (lastIndex >= 0) ordered.drop(lastIndex + 1) else ordered,
        if (lastIndex > 0) ordered.take(lastIndex) else emptyList())
}
