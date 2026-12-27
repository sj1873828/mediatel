package com.sj1873828.mediatel

// Autor: Ángel
// Agrupado Multimedia (misma regla en Android y Linux, probada
// con tests): orden ascendente del canal (número inicial «NNN_»
// si TODAS las fichas lo llevan; si no, message_id: el mensaje
// original y, en fichas cifradas sin él, el primer trozo), cada
// imagen abre colección y es su portada, y todos los archivos
// no-imagen siguientes quedan dentro hasta la próxima imagen.
// La galería muestra las portadas en orden descendente y el
// interior en ascendente; un solo archivo dentro se reproduce
// directo y varios abren el detalle. Sin imagen previa (portada
// tragada al sincronizar en versiones antiguas) manda el groupId
// guardado, como antes.
internal fun episodeNumber(title: String): Int =
    Regex("^(\\d+)_").find(title)?.groupValues?.get(1)?.toIntOrNull() ?: 0
internal fun cleanEpisodeTitle(title: String): String =
    title.replace(Regex("^\\d+_"), "").replace(Regex("\\.[^/.]+$"), "")
internal fun isCoverImage(e: Entry): Boolean {
    if (e.type == "image") return true
    if (e.type in listOf("video", "audio")) return false
    // Sin cifrar, la ficha puede venir como «other» con el título
    // sin extensión: se deduce del MIME y del nombre real del
    // archivo en el trozo, igual que effectiveType.
    if (e.mimeType?.startsWith("image/") == true) return true
    val name = e.parts.firstOrNull()?.remoteName ?: e.title
    return name.substringAfterLast('.', "").lowercase() in
        setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
}
// Posición real en el canal: mensaje original; en fichas
// cifradas de wdcat que no lo traen, el trozo más antiguo.
internal fun channelOrderKey(e: Entry): Long {
    if (e.originalMessageId != 0L) return e.originalMessageId
    return e.parts.map { it.messageId }.filter { it != 0L }
        .minOrNull() ?: Long.MAX_VALUE
}
internal fun sortEpisodes(content: List<Entry>): List<Entry> =
    // Solo manda el número si TODOS lo llevan; mezclados, el
    // orden del canal (antes un archivo sin número saltaba al
    // principio del grupo aunque en el canal fuera el último).
    if (content.size > 1 && content.all { Regex("^\\d+_").containsMatchIn(it.title) })
        content.withIndex()
            .sortedWith(compareBy({ episodeNumber(it.value.title) }, { it.index }))
            .map { it.value }
    else content
internal data class MultimediaGroup(val key: String, val head: Entry, val title: String,
                                    val members: List<Entry>, val content: List<Entry>)
internal fun multimediaGroups(entries: List<Entry>): List<MultimediaGroup> {
    var list = entries
    if (list.size > 1 && list.all { Regex("^\\d+_").containsMatchIn(it.title) })
        list = list.withIndex()
            .sortedWith(compareBy({ episodeNumber(it.value.title) }, { it.index }))
            .map { it.value }
    else if (list.any { channelOrderKey(it) != Long.MAX_VALUE })
        list = list.withIndex().sortedWith(compareBy(
            { channelOrderKey(it.value) }, { it.index })).map { it.value }
    val groups = LinkedHashMap<String, MutableList<Entry>>()
    var current: String? = null; var currentIsImage = false
    for (e in list) {
        when {
            // Cada imagen abre SU grupo, siempre: en canales sin
            // cifrar las fichas podían compartir el mismo groupId
            // guardado y todo colapsaba en la primera portada.
            isCoverImage(e) -> { current = "portada-" + e.id; currentIsImage = true
                groups.getOrPut(current!!) { mutableListOf() }.add(e) }
            current != null && currentIsImage ->
                groups.getOrPut(current!!) { mutableListOf() }.add(e)
            e.groupId != null -> { current = e.groupId; currentIsImage = false
                groups.getOrPut(current!!) { mutableListOf() }.add(e) }
            current != null -> groups.getOrPut(current!!) { mutableListOf() }.add(e)
            else -> groups.getOrPut("solo-" + e.id) { mutableListOf() }.add(e)
        }
    }
    return groups.map { (key, members) ->
        val head = members.firstOrNull { isCoverImage(it) } ?: members.first()
        val rawTitle = if (isCoverImage(head)) head.title
            else head.groupTitle ?: members.first().groupTitle ?: head.title
        MultimediaGroup(key, head, cleanEpisodeTitle(rawTitle).ifEmpty { rawTitle },
            members, sortEpisodes(members.filter { !isCoverImage(it) }))
    }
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
