package com.sj1873828.mediatel

import android.app.Application
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.widget.Toast
import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowManager
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

// mediatel — Autor: Ángel
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
    }
}

private val Bg = Color(0xFF0B1220); private val Card = Color(0xFF16233C); private val Accent = Color(0xFF1E88E5)
private val OnBg = Color(0xFFF2F6FF); private val Muted = Color(0xFF9FB3CC)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Arranque nuevo de la interfaz: ningún reproductor
        // externo está leyendo ya del servidor local; se para el
        // servicio en primer plano que pudiera quedar de antes.
        ExternalPlaybackService.stop(this)
        ExternalPlayer.stopServer()
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Bg, surface = Card, onBackground = OnBg, onSurface = OnBg)) { Root() } }
    }
}

// Archivo guardado en caché para escuchar/ver sin conexión.
private fun offlineFile(ctx: android.content.Context, e: Entry): File =
    File(File(ctx.cacheDir, "offline").apply { mkdirs() },
        e.id + "_" + e.title.replace(Regex("[/\\\\]"), "_"))
private fun toast(ctx: android.content.Context, s: String) { Toast.makeText(ctx, s, Toast.LENGTH_LONG).show() }
private fun fmtDur(sec: Long): String = if (sec <= 0) "" else "%d:%02d".format(sec / 60, sec % 60)
private fun fmtSize(b: Long): String = when { b >= 1_000_000_000 -> "%.1f GB".format(b / 1e9); b >= 1_000_000 -> "%.1f MB".format(b / 1e6); b >= 1000 -> "%.0f KB".format(b / 1e3); else -> "$b B" }
private fun typeLabel(t: String) = when (t) { "video" -> "Vídeos"; "image" -> "Imágenes"; "audio" -> "Audios"; "other" -> "Archivos"; "multimedia" -> "Multimedia"; "telegram" -> "Telegram"; else -> "Todo" }
private fun typeIcon(t: String) = when (t) { "video" -> "▶"; "image" -> "🖼"; "audio" -> "♪"; else -> "🗎" }
private fun effectiveType(e: Entry): String {
    // Tipo efectivo: una ficha heredada «other» con título
    // .mp4/.jpg y trozo opaco .bin es vídeo/imagen aunque su
    // type guardado no lo diga (misma detección que Multimedia).
    val t = e.type.trim().lowercase()
    if (t == "video" || t == "audio") return t
    val mime = (e.mimeType ?: "").trim().lowercase()
    if (mime.startsWith("video/")) return "video"
    if (entryNames(e).any { nameExt(it) in VIDEO_EXTS }) return "video"
    if (isCoverImage(e)) return "image"
    if (mime.startsWith("audio/")) return "audio"
    val exts = entryNames(e).map { nameExt(it) }
    if (exts.any { it in VIDEO_EXTS }) return "video"
    if (exts.any { it in AUDIO_EXTS }) return "audio"
    return if (e.streaming) "video" else "other"
}


@Composable
private fun Pill(text: String, selected: Boolean = false, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.clip(RoundedCornerShape(50)).background(if (selected || focused) Accent else Card)
        .border(if (focused) 3.dp else 1.dp, if (focused) Color.White else Muted, RoundedCornerShape(50))
        .onFocusChanged { focused = it.isFocused }.focusable().clickable { onClick() }
        .padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(text, color = Color.White, fontSize = 15.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
    }
}

// Icono redondo de la barra superior (favoritos, ordenar, lupa, ⋮).
@Composable
private fun TopIcon(glyph: String, label: String, selected: Boolean = false, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(50))
        .background(if (selected || focused) Accent else Color.Transparent)
        .border(if (focused) 3.dp else 0.dp, Color.White, RoundedCornerShape(50))
        .onFocusChanged { focused = it.isFocused }.focusable().clickable { onClick() },
        contentAlignment = Alignment.Center) {
        Text(glyph, color = if (selected) Color(0xFFFFD54F) else Color.White, fontSize = 24.sp)
    }
}

// Portada tolerante: acepta coverSmall o coverNormal (antes la
// galería solo miraba coverSmall y quedaba en blanco si la ficha
// solo traía la normal), base64 con saltos de línea o prefijo data:.
@Composable
private fun Cover(e: Entry?, title: String, modifier: Modifier, preferNormal: Boolean = false) {
    val b64 = if (preferNormal) e?.coverNormal ?: e?.coverSmall else e?.coverSmall ?: e?.coverNormal
    CoverB64(b64, title, e?.let { effectiveType(it) } ?: "video", modifier)
}
// Caché de miniaturas (canales grandes): cada portada se
// decodifica una sola vez, fuera del hilo principal y muestreada
// al tamaño que se pinta; al desplazar la galería se reutiliza el
// bitmap en vez de decodificar el base64 en cada recomposición,
// que era lo que saturaba la interfaz con muchos archivos.
private val coverCache = android.util.LruCache<String, android.graphics.Bitmap>(96)
private fun decodeCover(b64: String, maxPx: Int): android.graphics.Bitmap? = try {
    val clean = b64.substringAfter("base64,", b64).replace(Regex("\\s"), "")
    val bytes = Base64.decode(clean, Base64.DEFAULT)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= maxPx && bounds.outHeight / (sample * 2) >= maxPx) sample *= 2
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample })
} catch (ex: Exception) { null }

@Composable
private fun CoverB64(b64: String?, title: String, type: String, modifier: Modifier) {
    val key = if (b64.isNullOrEmpty()) null else b64.length.toString() + ":" + b64.hashCode()
    var bmp by remember(key) { mutableStateOf(key?.let { coverCache.get(it) }) }
    LaunchedEffect(key) {
        if (key != null && bmp == null && !b64.isNullOrEmpty()) {
            val decoded = withContext(Dispatchers.Default) { decodeCover(b64, 720) }
            if (decoded != null) { coverCache.put(key, decoded); bmp = decoded }
        }
    }
    if (bmp != null) Image(bmp!!.asImageBitmap(), title, modifier, contentScale = ContentScale.Crop)
    else Box(modifier.background(Color(0xFF1D3557)), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(typeIcon(type), color = Color.White, fontSize = 40.sp)
            Text(title.take(2).uppercase(), color = Muted, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun Root() {
    val ctx = LocalContext.current
    var screen by remember { mutableStateOf("home") }
    var channel by remember { mutableStateOf<Channel?>(null) }
    var channels by remember { mutableStateOf(Store.channels(ctx)) }
    var unlocked by remember { mutableStateOf(setOf<Long>()) }
    var device by remember { mutableStateOf(Store.get(ctx, "device_type")) }
    val tv = device == "tv" || device == "firetv"
    val firstStorageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()) { }
    LaunchedEffect(Unit) {
        // Al abrir por primera vez se pide permiso de
        // almacenamiento interno, para guardar exportaciones y
        // descargas sin problemas.
        if (!Store.getBool(ctx, "storage_asked", false)) {
            Store.putBool(ctx, "storage_asked", true)
            try { firstStorageLauncher.launch(arrayOf(
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
                android.Manifest.permission.READ_EXTERNAL_STORAGE)) }
            catch (e: Exception) { }
        }
        if (Store.secret(ctx, "api_id").isNotEmpty()) withContext(Dispatchers.IO) {
            Td.start(ctx); Td.pruneCache(ctx) } }
    var crashText by remember { mutableStateOf(CrashLog.last(ctx)) }
    if (crashText != null) AlertDialog(
        onDismissRequest = { crashText = null },
        title = { Text("La app se cerró la última vez") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(crashText!!.take(4000), fontSize = 13.sp, color = Muted)
            Spacer(Modifier.height(14.dp))
            // Copiar el error completo para pegárselo a Clara.
            Pill("📋 Copiar en el portapapeles") {
                val cm = ctx.getSystemService(
                    android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText(
                    "Error de mediatel", crashText!!))
                toast(ctx, "Error copiado: pégaselo a Clara")
            } } },
        confirmButton = { TextButton(onClick = {
            CrashLog.clear(ctx); crashText = null }) { Text("Borrar y seguir") } },
        dismissButton = { TextButton(onClick = { crashText = null }) {
            Text("Seguir") } })
    Surface(Modifier.fillMaxSize(), color = Bg) {
        when {
            device.isEmpty() -> DevicePicker { device = it; Store.put(ctx, "device_type", it) }
            screen == "settings" -> SettingsScreen(tv, onBack = { screen = "home"; channels = Store.channels(ctx); device = Store.get(ctx, "device_type") })
            screen == "channel" && channel != null -> ChannelScreen(channel!!, tv, device == "firetv", onBack = { screen = "home"; channels = Store.channels(ctx) })
            else -> HomeScreen(channels.filter { it.visible }, tv, unlocked,
                hiddenCount = channels.count { !it.visible }, onUnlock = { unlocked = unlocked + it }, onChannel = { channel = it; screen = "channel" }, onSettings = { screen = "settings" })
        }
    }
}

@Composable
private fun DevicePicker(onPick: (String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("mediatel", fontSize = 40.sp, fontWeight = FontWeight.Bold, color = OnBg)
        Spacer(Modifier.height(10.dp))
        Text("¿En qué dispositivo estás?", fontSize = 20.sp, color = Muted)
        Spacer(Modifier.height(26.dp))
        Pill("Android móvil") { onPick("movil") }; Spacer(Modifier.height(14.dp))
        Pill("Android TV") { onPick("tv") }; Spacer(Modifier.height(14.dp))
        Pill("Fire TV") { onPick("firetv") }
        Spacer(Modifier.height(20.dp))
        Text("Podrás cambiarlo en Ajustes. Autor: Ángel", color = Muted)
    }
}

// Inicio estilo wdmedia: barra superior limpia y rejilla de
// carteles grandes; cada cartel es un canal guardado en Ajustes.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeScreen(channels: List<Channel>, tv: Boolean, unlocked: Set<Long>, onUnlock: (Long) -> Unit, onChannel: (Channel) -> Unit, onSettings: () -> Unit, hiddenCount: Int = 0) {
    val ctx = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    var lockedChannel by remember { mutableStateOf<Channel?>(null) }
    var coverChannel by remember { mutableStateOf<Channel?>(null) }
    var coverRefresh by remember { mutableStateOf(0) }
    val channelCoverLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        val ch = coverChannel
        if (uri != null && ch != null) {
            try {
                val bmp = ctx.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it) }
                if (bmp != null) {
                    Store.put(ctx, "channel_cover_" + ch.chatId,
                        Service.coverB64(bmp, 720) ?: "")
                    coverRefresh++ }
            } catch (e: Exception) { }
            coverChannel = null
        }
    }
    // Al abrir la aplicación: resúmenes locales al instante y,
    // en segundo plano y de uno en uno para no saturar, lectura
    // del wdcat de cada canal por si hay archivos nuevos desde
    // la última sesión; portada y contador se actualizan al
    // llegar. Nada de parsear todos los catálogos en la interfaz.
    var summaries by remember { mutableStateOf<Map<Long, Pair<Int, Entry?>>>(emptyMap()) }
    LaunchedEffect(channels) {
        summaries = withContext(Dispatchers.IO) {
            channels.associate { ch ->
                val c = Store.loadCatalog(ctx, ch.chatId)
                ch.chatId to (c.entries.size to
                    c.entries.firstOrNull { it.coverNormal != null || it.coverSmall != null }) } }
        if (withContext(Dispatchers.IO) { Td.ensure(ctx, 15_000) }) {
            for (ch in channels) {
                if (Store.hasAccessPassword(ctx, ch.chatId) && ch.chatId !in unlocked) continue
                try {
                    val c = withContext(Dispatchers.IO) { Service.loadChannel(ctx, ch.chatId) }
                    summaries = summaries + (ch.chatId to (c.entries.size to
                        c.entries.firstOrNull { it.coverNormal != null || it.coverSmall != null }))
                } catch (e: Exception) { }
            }
        }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = if (tv) 36.dp else 16.dp, vertical = if (tv) 24.dp else 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("mediatel", fontSize = if (tv) 36.sp else 28.sp, fontWeight = FontWeight.Bold, color = OnBg, modifier = Modifier.weight(1f))
            Box {
                TopIcon("⋮", "Menú") { menuOpen = true }
                DropdownMenu(menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("＋ Añadir canal o grupo") },
                        onClick = { menuOpen = false; onSettings() })
                    if (hiddenCount > 0)
                        DropdownMenuItem(text = { Text("Canales ocultos ($hiddenCount)") },
                            onClick = { menuOpen = false; onSettings() })
                    DropdownMenuItem(text = { Text("Ajustes") }, onClick = { menuOpen = false; onSettings() })
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        if (channels.isEmpty()) {
            Text(if (hiddenCount > 0)
                    "No hay canales visibles: tienes $hiddenCount oculto(s). " +
                    "En Ajustes puedes volver a mostrarlos o añadir otro canal o grupo. " +
                    "Ocultar un canal solo lo quita de mediatel, no sales de Telegram."
                 else "Todavía no hay canales. Ve a Ajustes, inicia sesión en Telegram y añade tus canales con el botón +.",
                color = OnBg, fontSize = 18.sp)
            Spacer(Modifier.height(16.dp)); Pill("Ir a Ajustes") { onSettings() }
        } else {
            LazyVerticalGrid(columns = GridCells.Fixed(if (tv) 4 else 2),
                horizontalArrangement = Arrangement.spacedBy(if (tv) 20.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (tv) 20.dp else 14.dp)) {
                items(channels, key = { it.chatId }) { ch ->
                    val protected = Store.hasAccessPassword(ctx, ch.chatId) && ch.chatId !in unlocked
                    val summary = summaries[ch.chatId]
                    val coverEntry = summary?.second
                    var focused by remember { mutableStateOf(false) }
                    Column(Modifier.clip(RoundedCornerShape(16.dp)).background(Card)
                        .border(if (focused) 4.dp else 0.dp, Accent, RoundedCornerShape(16.dp))
                        .onFocusChanged { focused = it.isFocused }.focusable()
                        .combinedClickable(
                            onClick = { if (protected) lockedChannel = ch else onChannel(ch) },
                            onLongClick = { if (!protected) coverChannel = ch })) {
                        if (protected) {
                            // Canal protegido: tarjeta neutra con
                            // candado, sin mostrar su imagen.
                            Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).background(Color(0xFF1D3557)),
                                contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("🔒", fontSize = 54.sp)
                                    Text("Canal protegido", color = Muted, fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold)
                                }
                            }
                        } else {
                            val chosen = remember(ch.chatId, coverRefresh) {
                                Store.get(ctx, "channel_cover_" + ch.chatId) }
                            if (chosen.isNotEmpty())
                                CoverB64(chosen, ch.displayName, "image",
                                    Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                            else Cover(coverEntry, ch.displayName,
                                Modifier.fillMaxWidth().aspectRatio(2f / 3f), preferNormal = true)
                        }
                        Column(Modifier.padding(12.dp)) {
                            Text(ch.displayName, color = OnBg, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(if (protected) "Toca e introduce la contraseña"
                                 else "${typeLabel(ch.typeFilter)} · ${summary?.first ?: 0} archivos", color = Muted)
                        }
                    }
                }
            }
        }
    }
    coverChannel?.let { ch ->
        val covers = remember(ch.chatId) {
            Store.loadCatalog(ctx, ch.chatId).entries
                .filter { it.coverNormal != null || it.coverSmall != null }
                .distinctBy { it.coverNormal ?: it.coverSmall } }
        AlertDialog(onDismissRequest = { coverChannel = null },
            title = { Text("Carátula de ${ch.displayName}") },
            text = { Column {
                Text("Elige una de las carátulas del canal o sube una imagen como fondo.",
                    color = Muted)
                Spacer(Modifier.height(10.dp))
                if (covers.isEmpty())
                    Text("Este canal aún no tiene carátulas.", color = Muted)
                else LazyVerticalGrid(columns = GridCells.Fixed(3),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.heightIn(max = 420.dp)) {
                    items(covers, key = { it.id }) { e ->
                        Box(Modifier.clip(RoundedCornerShape(10.dp)).focusable()
                            .clickable {
                                Store.put(ctx, "channel_cover_" + ch.chatId,
                                    e.coverNormal ?: e.coverSmall ?: "")
                                coverRefresh++; coverChannel = null }) {
                            Cover(e, e.title, Modifier.fillMaxWidth().aspectRatio(2f / 3f),
                                preferNormal = true)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Pill("🖼 Subir una imagen…") {
                    channelCoverLauncher.launch(arrayOf("image/*")) }
            } },
            confirmButton = { TextButton(onClick = { coverChannel = null }) { Text("Cerrar") } })
    }
    lockedChannel?.let { ch ->
        var pass by remember(ch.chatId) { mutableStateOf("") }
        var wrong by remember(ch.chatId) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { lockedChannel = null },
            title = { Text("🔒 ${ch.displayName}") },
            text = { Column {
                Text("Este canal está protegido. Introduce su contraseña de acceso.", color = Muted)
                RoundedField(pass, { pass = it; wrong = false },
                    Modifier.fillMaxWidth().padding(top = 10.dp),
                    label = { Text("Contraseña de acceso") }, password = true)
                if (wrong) Text("Contraseña incorrecta: no se ha entrado en el canal.",
                    color = Color(0xFFFF8A80), modifier = Modifier.padding(top = 6.dp))
            } },
            confirmButton = { TextButton(onClick = {
                if (Store.checkAccessPassword(ctx, ch.chatId, pass)) {
                    onUnlock(ch.chatId); lockedChannel = null; onChannel(ch)
                } else wrong = true
            }) { Text("Entrar") } },
            dismissButton = { TextButton(onClick = { lockedChannel = null }) { Text("Cancelar") } })
    }
}

// Galería del canal estilo wdmedia: barra superior limpia con
// favoritos, ordenar, lupa y ⋮ (todo lo demás dentro del ⋮) y
// rejilla de carteles: 4 por fila en TV, 2 en móvil vertical.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChannelScreen(channel: Channel, tv: Boolean, fireTv: Boolean, onBack: () -> Unit) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    var cat by remember(channel.chatId) { mutableStateOf(Catalog()) }
    var query by remember(channel.chatId) { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    // En Multimedia las portadas van por defecto en modo Carátula.
    var view by remember { mutableStateOf(
        if (normalizeTypeFilter(channel.typeFilter) == "multimedia")
            Store.get(ctx, "view_multimedia", "Carátula")
        else Store.get(ctx, "view", "Galería")) }
    var sort by remember { mutableStateOf(Store.get(ctx, "sort", "recientes")) }
    var favOnly by remember(channel.chatId) { mutableStateOf(false) }
    var typeFilter by remember(channel.chatId) { mutableStateOf(normalizeTypeFilter(channel.typeFilter)) }
    var playlistId by remember(channel.chatId) { mutableStateOf<String?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var showLogs by remember { mutableStateOf(false) }
    val logs = remember { mutableStateListOf<String>() }
    LaunchedEffect(status) {
        if (status.isNotEmpty() && logs.lastOrNull() != status) {
            logs.add(status); if (logs.size > 500) logs.removeAt(0) } }
    var menuFor by remember { mutableStateOf<Entry?>(null) }
    var playing by remember(channel.chatId) { mutableStateOf<Entry?>(null) }
    // Posición de la galería: se conserva al entrar al reproductor
    // y volver atrás (antes la galería se recreaba y volvía al
    // principio, o atrás salía de la app).
    val galleryGridState = rememberLazyGridState()
    val galleryListState = rememberLazyListState()
    var lastOpenedId by remember(channel.chatId) { mutableStateOf<String?>(null) }
    // Galería por tandas de unas 20 portadas: al bajar y llegar
    // cerca de la última visible se precargan las siguientes,
    // para no sobrecargar la RAM con canales enormes.
    var displayCount by remember(channel.chatId) { mutableStateOf(20) }
    var openGroup by remember(channel.chatId) { mutableStateOf<String?>(null) }
    var viewing by remember(channel.chatId) { mutableStateOf<Entry?>(null) }
    BackHandler {
        when {
            playing != null -> playing = null
            viewing != null -> viewing = null
            openGroup != null -> openGroup = null
            selecting -> { selecting = false; selected = emptySet() }
            else -> onBack()
        }
    }
    var confirmDelete by remember { mutableStateOf(false) }
    var deadList by remember { mutableStateOf<List<Service.DeadFile>?>(null) }
    var countResult by remember { mutableStateOf<Service.EncryptedCount?>(null) }
    var confirmRebuild by remember { mutableStateOf(false) }
    var confirmResync by remember { mutableStateOf(false) }
    var confirmResyncWdcat by remember { mutableStateOf(false) }
    var showReorder by remember { mutableStateOf(false) }
    var reorderFor by remember { mutableStateOf<Entry?>(null) }
    var partialRebuild by remember { mutableStateOf(false) }
    var partialCount by remember { mutableStateOf("100") }
    var firstCover by remember { mutableStateOf(Store.getBool(ctx, "first_cover", false)) }
    var externalPlayer by remember { mutableStateOf(Store.getBool(ctx, "external_player", false)) }
    fun playExternal(e: Entry) {
        scope.launch {
            status = "Preparando reproductor externo…"
            val ready = withContext(Dispatchers.IO) { Td.ensure(ctx, 30_000) }
            if (!ready) { status = "Sin sesión de Telegram: inicia sesión en Ajustes para reproducir."; return@launch }
            val problem = ExternalPlayer.play(ctx, channel, e)
            if (problem == null) { e.lastPlayedAt = Service.nowIso()
                withContext(Dispatchers.IO) { try { Store.saveCatalog(ctx, channel.chatId, cat)
                    Service.pushCatalog(ctx, channel.chatId, cat) } catch (x: Exception) { } } }
            status = problem ?: "Reproduciendo en el reproductor externo (servido desde 127.0.0.1, sin descargar el archivo entero). " +
                "Si ese reproductor no acepta http local, usa el interno o Descargar."
        }
    }
    var refresh by remember { mutableStateOf(0) }
    var coverTick by remember { mutableStateOf(0) }
    var multimediaErrors by remember(channel.chatId) { mutableStateOf<List<String>>(emptyList()) }
    var menuOpen by remember { mutableStateOf(false) }
    var sortOpen by remember { mutableStateOf(false) }
    val searchFocus = remember { FocusRequester() }

    fun run(label: String, block: () -> String) {
        scope.launch { status = label; busy = true
            try { val msg = withContext(Dispatchers.IO) { block() }; status = msg; refresh++ }
            catch (e: Throwable) { status = "Error: ${e.message ?: e.javaClass.simpleName}" }
            finally { busy = false } }
    }
    fun openEntry(e: Entry) {
        if (selecting) { selected = if (e.id in selected) selected - e.id else selected + e.id; return }
        // Canal Multimedia: la imagen abre grupo y los archivos
        // siguientes son su contenido. Con varios dentro, tocar la
        // portada abre la pantalla del grupo; con uno solo se
        // reproduce directamente, sin pantalla intermedia.
        if (typeFilter == "multimedia" && openGroup == null) {
            val group = multimediaGroups(cat.entries).firstOrNull { g ->
                g.key == e.groupId || g.head.id == e.id ||
                    (g.content.size == 1 && g.content[0].id == e.id && g.members.size > 1) }
            if (group != null && group.content.size > 1) { openGroup = group.key; return }
            if (group != null && group.content.size == 1 && group.content[0].id != e.id) {
                openEntry(group.content[0]); return }
        }
        lastOpenedId = e.id
        when (effectiveType(e)) { "image" -> viewing = e; "other" -> menuFor = e
            else -> if (externalPlayer) playExternal(e) else playing = e }
    }
    // Al abrir el canal: primero el catálogo local en pantalla
    // (sin esperar) y enseguida el wdcat.bin del canal, porque
    // desde la última sesión puede haber archivos nuevos de otro
    // dispositivo; al llegar se fusiona y se repinta. Después se
    // completan en segundo plano todas las portadas que falten,
    // progresivamente y sin bloquear ni recargar el catálogo
    // entero en cada tanda (antes refresh++ releía y parseaba
    // todo el JSON cada 8 portadas y saturaba canales grandes).
    LaunchedEffect(channel.chatId) {
        status = "Leyendo wdcat.bin del canal…"
        try {
            // Local primero (fuera de la interfaz), wdcat después.
            cat = withContext(Dispatchers.IO) { Store.loadCatalog(ctx, channel.chatId) }
            val loaded = withContext(Dispatchers.IO) {
                if (Td.ensure(ctx)) Service.loadChannel(ctx, channel.chatId)
                else Store.loadCatalog(ctx, channel.chatId) }
            cat = loaded
            status = when {
                !Td.ready -> "Sin sesión de Telegram: mostrando catálogo local. Inicia sesión en Ajustes."
                Service.lastCatalogError.isNotEmpty() &&
                    loaded.entries.none { it.coverSmall != null || it.coverNormal != null } ->
                    Service.lastCatalogError
                else -> "${loaded.entries.size} archivos"
            }
            if (Td.ready) {
                val missing = loaded.entries.filter {
                    it.coverSmall == null && it.coverNormal == null }
                if (missing.isNotEmpty()) {
                    var got = 0
                    withContext(Dispatchers.IO) {
                        for ((i, e) in missing.withIndex()) {
                            try { if (Service.fetchPreviewCheap(ctx, channel.chatId, e)) got++ }
                            catch (x: Exception) { }
                            if (i % 12 == 11 || i == missing.lastIndex)
                                scope.launch {
                                    status = "Cargando portadas… ${i + 1} de ${missing.size}"
                                    coverTick++ }
                        }
                        if (got > 0) { Store.saveCatalog(ctx, channel.chatId, loaded)
                            try { Service.pushCatalog(ctx, channel.chatId, loaded) }
                            catch (x: Exception) { } }
                    }
                    status = "${loaded.entries.size} archivos" +
                        if (got > 0) " · $got portadas nuevas" else ""
                    coverTick++
                }
            }
        } catch (e: Exception) { status = "Error: ${e.message}" }
    }
    LaunchedEffect(refresh) {
        if (refresh > 0) cat = withContext(Dispatchers.IO) {
            Store.loadCatalog(ctx, channel.chatId) }
    }
    // Subida en segundo plano (1.0.64): servicio en primer plano
    // con notificación de progreso por trozos. Se puede salir de
    // esta pantalla o de la aplicación y la subida sigue; antes
    // Android la paraba al dejar de verse la pantalla.
    val uploadLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        UploadService.start(ctx, channel.chatId, channel.displayName, uris)
        status = "Subiendo ${uris.size} archivo(s) en segundo plano a " +
            "${channel.displayName}: el progreso va en la barra de " +
            "notificaciones y puedes salir de esta pantalla o de la aplicación."
    }
    // Permiso de notificaciones (Android 13+): se pide al pulsar
    // Subir, para que la barra de progreso se vea arriba. Si se
    // deniega, la subida sigue en segundo plano igual, solo que
    // sin notificación visible.
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()) {
        uploadLauncher.launch(arrayOf("*/*")) }
    fun startUpload() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED)
            notificationLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        else uploadLauncher.launch(arrayOf("*/*"))
    }
    // Al terminar una subida en segundo plano estando en la
    // galería, se recarga el catálogo y se enseña el resultado.
    LaunchedEffect(channel.chatId) {
        var seen = UploadService.finishedTick
        while (true) {
            delay(2000)
            if (UploadService.finishedTick != seen) {
                seen = UploadService.finishedTick
                cat = withContext(Dispatchers.IO) {
                    Store.loadCatalog(ctx, channel.chatId) }
                if (UploadService.state.isNotEmpty())
                    status = UploadService.state
                coverTick++
            }
        }
    }
    if (playing != null) {
        PlayerScreen(channel, cat, playing!!, tv, fireTv, onBack = { playing = null; refresh++ },
            onNext = { val list = (if (typeFilter == "multimedia")
                    multimediaGroups(cat.entries)
                        .firstOrNull { g -> g.content.any { it.id == playing!!.id } }?.content
                        ?: visibleEntries(cat, query, sort, favOnly, playlistId, typeFilter)
                    else visibleEntries(cat, query, sort, favOnly, playlistId, typeFilter))
                .filter { effectiveType(it) in listOf("video", "audio") }
                val i = list.indexOfFirst { it.id == playing!!.id }; playing = list.getOrNull(i + 1) })
        return
    }
    if (viewing != null) { ImageScreen(channel, viewing!!) { viewing = null }; return }
    if (openGroup != null) {
        // Detalle tipo Series/Películas: portada de fondo y
        // póster, contador Total | Vistos | Pendientes y secciones
        // Continuar viendo / Pendientes / Vistos según el último
        // reproducido. Miniatura de cada episodio = la portada.
        val group = multimediaGroups(cat.entries).firstOrNull { it.key == openGroup }
        val head = group?.head
        val sec = groupSections(group?.content ?: emptyList())
        val focusReq = remember(openGroup) { FocusRequester() }
        LaunchedEffect(openGroup, sec.focus?.id) {
            try { focusReq.requestFocus() } catch (x: Exception) { } }
        Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = if (tv) 32.dp else 14.dp, vertical = if (tv) 20.dp else 10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TopIcon("‹", "Volver a las portadas") { openGroup = null }
                Text(group?.title ?: "Grupo", fontSize = if (tv) 30.sp else 23.sp,
                    fontWeight = FontWeight.Bold, color = OnBg, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
            }
            if (head != null) Box(Modifier.fillMaxWidth().padding(vertical = 10.dp)
                    .clip(RoundedCornerShape(16.dp))) {
                Cover(head, group?.title ?: "Grupo", Modifier.fillMaxWidth().aspectRatio(16f / 9f), preferNormal = true)
                Box(Modifier.matchParentSize().background(Color(0x66000000)))
                Row(Modifier.align(Alignment.BottomStart).padding(14.dp),
                        verticalAlignment = Alignment.Bottom) {
                    Cover(head, group?.title ?: "Grupo",
                        Modifier.width(if (tv) 120.dp else 84.dp).aspectRatio(2f / 3f)
                            .clip(RoundedCornerShape(10.dp)), preferNormal = true)
                    Column(Modifier.padding(start = 14.dp)) {
                        Text(group?.title ?: "Grupo", color = Color.White,
                            fontSize = if (tv) 28.sp else 21.sp, fontWeight = FontWeight.Bold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("Total: ${sec.total} | Vistos: ${sec.vistosCount} | Pendientes: ${sec.pendientesCount}",
                            color = Color(0xFFD6E4F5), fontSize = 15.sp)
                        Text("${sec.total} archivo(s) en esta portada", color = Muted, fontSize = 14.sp)
                    }
                }
            } else Text("Total: ${sec.total} | Vistos: ${sec.vistosCount} | Pendientes: ${sec.pendientesCount}",
                color = Muted, modifier = Modifier.padding(vertical = 8.dp))
            LazyColumn(Modifier.weight(1f).padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((title, items, visto) in listOf(
                        Triple("▶ Continuar viendo", sec.continuar, false),
                        Triple("Pendientes", sec.pendientes, false),
                        Triple("✓ Vistos", sec.vistos, true))) {
                    if (items.isNotEmpty()) {
                        item(key = "sec-$title") {
                            Text(title, color = OnBg, fontSize = if (tv) 22.sp else 18.sp,
                                fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp)) }
                        items(items, key = { it.id }) { e -> EpisodeRow(e, head, visto,
                            if (e.id == sec.focus?.id) focusReq else null,
                            onClick = { openEntry(e) }, onLong = { menuFor = e }) }
                    }
                }
            }
        }
        menuFor?.let { e0 -> val e = cat.entries.find { it.id == e0.id } ?: e0
            EntryMenu(ctx, channel, cat, e, onClose = { menuFor = null },
            onPlay = { menuFor = null; if (effectiveType(e) == "image") viewing = e else playing = e },
            onExternal = { menuFor = null; playExternal(e) },
            onChanged = { refresh++ }, run = { l, b -> run(l, b) },
            onReorder = if (typeFilter == "multimedia" &&
                effectiveType(e) != "image") ({ menuFor = null; reorderFor = e }) else null) }
        return
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = if (tv) 32.dp else 14.dp, vertical = if (tv) 20.dp else 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TopIcon("‹", "Canales") { onBack() }
            Text(channel.displayName, fontSize = if (tv) 30.sp else 23.sp, fontWeight = FontWeight.Bold, color = OnBg,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
            TopIcon("★", "Favoritos", favOnly) { favOnly = !favOnly }
            Box {
                TopIcon("⇅", "Ordenar") { sortOpen = true }
                DropdownMenu(sortOpen, onDismissRequest = { sortOpen = false }) {
                    listOf("nombre" to "Nombre", "recientes" to "Últimos agregados", "antiguos" to "Más antiguos",
                        "duración" to "Duración", "tamaño" to "Tamaño").forEach { (k, label) ->
                        DropdownMenuItem(text = { Text((if (sort == k) "✓ " else "") + label) },
                            onClick = { sort = k; Store.put(ctx, "sort", k); sortOpen = false })
                    }
                }
            }
            // Icono redondo de sincronizar wdcat, como cloudtel:
            // relee el wdcat del canal y muestra su estructura.
            TopIcon("⟳", "Sincronizar catálogo (wdcat)", busy) {
                if (!busy) run("Sincronizando catálogo (wdcat)…") {
                    if (!Td.ensure(ctx)) throw Exception("Inicia sesión en Telegram en Ajustes para sincronizar")
                    Service.syncCatalog(ctx, channel.chatId) } }
            TopIcon("🔍", "Buscar", searchOpen) { searchOpen = !searchOpen; if (!searchOpen) query = "" }
            Box {
                TopIcon("⋮", "Opciones") { menuOpen = true }
                DropdownMenu(menuOpen, onDismissRequest = { menuOpen = false }) {
                    @Composable fun item(label: String, action: () -> Unit) {
                        DropdownMenuItem(text = { Text(label) }, onClick = { menuOpen = false; action() }) }
                    item("Sincronizar catálogo (wdcat)") { run("Sincronizando catálogo (wdcat)…") {
                        if (!Td.ensure(ctx)) throw Exception("Inicia sesión en Telegram en Ajustes para sincronizar")
                        Service.syncCatalog(ctx, channel.chatId) } }
                    item("Agregar nuevos archivos") { run("Agregando nuevos archivos…") {
                        if (!Td.ensure(ctx)) throw Exception("Inicia sesión en Telegram en Ajustes para agregar nuevos archivos")
                        Service.addNewFiles(ctx, channel.chatId, cat, firstCover) {
                            st -> scope.launch { status = st } } } }
                    item(if (multimediaErrors.isNotEmpty() ||
                            logs.any { it.startsWith("Error") ||
                                it.contains("Errores (") ||
                                it.contains("sin título válido") })
                        "Logs ●" else "Logs") { showLogs = true }
                    item("Sincronizar todo y reescribir cifrado") { confirmResync = true }
                    item("Sincronizar todo y reescribir wdcat") { confirmResyncWdcat = true }
                    item("Ocultar este canal en mediatel") {
                        val all = Store.channels(ctx)
                        all.find { it.chatId == channel.chatId }?.visible = false
                        Store.saveChannels(ctx, all)
                        status = "Canal oculto en mediatel (sigues en Telegram)"
                        onBack() }
                    item("Reconstruir wdcat") { confirmRebuild = true }
                    item("Reconstruir wdcat parcialmente") { partialRebuild = true }
                    if (typeFilter == "multimedia")
                        item("Reordenar carátulas") { showReorder = true }
                    item("Subir (segundo plano)") { startUpload() }
                    item("Seleccionar") { selecting = true }
                    item((if (externalPlayer) "✓ " else "") + "Reproductor externo") {
                        externalPlayer = !externalPlayer
                        Store.putBool(ctx, "external_player", externalPlayer)
                        status = if (externalPlayer) "Al tocar un vídeo o audio se abrirá el reproductor del sistema"
                                 else "Reproductor interno de mediatel" }
                    listOf("Carátula", "Galería", "Lista", "Tarjeta").forEach { v ->
                        item((if (view == v) "✓ " else "") + "Vista: $v") { view = v
                            Store.put(ctx, if (typeFilter == "multimedia") "view_multimedia" else "view", v) } }
                    item("Sincronizar (segundo plano)") {
                        SyncService.start(ctx, channel.chatId, channel.displayName)
                        status = "Sincronizando en segundo plano: puedes salir de esta " +
                            "pantalla o de la aplicación y seguirá; el progreso va en la notificación." }
                    item("Sincronizar 1000 más") {
                        val list = Store.channels(ctx)
                        val ch = list.find { it.chatId == channel.chatId }
                        if (ch != null) { ch.maxSync = (ch.maxSync + 1000).coerceAtMost(100000)
                            Store.saveChannels(ctx, list) }
                        SyncService.start(ctx, channel.chatId, channel.displayName)
                        status = "Sincronizando 1000 más hacia atrás en segundo plano " +
                            "(máximo ahora ${ch?.maxSync ?: 1000}): se agregarán al wdcat detrás de los actuales." }
                    item((if (firstCover) "✓ " else "") + "La primera imagen es la portada") {
                        firstCover = !firstCover; Store.putBool(ctx, "first_cover", firstCover) }
                    item("Saber el número de archivos") { run("Escaneando el canal…") {
                        if (!Td.ensure(ctx)) throw Exception("Inicia sesión en Telegram en Ajustes")
                        val r = Service.countEncrypted(ctx, channel.chatId, cat) { st -> scope.launch { status = st } }
                        scope.launch { countResult = r }
                        "Escaneo terminado: ${r.encryptedFiles} archivos completos cifrados en ${r.scanned} mensajes revisados" } }
                    item("Buscar archivos muertos") { run("Buscando archivos muertos…") {
                        if (!Td.ensure(ctx)) throw Exception("Inicia sesión en Telegram en Ajustes")
                        val dead = Service.findDead(ctx, channel.chatId, cat) { s -> scope.launch { status = s } }
                        scope.launch { deadList = dead }
                        if (dead.isEmpty()) "No se encontraron archivos muertos en los mensajes revisados"
                        else "Encontrados ${dead.size} archivos muertos: revísalos antes de borrar" } }
                    item("Completar portadas") { run("Completando portadas…") {
                        var ok = 0; var fail = 0
                        for (e in cat.entries.filter { it.coverSmall == null && it.coverNormal == null }) {
                            try { if (Service.fetchPreview(ctx, channel.chatId, e)) ok++ else fail++ } catch (x: Exception) { fail++ } }
                        if (ok > 0) Service.pushCatalog(ctx, channel.chatId, cat); "Portadas: $ok nuevas, $fail sin imagen" } }
                    item("Listas") { playlistId = if (playlistId == null) cat.playlists.firstOrNull()?.id ?: "" else null }
                    listOf("video", "image", "audio", "other", "multimedia", "telegram", "todos").forEach { t ->
                        item((if (typeFilter == t) "✓ " else "") + "Mostrar: " + typeLabel(t)) {
                            typeFilter = t; openGroup = null
                            // La elección queda guardada como tipo
                            // del canal: al volver a entrar se
                            // aplica igual (Multimedia incluido).
                            channel.typeFilter = t
                            val all = Store.channels(ctx)
                            all.find { it.chatId == channel.chatId }
                                ?.typeFilter = t
                            Store.saveChannels(ctx, all)
                        } }
                }
            }
        }
        if (searchOpen) {
            RoundedField(query, { query = it }, Modifier.fillMaxWidth().padding(top = 8.dp).focusRequester(searchFocus),
                placeholder = { Text("Buscar por nombre, etiquetas o texto") })
            LaunchedEffect(Unit) { try { searchFocus.requestFocus() } catch (e: Exception) { } }
        }
        if (playlistId != null) {
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                cat.playlists.forEach { p -> Pill(p.name, playlistId == p.id) { playlistId = p.id } }
                Pill("+ Lista") { val name = "Lista ${cat.playlists.size + 1}"
                    cat.playlists.add(Playlist(UUID.randomUUID().toString(), name))
                    run("Guardando lista…") { Service.pushCatalog(ctx, channel.chatId, cat); "Lista creada: $name" } }
                Pill("Salir de listas") { playlistId = null }
            }
        }
        if (selecting) {
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${selected.size} seleccionados", color = OnBg)
                Pill("A lista") { val p = cat.playlists.firstOrNull()
                    if (p == null) status = "Crea primero una lista desde ⋮ → Listas"
                    else run("Añadiendo a lista…") { selected.forEach { id -> if (id !in p.entryIds) p.entryIds.add(id)
                        cat.entries.find { it.id == id }?.let { if (p.id !in it.playlists) it.playlists.add(p.id) } }
                        Service.pushCatalog(ctx, channel.chatId, cat); "Añadidos a ${p.name}" } }
                Pill("Borrar seleccionados") { confirmDelete = true }
                Pill("Cancelar") { selecting = false; selected = emptySet() }
            }
        }
        // En la página principal solo la barra de progreso: el
        // estado y los errores van a ⋮ → Logs, sin ocupar la
        // cabecera de la galería.
        if (busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))
        }
        if (showLogs) {
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { showLogs = false },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
                Column(Modifier.fillMaxSize().background(Bg).padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TopIcon("‹", "Cerrar Logs") { showLogs = false }
                        Text("Logs", fontSize = 20.sp, fontWeight = FontWeight.Bold,
                            color = OnBg, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                        if (busy) CircularProgressIndicator(color = Accent, modifier = Modifier.size(22.dp))
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (multimediaErrors.isNotEmpty()) {
                            item(key = "logs-multimedia-title") {
                                Text("Errores en Multimedia (${multimediaErrors.size}): " +
                                    "se saltaron y se siguió con el resto",
                                    color = OnBg, fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp) }
                            itemsIndexed(multimediaErrors, key = { i, line -> "logs-mm-$i-$line" }) { _, line ->
                                Text("• $line", color = Muted, fontSize = 14.sp) }
                            item(key = "logs-separator") {
                                Text("Registro", color = OnBg,
                                    fontWeight = FontWeight.Bold, fontSize = 15.sp,
                                    modifier = Modifier.padding(top = 10.dp)) }
                        }
                        if (logs.isEmpty() && multimediaErrors.isEmpty())
                            item(key = "logs-empty") {
                                Text("Sin registros todavía.", color = Muted,
                                    fontSize = 14.sp) }
                        items(logs.toList()) { line ->
                            Text(line, color = OnBg, fontSize = 14.sp) }
                    }
                }
            }
        }
        // Listado calculado fuera del hilo principal y solo cuando
        // cambian sus entradas: filtrar/ordenar/agrupar miles de
        // fichas en cada recomposición bloqueaba la interfaz.
        var entries by remember(channel.chatId) { mutableStateOf<List<Entry>>(emptyList()) }
        LaunchedEffect(cat, query, sort, favOnly, playlistId, typeFilter, coverTick, refresh) {
            val snapshot = try { cat.entries.toList() }
                catch (x: ConcurrentModificationException) { cat.entries.toList() }
            entries = withContext(Dispatchers.Default) {
                visibleEntries(cat, query, sort, favOnly, playlistId, typeFilter) }
            if (playing == null && viewing == null && lastOpenedId == null)
                displayCount = 20
            multimediaErrors = if (typeFilter == "multimedia")
                withContext(Dispatchers.Default) { multimediaResult(snapshot).errors }
                else emptyList()
        }
        // Al volver del reproductor, la galería queda en la zona
        // donde estaba: se desplaza hasta la portada abierta.
        LaunchedEffect(playing, viewing, entries) {
            if (playing == null && viewing == null && lastOpenedId != null) {
                val idx = entries.indexOfFirst { it.id == lastOpenedId }
                if (idx >= 0) {
                    if (displayCount <= idx) displayCount = idx + 20
                    try {
                    galleryGridState.scrollToItem(idx)
                    galleryListState.scrollToItem(idx)
                    } catch (x: Exception) { } }
            }
        }
        if (entries.isEmpty()) {
            Spacer(Modifier.height(20.dp))
            Text("No hay ${typeLabel(typeFilter).lowercase()} que mostrar en este canal" +
                if (favOnly) " en favoritos." else ". Cambia el filtro en ⋮ → Mostrar, o sincroniza desde ⋮.",
                color = OnBg, fontSize = 17.sp)
        }
        val shownEntries = entries.take(displayCount)
        LaunchedEffect(galleryGridState.firstVisibleItemIndex, entries.size) {
            if (galleryGridState.firstVisibleItemIndex + 12 >= displayCount &&
                displayCount < entries.size)
                displayCount = minOf(entries.size, displayCount + 20)
        }
        LaunchedEffect(displayCount, entries.size, typeFilter) {
            if (typeFilter == "telegram" && entries.isNotEmpty() &&
                displayCount >= entries.size && !busy) {
                busy = true
                try {
                    val added = withContext(Dispatchers.IO) {
                        if (Td.ensure(ctx)) Service.loadOlderTelegram(ctx, channel.chatId, cat)
                        else 0 }
                    if (added > 0) { status = "Telegram: $added mensajes más antiguos cargados en tiempo real"
                        refresh++ }
                } catch (e: Exception) { }
                busy = false
            }
        }
        LaunchedEffect(galleryListState.firstVisibleItemIndex, entries.size) {
            if (galleryListState.firstVisibleItemIndex + 12 >= displayCount &&
                displayCount < entries.size)
                displayCount = minOf(entries.size, displayCount + 20)
        }
        Box(Modifier.weight(1f).padding(top = 8.dp)) {
            when (view) {
                "Lista" -> LazyColumn(state = galleryListState, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(shownEntries, key = { it.id }) { e -> EntryRow(e, selecting, e.id in selected,
                        onClick = { openEntry(e) }, onLong = { menuFor = e }) } }
                "Tarjeta" -> LazyColumn(state = galleryListState, verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    items(shownEntries, key = { it.id }) { e -> EntryCard(e, true, selecting, e.id in selected,
                        onClick = { openEntry(e) }, onLong = { menuFor = e }) } }
                "Carátula" -> LazyVerticalGrid(state = galleryGridState, columns = GridCells.Fixed(if (tv) 4 else 2),
                    horizontalArrangement = Arrangement.spacedBy(if (tv) 20.dp else 14.dp),
                    verticalArrangement = Arrangement.spacedBy(if (tv) 20.dp else 14.dp)) {
                    items(shownEntries, key = { it.id }) { e -> EntryCoverOnly(e, selecting, e.id in selected,
                        onClick = { openEntry(e) }, onLong = { menuFor = e }) } }
                // Galería tipo Fossify: cuadraditos solo con la
                // imagen, pegados, aprovechando todo el ancho.
                else -> LazyVerticalGrid(
                    state = galleryGridState,
                    columns = GridCells.Adaptive(minSize = if (tv) 190.dp else 112.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(shownEntries, key = { it.id }) { e -> EntrySquare(e, selecting, e.id in selected,
                        onClick = { openEntry(e) }, onLong = { menuFor = e }) } }
            }
        }
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false },
        title = { Text("Borrar ${selected.size} archivos") },
        text = { Text("Se borrarán sus trozos, preview y ficha del wdcat en Telegram.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false
            run("Borrando…") { val (ok, fail) = Service.deleteEntries(ctx, channel.chatId, cat, selected)
                scope.launch { selecting = false; selected = emptySet() }; "Borrados $ok, fallos $fail" } }) { Text("Borrar") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancelar") } })
    menuFor?.let { e0 -> val e = cat.entries.find { it.id == e0.id } ?: e0
            EntryMenu(ctx, channel, cat, e, onClose = { menuFor = null },
        onPlay = { menuFor = null; if (effectiveType(e) == "image") viewing = e else playing = e },
        onExternal = { menuFor = null; playExternal(e) },
        onChanged = { refresh++ }, run = { l, b -> run(l, b) },
        onReorder = if (typeFilter == "multimedia" &&
            effectiveType(e) != "image") ({ menuFor = null; reorderFor = e }) else null) }
    if (showReorder || reorderFor != null)
        ReorderCoverDialog(ctx, channel, cat, reorderFor,
            onClose = { showReorder = false; reorderFor = null },
            run = { l, b -> run(l, b) }, onChanged = { refresh++ })
    if (confirmRebuild) AlertDialog(onDismissRequest = { confirmRebuild = false },
        title = { Text("Reconstruir wdcat") },
        text = { Text("Se buscará wdcat.bin hacia atrás en el historial aunque no esté al final. " +
            "Si se puede leer, se republicará al final del canal. Si está roto o no descifra, " +
            "se listarán los archivos del canal por tandas, se reconstruirá el catálogo y se " +
            "descargarán las portadas. El wdcat antiguo no se borra hasta que el nuevo esté " +
            "publicado. Los títulos de archivos cifrados recuperados sin catálogo quedarán " +
            "como «Archivo recuperado».", color = Muted) },
        confirmButton = { TextButton(onClick = { confirmRebuild = false
            run("Buscando wdcat.bin y reconstruyendo si hace falta…") {
                if (!Td.ensure(ctx)) throw Exception("Inicia sesión en Telegram en Ajustes")
                Service.rebuildCatalog(ctx, channel.chatId, cat, firstCover) {
                    st -> scope.launch { status = st; coverTick++ } } } }) { Text("Reconstruir") } },
        dismissButton = { TextButton(onClick = { confirmRebuild = false }) { Text("Cancelar") } })
    if (confirmResync) AlertDialog(onDismissRequest = { confirmResync = false },
        title = { Text("Sincronizar todo y reescribir cifrado") },
        text = { Text("Resincroniza todo el contenido de este canal: lo que no esté " +
            "cifrado se cifra, y si pusiste una segunda contraseña nueva o cambiaste " +
            "alguna, se reescribe todo con las nuevas contraseñas y se guarda en el " +
            "wdcat. Cada archivo se descarga, se vuelve a subir troceado y cifrado, " +
            "el wdcat se actualiza al momento y solo después se borran sus trozos " +
            "antiguos. Puede tardar según el tamaño del canal.", color = Muted) },
        confirmButton = { TextButton(onClick = { confirmResync = false
            run("Sincronizando todo y reescribiendo cifrado…") {
                if (!Td.ensure(ctx)) throw Exception("Inicia sesión en Telegram en Ajustes")
                // Primero el wdcat manda: estructura correcta y
                // después la reescritura sobre ese catálogo.
                try { Service.syncCatalog(ctx, channel.chatId) }
                catch (e: Exception) { if (Service.lastCatalogFound > 0) throw e }
                val fresh = Store.loadCatalog(ctx, channel.chatId)
                cat.entries.clear(); cat.entries.addAll(fresh.entries)
                cat.playlists.clear(); cat.playlists.addAll(fresh.playlists)
                cat.revision = fresh.revision
                Service.resyncRewrite(ctx, channel.chatId, cat) {
                    st -> scope.launch { status = st } } } }) { Text("Sincronizar todo") } },
        dismissButton = { TextButton(onClick = { confirmResync = false }) { Text("Cancelar") } })
    if (confirmResyncWdcat) AlertDialog(onDismissRequest = { confirmResyncWdcat = false },
        title = { Text("Sincronizar todo y reescribir wdcat") },
        text = { Text("Fuerza la sincronización de todo el canal sin cifrar el contenido " +
            "que no esté cifrado: escanea los mensajes por su numeración, ordena " +
            "Multimedia como carátula y archivos siguientes hasta la próxima carátula " +
            "y reescribe el índice wdcat con todas las portadas y vídeos en ese orden. " +
            "No resube ni borra archivos, solo se reescribe el wdcat. Puede tardar " +
            "según el tamaño del canal.", color = Muted) },
        confirmButton = { TextButton(onClick = { confirmResyncWdcat = false
            run("Sincronizando todo y reescribiendo wdcat sin cifrar…") {
                if (!Td.ensure(ctx)) throw Exception("Inicia sesión en Telegram en Ajustes")
                Service.resyncRewriteWdcat(ctx, channel.chatId, cat) {
                    st -> scope.launch { status = st } } } }) { Text("Sincronizar todo") } },
        dismissButton = { TextButton(onClick = { confirmResyncWdcat = false }) { Text("Cancelar") } })
    if (partialRebuild) AlertDialog(onDismissRequest = { partialRebuild = false },
        title = { Text("Reconstruir wdcat parcialmente") },
        text = { Column {
            Text("¿Cuántos archivos quieres reconstruir en esta pasada? " +
                "Si le das otra vez, continúa desde donde lo dejó, " +
                "con el avance guardado. La galería se va cargando según reconstruye.",
                color = Muted)
            Spacer(Modifier.height(10.dp))
            RoundedField(partialCount, { partialCount = it.filter { c -> c.isDigit() } },
                Modifier.fillMaxWidth(), placeholder = { Text("Número de archivos") })
        } },
        confirmButton = { TextButton(onClick = { partialRebuild = false
            val n = partialCount.toIntOrNull()?.coerceIn(1, 100000) ?: 100
            run("Reconstruyendo $n archivos…") {
                if (!Td.ensure(ctx)) throw Exception("Inicia sesión en Telegram en Ajustes")
                Service.rebuildCatalogPartial(ctx, channel.chatId, cat, firstCover, n) {
                    st -> scope.launch { status = st; coverTick++ } } } }) { Text("Reconstruir") } },
        dismissButton = { TextButton(onClick = { partialRebuild = false }) { Text("Cancelar") } })
    countResult?.let { r ->
        AlertDialog(onDismissRequest = { countResult = null },
            title = { Text("Archivos del canal") },
            text = { Column {
                Text("Mensajes revisados: ${r.scanned} de un máximo de ${r.limit} por tanda" +
                    if (r.reachedEnd) " (canal revisado entero)." else " (quedan mensajes más antiguos: sincroniza por tandas para seguir).", color = Muted)
                Spacer(Modifier.height(10.dp))
                Text("• Fichas en el wdcat: ${r.totalEntries} en total, ${r.encryptedEntries} cifradas", color = OnBg)
                Text("• Archivos completos cifrados en el canal: ${r.encryptedFiles} (${r.encryptedChunks} trozos)", color = OnBg)
                Text("• Diferencia (archivos completos cifrados que no están en el wdcat): ${r.unloadedFiles}", color = OnBg,
                    fontWeight = FontWeight.Bold)
                Text("• Archivos sin cifrar: ${r.plainFiles}", color = OnBg)
                Spacer(Modifier.height(10.dp))
                Text("«Cargar esos archivos» relee el wdcat y sincroniza la siguiente tanda, " +
                    "descargando también las imágenes/portadas y guardándolo todo en el wdcat.", color = Muted)
            } },
            confirmButton = { TextButton(onClick = { countResult = null
                run("Cargando archivos y sincronizando portadas…") {
                    if (!Td.ensure(ctx)) throw Exception("Inicia sesión en Telegram en Ajustes")
                    try { Service.refreshChannel(ctx, channel.chatId) } catch (e: Exception) { }
                    val cat2 = Store.loadCatalog(ctx, channel.chatId)
                    val n = Service.syncAll(ctx, channel.chatId, cat2, firstCover) { st -> scope.launch { status = st } }
                    var ok = 0
                    for (e in cat2.entries.filter { it.coverSmall == null && it.coverNormal == null }) {
                        try { if (Service.fetchPreviewCheap(ctx, channel.chatId, e)) ok++ } catch (x: Exception) { } }
                    if (ok > 0) Service.pushCatalog(ctx, channel.chatId, cat2)
                    Service.lastSyncInfo.ifEmpty { "Cargados: $n archivos nuevos, $ok portadas descargadas" } +
                        " Portadas nuevas: $ok." } }) { Text("Cargar esos archivos") } },
            dismissButton = { TextButton(onClick = { countResult = null }) { Text("Cerrar") } })
    }
    deadList?.let { dead ->
        AlertDialog(onDismissRequest = { deadList = null },
            title = { Text("Archivos muertos (${dead.size})") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                if (dead.isEmpty()) Text("Ninguno en los mensajes revisados.", color = Muted)
                else {
                    Text("Mensajes del canal que no están en el wdcat y no se pueden indexar " +
                        "(trozos cifrados huérfanos o previews sueltas). Nunca se borra nada " +
                        "referenciado por el wdcat ni el propio wdcat.", color = Muted)
                    Spacer(Modifier.height(10.dp))
                    dead.take(100).forEach { d ->
                        Text("• ${d.name} · ${fmtSize(d.size)} · ${d.date}", color = OnBg, fontSize = 14.sp) }
                    if (dead.size > 100) Text("… y ${dead.size - 100} más", color = Muted)
                } } },
            confirmButton = { if (dead.isNotEmpty()) TextButton(onClick = {
                val ids = dead.map { it.messageId }; deadList = null
                run("Borrando archivos muertos…") {
                    val n = Service.deleteDead(ctx, channel.chatId, cat, ids)
                    "Borrados $n archivos muertos del canal" } }) { Text("Borrar ${dead.size}") } },
            dismissButton = { TextButton(onClick = { deadList = null }) { Text("Cancelar") } })
    }
}

private fun visibleEntries(cat: Catalog, query: String, sort: String, favOnly: Boolean,
                           playlistId: String?, typeFilterIn: String): List<Entry> {
    val typeFilter = normalizeTypeFilter(typeFilterIn)
    var list = try { cat.entries.toList() }
        catch (x: ConcurrentModificationException) { cat.entries.toList() }
    var multimediaGallery = false
    if (playlistId != null) { val ids = cat.playlists.find { it.id == playlistId }?.entryIds ?: emptyList()
        val byId = list.associateBy { it.id }
        list = ids.mapNotNull { byId[it] } }
    // Multimedia agrupa siempre (también dentro de una lista):
    // la galería enseña solo portadas, nunca vídeos sueltos que
    // pertenezcan a una portada.
    if (typeFilter == "multimedia") {
        multimediaGallery = true
        // Galería solo portadas: una tarjeta por grupo (imagen que
        // abre + archivos siguientes), en orden ascendente del
        // canal; abajo se invierte para «recientes» (portadas
        // descendente, como wdmedia) sin depender de uploadedAt,
        // que puede venir vacío o igual en todo el grupo. Con un
        // solo archivo dentro, la tarjeta es ese archivo y se
        // reproduce directo.
        list = multimediaGroups(list).map { g ->
            val base = if (g.content.size == 1) g.content[0] else g.head
            base.copy(title = g.title, groupId = g.key, groupTitle = g.title,
                coverSmall = g.head.coverSmall ?: base.coverSmall,
                coverNormal = g.head.coverNormal ?: base.coverNormal,
                favorite = g.members.any { it.favorite },
                uploadedAt = g.members.maxOf { it.uploadedAt },
                size = g.content.sumOf { it.size },
                durationSec = if (g.content.size == 1) base.durationSec else 0,
                positionSec = if (g.content.size == 1) base.positionSec else 0,
                userText = (base.userText + " " +
                    g.members.joinToString(" ") { it.title }).take(2000).trim())
        }
    }
    else if (typeFilter == "telegram") {
        // Como el timeline de Telegram: cada mensaje en su sitio
        // por orden del canal, imagen, vídeo con previsualización
        // y archivo suelto tal cual aparecen, sin agrupar.
        list = seriesOrder(list)
    }
    else if (playlistId == null && typeFilter != "todos")
        list = list.filter { effectiveType(it) == typeFilter }
    if (favOnly) list = list.filter { it.favorite }
    if (query.isNotBlank()) { val q = query.lowercase()
        list = list.filter { it.title.lowercase().contains(q) || it.userText.lowercase().contains(q) ||
            (it.artist?.lowercase()?.contains(q) == true) || it.tags.any { t -> t.lowercase().contains(q) } } }
    if (playlistId == null || multimediaGallery) list = when (sort) {
        // Claves calculadas una vez por ficha, no en cada
        // comparación: con miles de archivos se notaba.
        "nombre", "título" -> list.map { it.title.lowercase() to it }
            .sortedBy { it.first }.map { it.second }
        "antiguos" -> if (multimediaGallery || typeFilter == "telegram") list
            else list.sortedBy { it.uploadedAt }
        "duración" -> list.sortedByDescending { it.durationSec }
        "tamaño" -> list.sortedByDescending { it.size }
        else -> if (multimediaGallery || typeFilter == "telegram") list.reversed()
            else list.sortedByDescending { it.uploadedAt }
    }
    return list
}

// Modo Carátula: cartel grande, sin texto, únicamente la imagen.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryCoverOnly(e: Entry, selecting: Boolean, selected: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.clip(RoundedCornerShape(16.dp))
        .border(if (focused) 4.dp else 0.dp, Accent, RoundedCornerShape(16.dp))
        .onFocusChanged { focused = it.isFocused }.focusable()
        .combinedClickable(onClick = onClick, onLongClick = onLong)) {
        Cover(e, e.title, Modifier.fillMaxWidth().aspectRatio(2f / 3f), preferNormal = true)
        if (selecting) Text(if (selected) "☑" else "☐", color = Color.White, fontSize = 30.sp,
            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp))
        if (e.durationSec > 0 && e.positionSec > 0) LinearProgressIndicator(
            progress = { (e.positionSec.toFloat() / e.durationSec).coerceIn(0f, 1f) },
            Modifier.align(Alignment.BottomCenter).fillMaxWidth())
    }
}

// Modo Galería tipo Fossify: cuadradito solo con la imagen y el
// texto abreviado dentro, abajo.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntrySquare(e: Entry, selecting: Boolean, selected: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.clip(RoundedCornerShape(6.dp))
        .border(if (focused) 4.dp else 0.dp, Accent, RoundedCornerShape(6.dp))
        .onFocusChanged { focused = it.isFocused }.focusable()
        .combinedClickable(onClick = onClick, onLongClick = onLong)) {
        Cover(e, e.title, Modifier.fillMaxWidth().aspectRatio(1f))
        if (selecting) Text(if (selected) "☑" else "☐", color = Color.White, fontSize = 26.sp,
            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
        if (e.favorite) Text("★", color = Color(0xFFFFD54F), fontSize = 20.sp,
            modifier = Modifier.align(Alignment.TopStart).padding(6.dp))
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .background(Color(0x99000000)).padding(horizontal = 6.dp, vertical = 4.dp)) {
            Text(e.title, color = Color.White, fontSize = 12.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            val meta = listOf(fmtDur(e.durationSec), if (effectiveType(e) == "audio") "♪ Audio" else "")
                .filter { it.isNotEmpty() }.joinToString(" · ")
            if (meta.isNotEmpty()) Text(meta, color = Color(0xFFD6E4F5), fontSize = 11.sp, maxLines = 1)
        }
        if (e.durationSec > 0 && e.positionSec > 0) LinearProgressIndicator(
            progress = { (e.positionSec.toFloat() / e.durationSec).coerceIn(0f, 1f) },
            Modifier.align(Alignment.BottomCenter).fillMaxWidth())
    }
}


// Fila de episodio del detalle Multimedia: miniatura = portada
// del grupo, título sin prefijo numérico ni extensión, tamaño y
// duración; los vistos atenuados con ✓.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EpisodeRow(e: Entry, head: Entry?, visto: Boolean,
                       focusReq: FocusRequester?, onClick: () -> Unit, onLong: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(112.dp).clip(RoundedCornerShape(14.dp))
        .background(if (visto) Color(0xFF101A2C) else Card)
        .border(if (focused) 3.dp else 0.dp, Accent, RoundedCornerShape(14.dp))
        .onFocusChanged { focused = it.isFocused }
        .then(if (focusReq != null) Modifier.focusRequester(focusReq) else Modifier)
        .focusable()
        .combinedClickable(onClick = onClick, onLongClick = onLong),
        verticalAlignment = Alignment.CenterVertically) {
        Cover(head ?: e, cleanEpisodeTitle(e.title),
            Modifier.width(168.dp).fillMaxHeight())
        Column(Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text((if (e.favorite) "★ " else "") +
                    cleanEpisodeTitle(e.title).ifEmpty { e.title },
                color = if (visto) Muted else OnBg, fontWeight = FontWeight.Bold, maxLines = 2)
            Text(listOf(typeLabel(effectiveType(e)).dropLast(1), fmtDur(e.durationSec),
                    fmtSize(e.size), if (e.encrypted) "cifrado" else "en claro",
                    if (visto) "✓ Visto" else "")
                .filter { it.isNotEmpty() }.joinToString(" · "), color = Muted)
            if (e.durationSec > 0 && e.positionSec > 0) LinearProgressIndicator(
                progress = { (e.positionSec.toFloat() / e.durationSec).coerceIn(0f, 1f) },
                Modifier.fillMaxWidth())
        }
    }
}
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryRow(e: Entry, selecting: Boolean, selected: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(112.dp).clip(RoundedCornerShape(14.dp)).background(Card)
        .border(if (focused) 3.dp else 0.dp, Accent, RoundedCornerShape(14.dp))
        .onFocusChanged { focused = it.isFocused }.focusable()
        .combinedClickable(onClick = onClick, onLongClick = onLong), verticalAlignment = Alignment.CenterVertically) {
        // Imagen grande, ocupando todo el alto de su cuadrante.
        Cover(e, e.title, Modifier.width(168.dp).fillMaxHeight())
        Column(Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text((if (e.favorite) "★ " else "") + e.title, color = OnBg, fontWeight = FontWeight.Bold, maxLines = 2)
            Text(listOf(typeLabel(effectiveType(e)).dropLast(1), fmtDur(e.durationSec), fmtSize(e.size),
                if (e.encrypted) "cifrado" else "en claro", e.groupTitle ?: "")
                .filter { it.isNotEmpty() }.joinToString(" · "), color = Muted)
            if (e.durationSec > 0 && e.positionSec > 0) LinearProgressIndicator(progress = { (e.positionSec.toFloat() / e.durationSec).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
        }
        if (selecting) Text(if (selected) "☑" else "☐", color = OnBg, fontSize = 24.sp)
    }
}
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryCard(e: Entry, wide: Boolean, selecting: Boolean, selected: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(Modifier.clip(RoundedCornerShape(16.dp)).background(Card)
        .border(if (focused) 4.dp else 0.dp, Accent, RoundedCornerShape(16.dp))
        .onFocusChanged { focused = it.isFocused }.focusable()
        .combinedClickable(onClick = onClick, onLongClick = onLong)) {
        Cover(e, e.title, Modifier.fillMaxWidth().aspectRatio(16f / 9f), preferNormal = wide)
        Column(Modifier.padding(10.dp)) {
            Text((if (selecting) (if (selected) "☑ " else "☐ ") else "") + (if (e.favorite) "★ " else "") + e.title,
                color = OnBg, fontWeight = FontWeight.Bold, maxLines = 2)
            Text(listOf(fmtDur(e.durationSec), fmtSize(e.size)).filter { it.isNotEmpty() }.joinToString(" · "), color = Muted)
            if (e.durationSec > 0 && e.positionSec > 0) LinearProgressIndicator(progress = { (e.positionSec.toFloat() / e.durationSec).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun EntryMenu(ctx: android.content.Context, channel: Channel, cat: Catalog, e: Entry,
                      onClose: () -> Unit, onPlay: () -> Unit, onExternal: () -> Unit,
                      onChanged: () -> Unit, run: (String, () -> String) -> Unit,
                      onReorder: (() -> Unit)? = null,
                      // Segundo actual del reproductor, si el menú se
                      // abre desde su ⋮: permite usar ese fotograma
                      // como portada sin salir de la reproducción.
                      coverSecond: Long? = null) {
    var rename by remember { mutableStateOf(false) }; var newTitle by remember { mutableStateOf(e.title) }
    var tags by remember { mutableStateOf(false) }; var tagText by remember { mutableStateOf(e.tags.joinToString(", ")) }
    var coverDialog by remember { mutableStateOf(false) }
    var coverSecondText by remember {
        mutableStateOf(Store.getInt(ctx, "capture_sec", 30).toString()) }
    var truncateConfirm by remember { mutableStateOf(false) }
    fun applyCoverBitmap(bmp: android.graphics.Bitmap) {
        val small = Service.coverB64(bmp, 320)
        val normal = Service.coverB64(bmp, 720)
        // Si es de un grupo (Multimedia), la portada es de todos.
        val targets = multimediaGroups(cat.entries)
            .firstOrNull { g -> g.members.any { it.id == e.id } }?.members
            ?: if (e.groupId != null) cat.entries.filter { it.groupId == e.groupId } else listOf(e)
        for (t in targets.ifEmpty { listOf(e) }) { t.coverSmall = small; t.coverNormal = normal }
        Service.pushCatalog(ctx, channel.chatId, cat)
    }
    fun applyCoverBytes(bytes: ByteArray) {
        if (bytes.size > 30 * 1024 * 1024) throw Exception("La imagen es demasiado grande (máximo 30 MB)")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw Exception("Eso no es una imagen válida")
        var sample = 1
        while (bounds.outWidth / sample > 1440 || bounds.outHeight / sample > 1440) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw Exception("No se pudo leer la imagen")
        applyCoverBitmap(bmp)
    }
    // Portada desde un fotograma del propio vídeo en el segundo
    // elegido (defecto el de Ajustes, 30): se captura por rangos
    // de Telegram sin descargar el archivo entero.
    fun applyCoverAtSecond(second: Long) {
        val bmp = Service.coverAtSecond(ctx, channel.chatId, e, second)
        applyCoverBitmap(bmp)
    }
    fun applyCoverUri(uri: Uri) {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw Exception("No se pudo leer la imagen elegida")
        applyCoverBytes(bytes)
    }
    val coverLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { coverDialog = false
            run("Guardando portada…") { applyCoverUri(uri)
                "Portada cambiada y guardada en wdcat: se verá en el otro dispositivo tras Actualizar" }
            onChanged(); onClose() } }
    if (coverDialog) { AlertDialog(onDismissRequest = { coverDialog = false },
        title = { Text("Cambiar portada") },
        text = { Column {
            Text("Pega una imagen copiada o elige un archivo de imagen. Se guardará " +
                "embebida en la ficha del wdcat (320 y 720 px) y se verá en el otro " +
                "dispositivo tras Actualizar.", color = Muted)
            Spacer(Modifier.height(14.dp))
            Pill("📋 Pegar imagen del portapapeles") {
                coverDialog = false
                run("Guardando portada…") {
                    val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clip = cm.primaryClip
                    val item = if (clip != null && clip.itemCount > 0) clip.getItemAt(0) else null
                    when {
                        item?.uri != null -> applyCoverUri(item.uri)
                        item?.text?.toString()?.startsWith("data:image") == true -> {
                            val b64 = item.text.toString().substringAfter("base64,", "")
                            applyCoverBytes(Base64.decode(b64, Base64.DEFAULT)) }
                        else -> throw Exception("No hay ninguna imagen en el portapapeles: copia una imagen y repite, o elige un archivo")
                    }
                    "Portada cambiada y guardada en wdcat: se verá en el otro dispositivo tras Actualizar" }
                onChanged(); onClose() }
            Spacer(Modifier.height(10.dp))
            Pill("🖼 Elegir imagen…") { coverLauncher.launch(arrayOf("image/*")) }
            if (effectiveType(e) == "video") {
                Spacer(Modifier.height(16.dp))
                Text("O captura un fotograma del propio vídeo en el segundo " +
                    "que elijas (al subir se usa el segundo de Ajustes, " +
                    "30 por defecto):", color = Muted)
                Spacer(Modifier.height(10.dp))
                RoundedField(coverSecondText,
                    { coverSecondText = it.filter { c -> c.isDigit() } },
                    placeholder = { Text("Segundo del fotograma") })
                Spacer(Modifier.height(10.dp))
                Pill("🎬 Usar fotograma de ese segundo") {
                    val second = coverSecondText.toLongOrNull()
                    coverDialog = false
                    if (second == null)
                        run("Portada…") { throw Exception(
                            "Escribe el segundo del fotograma, por ejemplo 30") }
                    else run("Capturando fotograma del segundo $second…") {
                        applyCoverAtSecond(second)
                        "Portada cambiada al fotograma del segundo $second " +
                            "y guardada en wdcat" }
                    onChanged(); onClose() }
                if (coverSecond != null) {
                    Spacer(Modifier.height(10.dp))
                    Pill("🎬 Usar fotograma actual (${fmtDur(coverSecond)})") {
                        coverDialog = false
                        run("Capturando fotograma actual…") {
                            applyCoverAtSecond(coverSecond)
                            "Portada cambiada al fotograma actual " +
                                "(${fmtDur(coverSecond)}) y guardada en wdcat" }
                        onChanged(); onClose() }
                }
            }
        } },
        confirmButton = { TextButton(onClick = { coverDialog = false }) { Text("Cancelar") } }); return }
    if (rename) { AlertDialog(onDismissRequest = { rename = false }, title = { Text("Cambiar título") },
        text = { RoundedField(newTitle, { newTitle = it }) },
        confirmButton = { TextButton(onClick = { rename = false; e.title = newTitle
            run("Guardando título…") { Service.pushCatalog(ctx, channel.chatId, cat); "Título cambiado" }; onClose() }) { Text("Guardar") } },
        dismissButton = { TextButton(onClick = { rename = false }) { Text("Cancelar") } }); return }
    if (tags) { AlertDialog(onDismissRequest = { tags = false }, title = { Text("Etiquetas y texto") },
        text = { RoundedField(tagText, { tagText = it }, placeholder = { Text("etiqueta1, etiqueta2") }) },
        confirmButton = { TextButton(onClick = { tags = false
            e.tags = tagText.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
            run("Guardando etiquetas…") { Service.pushCatalog(ctx, channel.chatId, cat); "Etiquetas guardadas" }; onClose() }) { Text("Guardar") } },
        dismissButton = { TextButton(onClick = { tags = false }) { Text("Cancelar") } }); return }
    if (truncateConfirm) { val ordered = seriesOrder(cat.entries)
        val idx = ordered.indexOfFirst { it.id == e.id }
        val count = if (idx >= 0) idx + 1 else 0
        AlertDialog(onDismissRequest = { truncateConfirm = false },
        title = { Text("Eliminar historial desde aquí") },
        text = { Text("Se quitarán del wdcat este archivo y los ${count - 1} anteriores " +
            "del timeline, hasta el principio ($count en total), y el wdcat se republicará. " +
            "Al sincronizar se reescaneará desde aquí hacia atrás. " +
            "Los archivos de Telegram no se borran, solo salen del historial. ¿Seguro?", color = Muted) },
        confirmButton = { TextButton(onClick = { truncateConfirm = false
            run("Eliminando historial…") { val n = Service.truncateCatalogFrom(ctx, channel.chatId, cat, e.id)
                "Historial eliminado desde aquí: $n archivos fuera del wdcat" }
            onChanged(); onClose() }) { Text("Sí, eliminar") } },
        dismissButton = { TextButton(onClick = { truncateConfirm = false }) { Text("Cancelar") } }); return }
    AlertDialog(onDismissRequest = onClose, title = { Text(e.title, maxLines = 2) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            val firstFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { try { firstFocus.requestFocus() } catch (x: Exception) { } }
            var itemIndex = 0
            @Composable fun item(label: String, action: () -> Unit) {
                val isFirst = itemIndex++ == 0
                var focused by remember(label) { mutableStateOf(false) }
                Text(label, color = Color.White, fontSize = 17.sp,
                    fontWeight = if (focused) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (focused) Accent else Color.Transparent)
                        .border(if (focused) 2.dp else 0.dp, Color.White, RoundedCornerShape(10.dp))
                        .onFocusChanged { focused = it.isFocused }
                        .then(if (isFirst) Modifier.focusRequester(firstFocus) else Modifier)
                        .focusable().clickable { action() }
                        .padding(horizontal = 12.dp, vertical = 10.dp)) }
            item(if (effectiveType(e) == "image") "Ver imagen" else "Reproducir") { onPlay() }
            if (effectiveType(e) in listOf("video", "audio"))
                item("Reproducir en reproductor externo") { onExternal() }
            item("Descargar") { run("Descargando…") { val dir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                "Descargado en " + Service.downloadEntry(ctx, channel.chatId, e, dir) { }.absolutePath }; onClose() }
            val cached = offlineFile(ctx, e)
            if (cached.isFile && cached.length() > 0)
                item("✓ En caché (offline) · Borrar de caché") {
                    cached.delete(); run("Caché…") { "Borrado de la caché offline" }; onClose() }
            else item("Guardar en caché (offline)") {
                run("Guardando en caché para offline…") {
                    val f = Service.downloadEntry(ctx, channel.chatId, e,
                        File(ctx.cacheDir, "offline-tmp")) { }
                    f.copyTo(cached, overwrite = true); f.delete()
                    "Guardado en caché: se puede reproducir sin conexión" }; onClose() }
            item("Compartir") { run("Preparando…") { val dir = File(ctx.cacheDir, "share")
                val f = Service.downloadEntry(ctx, channel.chatId, e, dir) { }
                val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                val intent = Intent(Intent.ACTION_SEND).setType(e.mimeType ?: "*/*").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                ctx.startActivity(Intent.createChooser(intent, "Compartir")); "Compartiendo" }; onClose() }
            if (onReorder != null) item("Reordenar carátulas") { onReorder() }
            item("Cambiar título") { rename = true }
            if (coverSecond != null && effectiveType(e) == "video")
                item("🎬 Usar fotograma actual como portada (${fmtDur(coverSecond)})") {
                    run("Capturando fotograma actual…") {
                        applyCoverAtSecond(coverSecond)
                        "Portada cambiada al fotograma actual " +
                            "(${fmtDur(coverSecond)}) y guardada en wdcat" }
                    onChanged(); onClose() }
            item("🖼 Cambiar portada") { coverDialog = true }
            item("Descargar previsualización") { run("Buscando previsualización…") {
                if (Service.fetchPreview(ctx, channel.chatId, e)) { Service.pushCatalog(ctx, channel.chatId, cat); "Previsualización guardada" }
                else "No se pudo obtener la previsualización" }; onClose() }
            item(if (e.favorite) "★ Quitar de favoritos" else "★ Favorito") { e.favorite = !e.favorite
                run("Guardando…") { Service.pushCatalog(ctx, channel.chatId, cat); "Favorito actualizado" }; onClose() }
            cat.playlists.forEach { p -> item("Añadir a lista: ${p.name}") {
                if (e.id !in p.entryIds) p.entryIds.add(e.id); if (p.id !in e.playlists) e.playlists.add(p.id)
                run("Guardando…") { Service.pushCatalog(ctx, channel.chatId, cat); "Añadido a ${p.name}" }; onClose() } }
            val groupKey = multimediaGroups(cat.entries)
                .firstOrNull { g -> g.members.any { it.id == e.id } && g.content.size > 1 }?.key
                ?: e.groupId
            if (groupKey != null) item("Descargar grupo") { run("Descargando grupo…") {
                "Grupo en " + Service.downloadGroup(ctx, channel.chatId, cat, groupKey) { }.absolutePath }; onClose() }
            item("Etiquetas y texto") { tags = true }
            item("Eliminar historial desde aquí hasta el principio del wdcat") { truncateConfirm = true }
            item("Eliminar") { run("Eliminando…") { val (ok, fail) = Service.deleteEntries(ctx, channel.chatId, cat, setOf(e.id))
                if (ok > 0) "Eliminado" else "No se pudo eliminar" }; onClose() }
        } },
        confirmButton = { TextButton(onClick = onClose) { Text("Cerrar") } })
}

@Composable
private fun CoverChoice(group: MultimediaGroup, label: String,
                        current: Boolean, onClick: () -> Unit) {
    var focused by remember(group.key) { mutableStateOf(false) }
    Column(Modifier.width(108.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (current) Color(0xFF1B3A5F) else Card)
            .border(if (focused) 3.dp else if (current) 2.dp else 0.dp,
                if (focused) Color.White else Accent, RoundedCornerShape(12.dp))
            .onFocusChanged { focused = it.isFocused }
            .focusable().clickable { onClick() }.padding(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
        Cover(group.head, group.title,
            Modifier.fillMaxWidth().aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(8.dp)), preferNormal = true)
        Text(label, color = if (current) Color.White else Muted,
            fontSize = 12.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 6.dp))
        Text(group.title, color = OnBg, fontSize = 13.sp, maxLines = 2,
            overflow = TextOverflow.Ellipsis)
        Text("${group.content.size} archivo(s)", color = Muted, fontSize = 12.sp)
    }
}

// «Reordenar carátulas» (Multimedia): si un archivo no se agrupa
// bien, se elige a qué carátula va entre las cinco de la
// izquierda y las cinco de la derecha de la suya. La elección
// queda en la ficha (manualCoverId) y se reconstruye toda la
// biblioteca en el wdcat, para que se vea igual en el resto de
// dispositivos.
@Composable
private fun ReorderCoverDialog(ctx: android.content.Context, channel: Channel,
                               cat: Catalog, initial: Entry?,
                               onClose: () -> Unit,
                               run: (String, () -> String) -> Unit,
                               onChanged: () -> Unit) {
    var selectedId by remember(initial?.id) { mutableStateOf(initial?.id) }
    var query by remember { mutableStateOf("") }
    val content = remember(cat.entries.size, selectedId) {
        seriesOrder(cat.entries).filter { !isCoverImage(it) } }
    val selected = content.find { it.id == selectedId }
    var pendingHead by remember { mutableStateOf<Entry?>(null) }
    var pendingAuto by remember { mutableStateOf(false) }
    fun apply(head: Entry?) {
        val e = selected ?: return
        run("Reconstruyendo la biblioteca en el wdcat…") {
            if (head == null) {
                e.manualCoverId = null; e.manualCoverTitle = null
            } else {
                // Se reescribe todo a partir de la carátula elegida:
                // este archivo va a esa carátula y los siguientes se
                // renumeran siguiendo las carátulas posteriores en
                // orden, cruzando a la siguiente cada vez que en el
                // canal aparece una imagen nueva.
                val ordered = seriesOrder(cat.entries)
                val covers = multimediaGroups(cat.entries)
                    .filter { it.headIsCover }.map { it.head }
                var coverIdx = covers.indexOfFirst { it.id == head.id }
                if (coverIdx < 0) coverIdx = 0
                val startIdx = ordered.indexOfFirst { it.id == e.id }
                var first = true
                for (i in startIdx until ordered.size) {
                    val item = ordered[i]
                    if (isCoverImage(item)) {
                        if (!first) coverIdx++
                        continue
                    }
                    first = false
                    val target = covers.getOrNull(coverIdx) ?: break
                    item.manualCoverId = target.id
                    item.manualCoverTitle = target.title
                }
            }
            val result = rebuildMultimediaLibrary(cat.entries)
            Service.pushCatalog(ctx, channel.chatId, cat)
            val covers = result.groups.count { it.headIsCover }
            if (head == null)
                "«${e.title}» vuelve a la carátula que le toca por orden " +
                "del canal. Biblioteca reconstruida en el wdcat: " +
                "$covers carátula(s), ${cat.entries.size} archivo(s)."
            else "«${e.title}» ahora va en la carátula " +
                "«${cleanEpisodeTitle(head.title).ifEmpty { head.title }}». " +
                "Biblioteca reconstruida en el wdcat: $covers carátula(s), " +
                "${cat.entries.size} archivo(s)."
        }
        onChanged(); onClose()
    }
    AlertDialog(onDismissRequest = onClose,
        title = { Text("Reordenar carátulas") },
        text = { Column(Modifier.heightIn(max = 560.dp)) {
            if (selected == null) {
                Text("Elige el archivo que no está en su carátula. Después " +
                    "verás diez carátulas a la izquierda y diez a la " +
                    "derecha para decir a cuál va.", color = Muted)
                RoundedField(query, { query = it },
                    Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    placeholder = { Text("Buscar archivo") })
                val shown = content.filter { query.isBlank() ||
                    it.title.lowercase().contains(query.lowercase()) }
                if (shown.isEmpty())
                    Text("No hay archivos que reordenar en este canal.", color = Muted)
                LazyColumn(Modifier.heightIn(max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(shown, key = { it.id }) { e ->
                        Row(Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp)).background(Card)
                                .focusable().clickable { selectedId = e.id }
                                .padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                            Cover(e, e.title, Modifier.width(54.dp).aspectRatio(2f / 3f)
                                .clip(RoundedCornerShape(8.dp)))
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(e.title, color = OnBg, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis)
                                Text(e.groupTitle?.let { "Ahora en: $it" } ?: "",
                                    color = Muted, fontSize = 13.sp)
                            }
                        }
                    }
                }
            } else {
                val (candidates, anchor) = coverCandidates(cat.entries, selected)
                val start = maxOf(0, anchor - 10)
                Text("Archivo: ${selected.title}", color = OnBg,
                    fontWeight = FontWeight.Bold, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                Text("Carátulas anteriores y posteriores a este archivo: " +
                    "diez a la izquierda y diez a la derecha. Toca la " +
                    "carátula a la que va y confirma: se reescribirá " +
                    "todo a partir de esa carátula.",
                    color = Muted, modifier = Modifier.padding(vertical = 8.dp))
                if (candidates.isEmpty())
                    Text("Este canal aún no tiene carátulas (imágenes) " +
                        "entre las que elegir.", color = Muted)
                else Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    candidates.forEachIndexed { i, group ->
                        val global = start + i
                        CoverChoice(group, when {
                            global < anchor -> "← ${anchor - global}"
                            global > anchor -> "${global - anchor} →"
                            else -> "Su carátula ahora"
                        }, global == anchor) { pendingHead = group.head }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Automática (orden del canal)") { pendingAuto = true }
                    Pill("Elegir otro archivo") { selectedId = null }
                }
            }
        } },
        confirmButton = { TextButton(onClick = onClose) { Text("Cerrar") } })
    if (pendingHead != null || pendingAuto) {
        val head = pendingHead
        AlertDialog(onDismissRequest = { pendingHead = null; pendingAuto = false },
            title = { Text("Confirmar reordenación") },
            text = { Text(
                if (head == null)
                    "«${selected?.title}» volverá a la carátula que le toca por orden del canal. ¿Seguro?"
                else "«${selected?.title}» irá a la carátula " +
                    "«${cleanEpisodeTitle(head.title).ifEmpty { head.title }}» y se " +
                    "reescribirá todo a partir de esa carátula, renumerando los " +
                    "archivos siguientes según las carátulas posteriores. ¿Seguro?",
                color = Muted) },
            confirmButton = { TextButton(onClick = {
                pendingHead = null; pendingAuto = false; apply(head)
            }) { Text("Sí, reordenar") } },
            dismissButton = { TextButton(onClick = {
                pendingHead = null; pendingAuto = false
            }) { Text("Cancelar") } })
    }
}

@Composable
private fun ImageScreen(channel: Channel, entry: Entry, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var bmp by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var status by remember { mutableStateOf("Cargando imagen…") }
    LaunchedEffect(entry.id) {
        try { val f = withContext(Dispatchers.IO) {
                if (!Td.ensure(ctx)) throw Exception("Sin sesión de Telegram")
                Service.downloadEntry(ctx, channel.chatId, entry, File(ctx.cacheDir, "img")) { } }
            bmp = BitmapFactory.decodeFile(f.absolutePath); status = if (bmp == null) "No se pudo mostrar la imagen" else ""
        } catch (e: Exception) { status = "Error: ${e.message}" }
    }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill("‹ Volver") { onBack() }; Spacer(Modifier.width(12.dp))
            Text(entry.title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        if (status.isNotEmpty()) Text(status, color = Muted, modifier = Modifier.padding(12.dp))
        if (bmp != null) Image(bmp!!.asImageBitmap(), entry.title,
            Modifier.fillMaxWidth().weight(1f), contentScale = ContentScale.Fit)
        else Cover(entry, entry.title, Modifier.fillMaxWidth().weight(1f), preferNormal = true)
    }
}

private fun codecLabel(f: Format?): String {
    if (f == null) return "desconocido"
    val name = when (f.sampleMimeType) {
        "video/hevc" -> "HEVC/H.265"
        "video/avc" -> "H.264"
        "video/av01" -> "AV1"
        "video/x-vnd.on2.vp9" -> "VP9"
        "video/x-vnd.on2.vp8" -> "VP8"
        "video/dolby-vision" -> "Dolby Vision"
        "video/mpeg2" -> "MPEG-2"
        "video/mp4v-es" -> "MPEG-4"
        else -> f.sampleMimeType ?: "desconocido"
    }
    val codecs = f.codecs ?: ""
    val profile = when {
        codecs.startsWith("hvc1.2") || codecs.startsWith("hev1.2") ->
            " Main 10 (10 bits)"
        codecs.startsWith("dvhe") || codecs.startsWith("dvh1") ||
            codecs.startsWith("dvav") -> " Dolby Vision"
        else -> ""
    }
    val size = if (f.width > 0 && f.height > 0) " ${f.width}×${f.height}" else ""
    val fps = if (f.frameRate > 0) " ${f.frameRate.toInt()} fps" else ""
    val raw = if (codecs.isNotEmpty()) " ($codecs)" else ""
    return "$name$profile$size$fps$raw"
}

// --- Pistas de audio y subtítulos (archivos multiidioma) ---
// Reproductor estándar de Media3 1.5.1, como wdmedia-Android
// (que reproduce perfecto también en Fire TV): renderers de
// serie con fallback de decodificador, PlayerView por defecto
// en FIT y buffer por defecto. El cierre al dar reproducir en
// 1.0.19 era setWakeMode(WAKE_MODE_NETWORK) sin permiso
// WAKE_LOCK (SecurityException al crear el player; corregido en
// el manifiesto). La extensión FFmpeg de Jellyfin que esa
// versión prefería en Fire TV se retira igualmente: no está en
// wdmedia, es código nativo extra y sin ella el audio no
// soportado avisa y ofrece el reproductor externo en vez de
// arriesgar otro cierre.
// Si la pista de audio elegida no es soportada y hay otra
// compatible (AAC/MP3/Opus…), se cambia sola a la compatible;
// si no hay ninguna, aviso visible en español y botón de
// reproductor externo, nunca cierre silencioso.
private fun langName(code: String?): String {
    if (code.isNullOrBlank() || code == "und") return "Idioma sin indicar"
    val name = try { java.util.Locale.forLanguageTag(code)
        .getDisplayLanguage(java.util.Locale("es")) } catch (e: Exception) { "" }
    return if (name.isBlank() || name == code) code.uppercase()
        else name.replaceFirstChar { it.uppercase() }
}
private fun audioCodecName(mime: String?): String = when (mime) {
    "audio/ac3" -> "AC-3 (Dolby Digital)"; "audio/eac3" -> "E-AC-3 (Dolby Digital Plus)"
    "audio/eac3-joc" -> "E-AC-3 Atmos"; "audio/vnd.dts" -> "DTS"
    "audio/vnd.dts.hd" -> "DTS-HD"; "audio/true-hd" -> "Dolby TrueHD"
    "audio/mp4a-latm", "audio/aac" -> "AAC"; "audio/mpeg" -> "MP3"
    "audio/opus" -> "Opus"; "audio/vorbis" -> "Vorbis"; "audio/flac" -> "FLAC"
    "audio/alac" -> "ALAC"; "audio/raw" -> "PCM"; else -> mime ?: "audio"
}
private fun trackLabel(f: Format, index: Int, isAudio: Boolean): String {
    val parts = mutableListOf<String>()
    parts.add(f.label?.takeIf { it.isNotBlank() } ?: langName(f.language))
    if (f.label != null && f.language != null) parts.add(langName(f.language))
    if (isAudio) {
        parts.add(audioCodecName(f.sampleMimeType))
        if (f.channelCount > 0) parts.add(
            if (f.channelCount == 1) "mono" else if (f.channelCount == 2) "estéreo"
            else "${f.channelCount - 1}.1")
    } else if (!f.sampleMimeType.isNullOrBlank()) parts.add(f.sampleMimeType!!)
    if (f.bitrate > 0) parts.add("${f.bitrate / 1000} kbps")
    if (f.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0) parts.add("por defecto")
    if (f.selectionFlags and C.SELECTION_FLAG_FORCED != 0) parts.add("forzados")
    return "${index + 1}. " + parts.joinToString(" · ")
}
private fun trackKey(f: Format): String =
    listOf(f.language ?: "", f.label ?: "", f.sampleMimeType ?: "",
        f.channelCount.toString()).joinToString("|")
private val compatibleAudio = setOf("audio/mp4a-latm", "audio/aac", "audio/mpeg",
    "audio/opus", "audio/vorbis", "audio/flac", "audio/raw", "audio/alac")

@Composable
private fun TrackRow(label: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .background(if (selected || focused) Accent else Card)
        .border(if (focused) 3.dp else 1.dp, if (focused) Color.White else Muted,
            RoundedCornerShape(12.dp))
        .onFocusChanged { focused = it.isFocused }.focusable().clickable { onClick() }
        .padding(horizontal = 14.dp, vertical = 12.dp)) {
        Text((if (selected) "✓ " else "") + label, color = Color.White, fontSize = 16.sp)
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun PlayerScreen(channel: Channel, cat: Catalog, entry: Entry, tv: Boolean, fireTv: Boolean, onBack: () -> Unit, onNext: () -> Unit) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf("") }
    var buffering by remember { mutableStateOf(true) }
    var ready by remember { mutableStateOf(Td.ready) }
    var status by remember(entry.id) { mutableStateOf("") }
    var codecInfo by remember(entry.id) { mutableStateOf("") }
    var currentPlayer by remember(entry.id) { mutableStateOf<ExoPlayer?>(null) }
    // Pistas disponibles y menú de audio/subtítulos abierto.
    val tracksState = remember(entry.id) { mutableStateOf<Tracks?>(null) }
    val audioInfoState = remember(entry.id) { mutableStateOf("") }
    val savedAppliedState = remember(entry.id) { mutableStateOf(false) }
    var trackMenu by remember(entry.id) { mutableStateOf("") }
    var speed by remember(entry.id) { mutableStateOf(
        Store.get(ctx, "playback_speed", "1").toFloatOrNull()
            ?.takeIf { it in PLAYBACK_SPEEDS } ?: 1f) }
    var speedMenu by remember(entry.id) { mutableStateOf(false) }
    // Motor interno: VLC (libVLC integrada) por defecto en Fire
    // TV, donde el audio multicanal no sonaba con ExoPlayer; en
    // el resto ExoPlayer. Se puede cambiar con el botón Motor y
    // queda recordado.
    var engine by remember(entry.id) { mutableStateOf(
        Store.get(ctx, "player_engine", if (fireTv) "vlc" else "exo")) }
    var vlcUrl by remember(entry.id) { mutableStateOf<String?>(null) }
    var vlcAudioTick by remember(entry.id) { mutableStateOf(0) }
    var vlcSubtitleTick by remember(entry.id) { mutableStateOf(0) }
    var vlcSeekTick by remember(entry.id) { mutableStateOf(0) }
    var vlcSeekTarget by remember(entry.id) { mutableStateOf(0L) }
    var progressPos by remember(entry.id) { mutableStateOf(entry.positionSec) }
    var progressDur by remember(entry.id) { mutableStateOf(entry.durationSec) }
    var minuteDialog by remember(entry.id) { mutableStateOf(false) }
    var minuteText by remember(entry.id) { mutableStateOf("") }
    // El aviso de estado (p. ej. "VLC interno · Audio: ...") se
    // oculta solo a los 3 segundos: no debe quedarse sobre la
    // película.
    LaunchedEffect(status) {
        if (status.isNotEmpty()) { delay(3000); status = "" }
    }
    // Mientras el reproductor está abierto, la pantalla no se
    // apaga ni salta el protector de pantalla del Fire TV,
    // aunque no se toque el mando.
    DisposableEffect(Unit) {
        val window = (ctx as? android.app.Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    // Poda periódica de la caché mientras se reproduce.
    LaunchedEffect(entry.id) {
        while (true) {
            withContext(Dispatchers.IO) { Td.pruneCache(ctx) }
            delay(60_000)
        }
    }
    LaunchedEffect(entry.id, ready, engine) {
        if (engine != "exo" && ready && vlcUrl == null) {
            val cached = offlineFile(ctx, entry)
            val (uri, problem) = if (cached.isFile && cached.length() > 0)
                Uri.fromFile(cached) to null
            else withContext(Dispatchers.IO) {
                ExternalPlayer.serveUrl(ctx, channel, entry) }
            if (uri != null) vlcUrl = uri.toString()
            else { error = problem ?: "No se pudo preparar el reproductor interno."
                buffering = false }
        }
    }
    var reorder by remember(entry.id) { mutableStateOf(false) }
    // Controles sobre el vídeo a pantalla completa: audio y
    // subtítulos arriba a la izquierda, ✕ y ⋮ arriba a la
    // derecha. Se muestran al empezar a reproducir (y al tocar
    // o pulsar el mando, cuando el controlador se muestra) y
    // se ocultan pasados 3 segundos.
    var controlsVisible by remember(entry.id) { mutableStateOf(true) }
    var fileMenu by remember(entry.id) { mutableStateOf(false) }
    var controlsTick by remember(entry.id) { mutableStateOf(0) }
    var titleTick by remember(entry.id) { mutableStateOf(0) }
    // En TV/Fire TV siempre a pantalla completa en horizontal; en
    // móvil con cabecera y botón ⛶ para pasar a pantalla completa.
    var fullscreen by remember { mutableStateOf(tv) }
    BackHandler { if (fullscreen && !tv) fullscreen = false else onBack() }
    // Al entrar en pantalla completa y al empezar a reproducir
    // se muestran; pasados 3 segundos se ocultan. Con un menú
    // abierto o cargando quedan visibles.
    // Controles y línea de tiempo visibles 3 segundos y luego
    // invisibles sobre la película; cualquier tecla del mando
    // (o toque) los vuelve a mostrar otros 3 segundos.
    LaunchedEffect(fullscreen, buffering, trackMenu, fileMenu, speedMenu,
            minuteDialog, entry.id, controlsTick) {
        controlsVisible = true
        if (!buffering && trackMenu.isEmpty() && !fileMenu && !speedMenu &&
            !minuteDialog) {
            kotlinx.coroutines.delay(3000)
            if (trackMenu.isEmpty() && !fileMenu && !speedMenu && !minuteDialog)
                controlsVisible = false
        }
    }
    // Inmersivo de raíz: al girar a horizontal el sistema restaura
    // las barras y el efecto no se reaplicaba solo, por eso se
    // veían cortinilla y navegación. Ahora se aplica al entrar,
    // tras la rotación (post y retardos), al volver a primer plano
    // y cada vez que las barras reaparezcan, con WindowInsets y
    // además los flags clásicos para TV/OEM.
    val fullscreenState = rememberUpdatedState(fullscreen)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(fullscreen, lifecycleOwner) {
        val act = ctx as? Activity
        fun applyImmersive() {
            val a = act ?: return
            if (!fullscreenState.value) return
            a.window?.let { w ->
                WindowCompat.setDecorFitsSystemWindows(w, false)
                if (Build.VERSION.SDK_INT >= 28)
                    w.attributes = w.attributes.apply {
                        layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
                @Suppress("DEPRECATION")
                w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                @Suppress("DEPRECATION")
                w.decorView.systemUiVisibility =
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                WindowCompat.getInsetsController(w, w.decorView).apply {
                    hide(WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior =
                        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
        }
        fun clearImmersive() {
            val a = act ?: return
            a.window?.let { w ->
                @Suppress("DEPRECATION")
                w.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                @Suppress("DEPRECATION")
                w.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                WindowCompat.setDecorFitsSystemWindows(w, true)
                WindowCompat.getInsetsController(w, w.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                applyImmersive()
                act?.window?.decorView?.postDelayed({ applyImmersive() }, 350)
            }
        }
        if (fullscreen) {
            act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            applyImmersive()
            act?.window?.decorView?.post { applyImmersive() }
            act?.window?.decorView?.postDelayed({ applyImmersive() }, 350)
            act?.window?.decorView?.postDelayed({ applyImmersive() }, 900)
            // Si las barras reaparecen (rotación, foco del mando,
            // controles), se vuelven a ocultar solas.
            act?.window?.decorView?.setOnApplyWindowInsetsListener { v, insets ->
                if (fullscreenState.value) v.postDelayed({ applyImmersive() }, 120)
                insets
            }
            lifecycleOwner.lifecycle.addObserver(observer)
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            act?.window?.decorView?.setOnApplyWindowInsetsListener(null)
            if (!fullscreenState.value) {
                if (!tv) act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                clearImmersive()
            }
        }
    }
    // Al salir del reproductor, barras y orientación restauradas
    // siempre, aunque se salga desde pantalla completa.
    DisposableEffect(Unit) {
        onDispose {
            val act = ctx as? Activity
            if (!tv) act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            act?.window?.let { w ->
                @Suppress("DEPRECATION")
                w.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                @Suppress("DEPRECATION")
                w.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                WindowCompat.setDecorFitsSystemWindows(w, true)
                WindowCompat.getInsetsController(w, w.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
    LaunchedEffect(entry.id) {
        if (!ready) { ready = withContext(Dispatchers.IO) { Td.ensure(ctx, 30_000) }
            if (!ready) { error = "Sin sesión de Telegram: inicia sesión en Ajustes para reproducir."; buffering = false } }
    }
    val player = remember(entry.id, ready, engine) {
        if (!ready || engine != "exo") null else try {
            // Como wdmedia-Android: DefaultRenderersFactory de
            // serie, fallback de decodificador y buffer por
            // defecto. Extensiones apagadas: el decoder FFmpeg de
            // Media3 (1.0.30) cerraba la app en Fire TV; el audio
            // que el hardware no decodifica lo reproduce el motor
            // VLC interno (libVLC integrada, ver VlcPlayer.kt).
            val builder = ExoPlayer.Builder(ctx)
            builder.setRenderersFactory(DefaultRenderersFactory(ctx)
                .setEnableDecoderFallback(true)
                .setExtensionRendererMode(
                    DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF))
            // Idioma preferido recordado (defecto español) y
            // subtítulos según la última elección; sin tunneling.
            builder.setTrackSelector(DefaultTrackSelector(ctx).apply {
                setParameters(buildUponParameters()
                    .setPreferredAudioLanguage(
                        Store.get(ctx, "pref_audio_lang", "es").ifEmpty { "es" })
                    .apply {
                        val tl = Store.get(ctx, "pref_text_lang")
                        if (tl == "off") setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        else if (tl.isNotEmpty()) setPreferredTextLanguage(tl)
                    }
                    .setTunnelingEnabled(false).build())
            })
            // WAKE_MODE_NETWORK como wdmedia, con su permiso
            // WAKE_LOCK en el manifiesto: en 1.0.19 faltaba el
            // permiso y esto lanzaba SecurityException al crear
            // el player (cierre al dar reproducir).
            builder.setWakeMode(C.WAKE_MODE_NETWORK)
            // AudioAttributes como wdmedia-Android (USAGE_MEDIA /
            // MOVIE y foco de audio gestionado por el player).
            builder.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(), true)
            builder.build().apply {
                if (entry.parts.isEmpty() && entry.originalMessageId == 0L) {
                    error = "Este archivo no tiene trozos en Telegram en su ficha del wdcat: " +
                        "sincroniza el canal o vuelve a subirlo."
                    buffering = false
                }
                val reader = EntryReader(channel.chatId, entry, Store.effectivePassword(ctx, channel.chatId),
                    Store.effectivePassword2(ctx, channel.chatId))
                if (reader.plainSize <= 0) {
                    error = "Este archivo figura con tamaño cero en el wdcat y no se puede " +
                        "reproducir: sincroniza el canal o vuelve a subirlo."
                    buffering = false
                }
                val factory = EntryDataSource.Factory(reader)
                // Solo MIME de vídeo/audio conocidos: un
                // application/octet-stream guardado en la ficha
                // impediría que el extractor reconociera el archivo.
                val known = entry.mimeType?.takeIf {
                    it.startsWith("video/") || it.startsWith("audio/") }
                val fileName = entry.parts.firstOrNull()?.remoteName ?: entry.title
                val mime = known ?: when (fileName.substringAfterLast('.', "").lowercase()) {
                    "mp4", "m4v", "mov" -> MimeTypes.VIDEO_MP4; "webm" -> MimeTypes.VIDEO_WEBM
                    "mkv" -> MimeTypes.VIDEO_MATROSKA; "mp3" -> MimeTypes.AUDIO_MPEG
                    "flac" -> MimeTypes.AUDIO_FLAC; "ogg", "opus" -> MimeTypes.AUDIO_OGG
                    "m4a", "aac" -> MimeTypes.AUDIO_AAC; "wav" -> MimeTypes.AUDIO_WAV
                    "ts", "m2ts", "mts" -> MimeTypes.VIDEO_MP2T
                    "avi" -> "video/x-msvideo"; "mpg", "mpeg" -> "video/mpeg"
                    "wmv" -> "video/x-ms-wmv"; "flv" -> "video/x-flv"
                    "3gp", "3g2" -> "video/3gpp"; else -> null }
                val item = MediaItem.Builder().setUri(Uri.parse("mediatel://${entry.id}"))
                    .apply { if (mime != null) setMimeType(mime) }.build()
                setPlaybackSpeed(speed)
                setMediaSource(ProgressiveMediaSource.Factory(factory).createMediaSource(item)); prepare()
                if (entry.positionSec > 5 &&
                    (entry.durationSec <= 0 || entry.positionSec < entry.durationSec - 5))
                    seekTo(entry.positionSec * 1000)
                playWhenReady = true
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        buffering = state == Player.STATE_BUFFERING
                        if (state == Player.STATE_ENDED) onNext()
                    }
                    override fun onRenderedFirstFrame() { status = "" }
                    override fun onTracksChanged(tracks: Tracks) {
                      try {
                        tracksState.value = tracks
                        val playerRef = this@apply
                        // Elección guardada para este archivo (o
                        // subtítulos desactivados): se aplica una
                        // vez al conocer las pistas.
                        if (!savedAppliedState.value) {
                            savedAppliedState.value = true
                            try {
                                val savedAudio = Store.get(ctx, "track_audio_" + entry.id)
                                val savedText = Store.get(ctx, "track_text_" + entry.id)
                                var params = playerRef.trackSelectionParameters.buildUpon()
                                var changed = false
                                if (savedAudio.isNotEmpty()) {
                                    val hit = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                                        .firstNotNullOfOrNull { g ->
                                            (0 until g.length).firstOrNull {
                                                g.isTrackSupported(it) &&
                                                trackKey(g.getTrackFormat(it)) == savedAudio }
                                                ?.let { g to it } }
                                    if (hit != null) { params = params
                                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                                        .setOverrideForType(TrackSelectionOverride(
                                            hit.first.mediaTrackGroup, hit.second))
                                        changed = true }
                                }
                                if (savedText == "off") {
                                    params = params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                    changed = true
                                } else if (savedText.isNotEmpty()) {
                                    val hit = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
                                        .firstNotNullOfOrNull { g ->
                                            (0 until g.length).firstOrNull {
                                                g.isTrackSupported(it) &&
                                                trackKey(g.getTrackFormat(it)) == savedText }
                                                ?.let { g to it } }
                                    if (hit != null) { params = params
                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                        .setOverrideForType(TrackSelectionOverride(
                                            hit.first.mediaTrackGroup, hit.second))
                                        changed = true }
                                }
                                if (changed) playerRef.trackSelectionParameters = params.build()
                            } catch (x: Exception) { }
                        }
                        // Diagnóstico de audio y fallback a pista
                        // compatible si la elegida no es soportada o
                        // no se ha seleccionado ninguna habiendo audio.
                        val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                        val selectedAudio = audioGroups.firstNotNullOfOrNull { g ->
                            (0 until g.length).firstOrNull { g.isTrackSelected(it) }
                                ?.let { Triple(g, it, g.getTrackFormat(it)) } }
                        audioInfoState.value = selectedAudio?.let {
                            trackLabel(it.third, it.second, true)
                        } ?: if (audioGroups.isEmpty()) "Este archivo no trae pista de audio"
                            else "Sin pista de audio seleccionada"
                        val selectedUnsupported = selectedAudio != null &&
                            !selectedAudio.first.isTrackSupported(selectedAudio.second)
                        if (audioGroups.isNotEmpty() &&
                            (selectedAudio == null || selectedUnsupported)) {
                            val prefLang = Store.get(ctx, "pref_audio_lang", "es")
                            val candidates = audioGroups.flatMap { g ->
                                (0 until g.length).map { Triple(g, it, g.getTrackFormat(it)) } }
                                .filter { it.first.isTrackSupported(it.second) }
                                .sortedWith(compareByDescending<Triple<Tracks.Group, Int, Format>> {
                                    (if (it.third.language == prefLang) 2 else 0) +
                                    (if (it.third.sampleMimeType in compatibleAudio) 1 else 0) })
                            val best = candidates.firstOrNull()
                            if (best != null && (selectedAudio == null ||
                                    best.first != selectedAudio.first ||
                                    best.second != selectedAudio.second)) {
                                try {
                                    playerRef.trackSelectionParameters =
                                        playerRef.trackSelectionParameters.buildUpon()
                                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                                            .setOverrideForType(TrackSelectionOverride(
                                                best.first.mediaTrackGroup, best.second))
                                            .build()
                                    status = "Audio cambiado a una pista compatible: " +
                                        trackLabel(best.third, best.second, true)
                                } catch (x: Exception) { }
                            } else if (selectedAudio == null) {
                                status = "Este dispositivo no puede decodificar el audio de " +
                                    "este archivo y no hay otra pista compatible: se ve sin " +
                                    "sonido; prueba el reproductor externo."
                            }
                        }
                        val videoGroups = tracks.groups
                            .filter { it.type == C.TRACK_TYPE_VIDEO }
                        if (videoGroups.isNotEmpty()) {
                            val selected = videoGroups.firstNotNullOfOrNull { g ->
                                (0 until g.length).firstOrNull { g.isTrackSelected(it) }
                                    ?.let { g.getTrackFormat(it) } }
                            codecInfo = codecLabel(selected ?: videoGroups[0]
                                .getTrackFormat(0))
                            if (selected == null && effectiveType(entry) == "video" &&
                                videoGroups.none { g -> (0 until g.length)
                                    .any { g.isTrackSupported(it) } }) {
                                error = "Este dispositivo no puede reproducir el vídeo " +
                                    "de este archivo: códec ${codecInfo}. El contenedor " +
                                    "(${(entry.parts.firstOrNull()?.remoteName ?: entry.title)
                                        .substringAfterLast('.', "desconocido").uppercase()}) se lee, " +
                                    "pero ese códec/perfil no lo decodifica este aparato. " +
                                    "Prueba el reproductor externo o convierte el vídeo a " +
                                    "H.264 o HEVC compatible."
                                buffering = false
                            }
                        }
                      } catch (x: Exception) {
                        status = "No se pudieron leer las pistas de este archivo: ${x.message}"
                      }
                    }
                    override fun onPlayerError(e: PlaybackException) {
                        buffering = false; status = ""
                        error = "No se pudo reproducir: ${e.message ?: e.errorCodeName}." +
                            if (codecInfo.isNotEmpty())
                                " Códec del vídeo: $codecInfo." else "" +
                            " Prueba el reproductor externo, Descargar desde la " +
                            "pulsación larga, o revisa la contraseña de cifrado " +
                            "si está cifrado."
                    }
                })
            }
        } catch (x: Exception) {
            error = "No se pudo iniciar el reproductor: ${x.message}. " +
                "Prueba el reproductor externo o Descargar el archivo."
            buffering = false
            null
        }
    }
    DisposableEffect(entry.id, ready) {
        currentPlayer = player
        onDispose {
            val p = player ?: return@onDispose
            if (currentPlayer == p) currentPlayer = null
            val pos = p.currentPosition / 1000; val dur = p.duration / 1000
            entry.positionSec = if (dur > 0 && pos >= dur - 5) 0 else pos
            // Último reproducido para Continuar/Vistos del grupo.
            if (pos > 0) entry.lastPlayedAt = Service.nowIso()
            if (dur > 0) entry.durationSec = dur
            p.release()
            scope.launch(Dispatchers.IO) { try { Store.saveCatalog(ctx, channel.chatId, cat)
                    if (Td.ready) Service.pushCatalog(ctx, channel.chatId, cat) } catch (e: Exception) { } }
        }
    }
    // Elegir pista: se recuerda por archivo y como idioma
    // preferido para los siguientes.
    fun selectAudio(group: Tracks.Group, index: Int) {
        val p = currentPlayer ?: player ?: return
        if (index !in 0 until group.length || !group.isTrackSupported(index)) {
            status = "Esa pista de audio no es soportada en este dispositivo."
            trackMenu = ""; return
        }
        try {
            val f = group.getTrackFormat(index)
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
                .apply { f.language?.takeIf { it.isNotBlank() && it != "und" }
                    ?.let { setPreferredAudioLanguage(it) } }
                .build()
            Store.put(ctx, "track_audio_" + entry.id, trackKey(f))
            f.language?.takeIf { it.isNotBlank() && it != "und" }
                ?.let { Store.put(ctx, "pref_audio_lang", it) }
            status = "Audio: " + trackLabel(f, index, true)
        } catch (x: Exception) {
            status = "No se pudo cambiar la pista de audio: ${x.message}"
        }
        trackMenu = ""
    }
    fun selectText(group: Tracks.Group?, index: Int) {
        val p = currentPlayer ?: player ?: return
        if (group != null && (index !in 0 until group.length ||
                !group.isTrackSupported(index))) {
            status = "Esa pista de subtítulos no es soportada en este dispositivo."
            trackMenu = ""; return
        }
        try {
            if (group == null) {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                Store.put(ctx, "track_text_" + entry.id, "off")
                Store.put(ctx, "pref_text_lang", "off")
                status = "Subtítulos desactivados"
            } else {
                val f = group.getTrackFormat(index)
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
                    .apply { f.language?.takeIf { it.isNotBlank() && it != "und" }
                        ?.let { setPreferredTextLanguage(it) } }
                    .build()
                Store.put(ctx, "track_text_" + entry.id, trackKey(f))
                f.language?.takeIf { it.isNotBlank() && it != "und" }
                    ?.let { Store.put(ctx, "pref_text_lang", it) }
                status = "Subtítulos: " + trackLabel(f, index, false)
            }
        } catch (x: Exception) {
            status = "No se pudieron cambiar los subtítulos: ${x.message}"
        }
        trackMenu = ""
    }
    Column(Modifier.fillMaxSize().background(Color.Black)
        .onPreviewKeyEvent { controlsVisible = true; controlsTick++; false }) {
        if (!fullscreen) Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill("‹ Volver") { onBack() }; Spacer(Modifier.width(12.dp))
            Text(remember(entry.id, titleTick) { entry.title },
                color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Pill("Siguiente") { onNext() }; Spacer(Modifier.width(8.dp))
            TopIcon("⛶", "Pantalla completa") { fullscreen = true }
        }
        if (error.isNotEmpty()) Column(Modifier.padding(12.dp)) {
            Text(error, color = Color(0xFFFF8A80))
            if (effectiveType(entry) in listOf("video", "audio")) {
                Spacer(Modifier.height(10.dp))
                Pill("Abrir con reproductor externo") {
                    val problem = ExternalPlayer.play(ctx, channel, entry)
                    if (problem != null) error = problem
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (effectiveType(entry) == "audio" && !fullscreen)
                Cover(entry, entry.title, Modifier.fillMaxSize(), preferNormal = true)
            if (engine == "vlc" && vlcUrl != null) key(entry.id, vlcUrl) {
                VlcPlayerView(
                    url = vlcUrl!!,
                    startSec = entry.positionSec,
                    audioCycleTick = vlcAudioTick,
                    subtitleCycleTick = vlcSubtitleTick,
                    speed = speed,
                    onBuffering = { buffering = it },
                    onStatus = { status = it },
                    onError = { error = it; buffering = false },
                    onEnded = { onNext() },
                    onPosition = { pos, dur ->
                        entry.positionSec = if (dur > 0 && pos >= dur - 5) 0 else pos
                        if (pos > 0) entry.lastPlayedAt = Service.nowIso()
                        if (dur > 0) entry.durationSec = dur
                        scope.launch(Dispatchers.IO) { try {
                            Store.saveCatalog(ctx, channel.chatId, cat)
                            if (Td.ready) Service.pushCatalog(ctx, channel.chatId, cat)
                        } catch (e: Exception) { } }
                    },
                    seekTick = vlcSeekTick,
                    seekTargetSec = vlcSeekTarget,
                    onUserActivity = { controlsVisible = true; controlsTick++ },
                    onProgress = { pos, dur ->
                        if (pos > 0) progressPos = pos
                        if (dur > 0) progressDur = dur },
                    modifier = Modifier.fillMaxSize())
            }
            else if (player != null) key(entry.id) { AndroidView(
                factory = { c ->
                    // PlayerView por defecto, como wdmedia: sin
                    // superficies especiales por dispositivo.
                    PlayerView(c).apply {
                        this.player = player; useController = true
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        controllerShowTimeoutMs = 3000
                        // Tocar el vídeo o pulsar el mando muestra
                        // el controlador: los botones de arriba
                        // vuelven con él y se ocultan a los 3 s.
                        setControllerVisibilityListener(
                            PlayerView.ControllerVisibilityListener { visibility ->
                                if (visibility == View.VISIBLE) {
                                    controlsVisible = true; controlsTick++ }
                            })
                        setShowNextButton(false); setShowPreviousButton(false)
                        setKeepScreenOn(true)
                        if (tv) requestFocus()
                    }
                },
                update = { it.player = player },
                modifier = Modifier.fillMaxSize()) }
            else if (error.isEmpty()) Text("Conectando con Telegram…", color = Muted,
                modifier = Modifier.align(Alignment.Center))
            if (buffering && error.isEmpty()) Column(
                Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Accent)
                Spacer(Modifier.height(10.dp))
                Text("Cargando desde Telegram…", color = Color.White)
            }
            if (status.isNotEmpty() && error.isEmpty()) Text(status,
                color = Color.White, fontSize = 16.sp,
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(16.dp).background(Card, RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp))
            // Línea de tiempo del motor VLC (ExoPlayer ya trae
            // la suya): posición, barra para rebobinar/avanzar
            // y duración total.
            if (engine == "vlc" && error.isEmpty() && progressDur > 0 &&
                controlsVisible) {
                Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .background(Card, RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(fmtDur(progressPos), color = Color.White, fontSize = 14.sp)
                    var scrub by remember(entry.id) { mutableStateOf<Float?>(null) }
                    Slider(
                        value = scrub ?: progressPos.toFloat(),
                        onValueChange = { scrub = it },
                        onValueChangeFinished = {
                            val target = (scrub ?: progressPos.toFloat()).toLong()
                            scrub = null
                            vlcSeekTarget = target; vlcSeekTick++
                            progressPos = target
                        },
                        valueRange = 0f..progressDur.toFloat(),
                        modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
                    Text(fmtDur(progressDur), color = Color.White, fontSize = 14.sp)
                }
            }
            if (minuteDialog) AlertDialog(
                onDismissRequest = { minuteDialog = false },
                title = { Text("Ir a un minuto") },
                text = { Column {
                    Text("Escribe el minuto (por ejemplo 45) y salta " +
                        "directamente a ese punto.", color = Muted)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(minuteText,
                        { minuteText = it.filter { c -> c.isDigit() || c == '.' || c == ':' } },
                        label = { Text("Minuto") }, singleLine = true)
                } },
                confirmButton = { TextButton(onClick = {
                    val parts = minuteText.split(":")
                    val sec = when {
                        parts.size == 2 -> (parts[0].toLongOrNull() ?: 0) * 60 +
                            (parts[1].toLongOrNull() ?: 0)
                        else -> ((minuteText.toDoubleOrNull() ?: 0.0) * 60).toLong()
                    }
                    minuteDialog = false
                    if (sec > 0) {
                        vlcSeekTarget = sec; vlcSeekTick++
                        progressPos = sec
                        status = "Saltando al minuto " + minuteText
                    }
                }) { Text("Saltar") } },
                dismissButton = { TextButton(onClick = { minuteDialog = false }) {
                    Text("Cancelar") } })
            // Pantalla completa: audio y subtítulos arriba a la
            // izquierda; ✕ para cerrar y, a su derecha, ⋮ con
            // las acciones del archivo (favorito, renombrar/
            // editar…) arriba a la derecha. Se muestran al
            // empezar y se ocultan pasados 3 segundos.
            if (fullscreen && controlsVisible) {
                Row(Modifier.align(Alignment.TopEnd).padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TopIcon("✕", if (tv) "Cerrar reproductor"
                        else "Salir de pantalla completa") {
                        if (tv) onBack() else fullscreen = false }
                    TopIcon("⋮", "Acciones del archivo") { fileMenu = true }
                }
            }
            // Selector de pistas: táctil en móvil y con mando en
            // TV/Fire TV (botones enfocables, flechas + OK).
            val knownTracks = tracksState.value
            if ((player != null || engine != "exo") && error.isEmpty() &&
                controlsVisible) {
                Row(Modifier.align(Alignment.TopStart).padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (engine != "exo") {
                        Pill("🎧 Audio") { vlcAudioTick++ }
                        Pill("💬 Subtítulos") { vlcSubtitleTick++ }
                    } else if (knownTracks != null && knownTracks.groups.any {
                            it.type == C.TRACK_TYPE_AUDIO ||
                            it.type == C.TRACK_TYPE_TEXT }) {
                        Pill("🎧 Audio") { trackMenu = "audio" }
                        Pill("💬 Subtítulos") { trackMenu = "text" }
                    }
                    Pill("⏩ " + speedLabel(speed)) { speedMenu = true }
                    if (engine == "vlc")
                        Pill("⏱ Ir a minuto") { minuteText = ""; minuteDialog = true }
                    Pill(if (engine == "vlc") "Motor: VLC" else "Motor: Exo") {
                        engine = if (engine == "vlc") "exo" else "vlc"
                        Store.put(ctx, "player_engine", engine)
                        vlcUrl = null; error = ""; buffering = true
                        status = if (engine == "vlc")
                            "Motor VLC interno (libVLC integrada)"
                            else "Motor ExoPlayer"
                    }
                }
            }
        }
    }
    if (trackMenu.isNotEmpty()) {
        val tracks = tracksState.value
        val isAudio = trackMenu == "audio"
        val groups = tracks?.groups?.filter {
            it.type == if (isAudio) C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT }
            ?: emptyList()
        AlertDialog(onDismissRequest = { trackMenu = "" },
            title = { Text(if (isAudio) "Pista de audio" else "Subtítulos") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                if (isAudio && audioInfoState.value.isNotEmpty()) {
                    Text("Ahora: " + audioInfoState.value, color = Muted, fontSize = 14.sp)
                    Spacer(Modifier.height(10.dp))
                }
                if (!isAudio) TrackRow("Desactivados",
                    groups.none { g -> (0 until g.length).any { g.isTrackSelected(it) } }) {
                    selectText(null, 0) }
                if (groups.isEmpty()) Text(
                    if (isAudio) "Este archivo no trae pista de audio."
                    else "Este archivo no trae subtítulos incrustados.",
                    color = Muted)
                groups.forEach { g ->
                    for (i in 0 until g.length) {
                        val f = g.getTrackFormat(i)
                        TrackRow(trackLabel(f, i, isAudio) +
                            if (!g.isTrackSupported(i)) " · no soportada en este dispositivo" else "",
                            g.isTrackSelected(i)) {
                            if (isAudio) selectAudio(g, i) else selectText(g, i) }
                    }
                }
            } },
            confirmButton = { TextButton(onClick = { trackMenu = "" }) { Text("Cerrar") } })
    }
    if (speedMenu) AlertDialog(onDismissRequest = { speedMenu = false },
        title = { Text("Velocidad de reproducción") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            PLAYBACK_SPEEDS.forEach { value ->
                TrackRow(speedLabel(value), value == speed) {
                    speed = value; speedMenu = false
                    Store.put(ctx, "playback_speed", value.toString())
                    try { (currentPlayer ?: player)?.setPlaybackSpeed(value) }
                    catch (x: Exception) { }
                    status = "Velocidad: " + speedLabel(value)
                }
            }
        } },
        confirmButton = { TextButton(onClick = { speedMenu = false }) {
            Text("Cerrar") } })
    if (reorder) ReorderCoverDialog(ctx, channel, cat, entry,
        onClose = { reorder = false },
        run = { label, block -> scope.launch { status = label
            status = try { withContext(Dispatchers.IO) { block() } }
                catch (x: Exception) { "Error: ${x.message}" }
            titleTick++ } },
        onChanged = { titleTick++ })
    // ⋮ de pantalla completa: mismo menú del archivo que en la
    // galería (favorito, renombrar/editar, portada, etiquetas,
    // descargar, eliminar…), sin salir del reproductor.
    if (fileMenu) EntryMenu(ctx, channel, cat, entry,
        onClose = { fileMenu = false; titleTick++ },
        onPlay = { fileMenu = false },
        onExternal = { fileMenu = false
            val problem = ExternalPlayer.play(ctx, channel, entry)
            if (problem != null) error = problem },
        onChanged = { titleTick++ },
        run = { label, block -> scope.launch { status = label
            status = try { withContext(Dispatchers.IO) { block() } }
                catch (x: Exception) { "Error: ${x.message}" }
            titleTick++ } },
        onReorder = if (normalizeTypeFilter(channel.typeFilter) == "multimedia" &&
            effectiveType(entry) != "image")
            ({ fileMenu = false; reorder = true }) else null,
        // Fotograma actual como portada desde el ⋮ del
        // reproductor: segundo en curso de ExoPlayer o de VLC.
        coverSecond = if (effectiveType(entry) == "video")
            (currentPlayer ?: player)?.currentPosition?.div(1000)
                ?.takeIf { it >= 0 } ?: progressPos else null)
}

@Composable
private fun SettingsScreen(tv: Boolean, onBack: () -> Unit) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var device by remember { mutableStateOf(Store.get(ctx, "device_type", "movil")) }
    var apiId by remember { mutableStateOf(Store.secret(ctx, "api_id")) }
    var apiHash by remember { mutableStateOf(Store.secret(ctx, "api_hash")) }
    var phone by remember { mutableStateOf(Store.secret(ctx, "phone")) }
    var code by remember { mutableStateOf("") }; var password2fa by remember { mutableStateOf("") }
    var botToken by remember { mutableStateOf(Store.secret(ctx, "bot_token")) }
    var encrypt by remember { mutableStateOf(Store.getBool(ctx, "encrypt", true)) }
    var encPass by remember { mutableStateOf(Store.secret(ctx, "encryption_password")) }
    var encPass2 by remember { mutableStateOf(Store.secret(ctx, "encryption_password_2")) }
    // Contraseñas por canal en edición: se guardan al guardar
    // ajustes, no tecla a tecla, para conservar la anterior
    // entera y poder reescribir el cifrado con la nueva.
    val chPassEdits = remember { mutableStateMapOf<Long, String>() }
    val chPass2Edits = remember { mutableStateMapOf<Long, String>() }
    var confirmResyncChannel by remember { mutableStateOf<Channel?>(null) }
    var confirmResyncWdcatChannel by remember { mutableStateOf<Channel?>(null) }
    var chunkMb by remember { mutableStateOf(Store.generalChunkMb(ctx).toString()) }
    var captureSec by remember { mutableStateOf(Store.getInt(ctx, "capture_sec", 30).toString()) }
    var cacheMb by remember { mutableStateOf(Store.getInt(ctx, "cache_limit_mb", 250).toString()) }
    var webdavUrl by remember { mutableStateOf(Store.get(ctx, "webdav_url")) }
    var webdavUser by remember { mutableStateOf(Store.get(ctx, "webdav_user")) }
    var webdavPass by remember { mutableStateOf(Store.secret(ctx, "webdav_password")) }
    var channels by remember { mutableStateOf(Store.channels(ctx)) }
    var chatChoices by remember { mutableStateOf<List<Channel>>(emptyList()) }
    var chatFilter by remember { mutableStateOf("") }
    var chatAllLoaded by remember { mutableStateOf(false) }
    var confirmCreateWdcat by remember { mutableStateOf<Channel?>(null) }
    var confirmDeleteWdcat by remember { mutableStateOf<Channel?>(null) }
    var confirmPlainBackup by remember { mutableStateOf(false) }
    var authTick by remember { mutableStateOf(0) }
    // Mientras se importa, Guardar/Volver no deben pisar lo
    // importado con los campos aún sin refrescar de la pantalla.
    var importing by remember { mutableStateOf(false) }

    fun run(label: String, block: () -> String) { scope.launch { status = label
        try { status = withContext(Dispatchers.IO) { block() } }
        catch (e: Throwable) { status = "Error: ${e.message ?: e.javaClass.simpleName}" }
        finally { authTick++ } } }
    fun saveAll() {
        if (importing) return
        Store.put(ctx, "device_type", device)
        Store.putSecret(ctx, "api_id", apiId.trim()); Store.putSecret(ctx, "api_hash", apiHash.trim())
        Store.putSecret(ctx, "phone", phone.trim()); Store.putSecret(ctx, "bot_token", botToken.trim())
        Store.putBool(ctx, "encrypt", encrypt)
        Store.putSecretCapturingPrev(ctx, "encryption_password",
            "encryption_password_prev", encPass)
        Store.putSecretCapturingPrev(ctx, "encryption_password_2",
            "encryption_password_2_prev", encPass2)
        for ((id, v) in chPassEdits) Store.putSecretCapturingPrev(ctx,
            "channel_password_$id", "channel_password_prev_$id", v)
        for ((id, v) in chPass2Edits) Store.putSecretCapturingPrev(ctx,
            "channel_password_2_$id", "channel_password_2_prev_$id", v)
        Store.putInt(ctx, "chunk_mb", Store.normalizeChunkMb(chunkMb.toIntOrNull() ?: Store.DEFAULT_CHUNK_MB))
        Store.putInt(ctx, "capture_sec", captureSec.toIntOrNull()?.coerceIn(0, 3600) ?: 30)
        Store.putInt(ctx, "cache_limit_mb", cacheMb.toIntOrNull()?.coerceIn(50, 8192) ?: 250)
        Store.put(ctx, "webdav_url", webdavUrl.trim()); Store.put(ctx, "webdav_user", webdavUser.trim())
        Store.putSecret(ctx, "webdav_password", webdavPass)
        Store.saveChannels(ctx, channels)
    }
    // Exportar .mediatel: primero el selector con los canales
    // actuales marcados con check (se desmarcan los que no se
    // quieran y la copia incluye solo los marcados, con sus
    // contraseñas y ajustes por canal) y la contraseña; después
    // se elige el archivo, para no dejar un .mediatel vacío si
    // se cancela. Importar: primero el archivo, luego la clave.
    var showExport by remember { mutableStateOf(false) }
    // La selección sobrevive a que Android recree la pantalla
    // mientras se elige el archivo (en TV o con poca memoria
    // pasaba: la copia salía sin canales o no salía). La
    // contraseña no se guarda en el estado: si la pantalla se
    // recrea, se pide repetir en vez de exportar mal.
    var exportSelection by rememberSaveable {
        mutableStateOf(longArrayOf()) }
    var exportPassword by remember { mutableStateOf("") }
    var pendingImport by remember { mutableStateOf<Uri?>(null) }
    var exportAfterPermission by remember { mutableStateOf(false) }
    val storagePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) exportAfterPermission = true
        else status = "Sin permiso de almacenamiento no se puede guardar la copia: " +
            "dale a Permitir cuando lo pida y repite la exportación."
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            var selection = exportSelection.toSet()
            if (selection.isEmpty()) selection = Store.get(ctx, "export_selection")
                .split(",").mapNotNull { it.trim().toLongOrNull() }.toSet()
            if (selection.isEmpty()) selection =
                Store.channels(ctx).map { it.chatId }.toSet()
            val password = exportPassword.ifEmpty {
                Store.secret(ctx, "encryption_password") }
            if (password.isEmpty()) {
                status = "La pantalla se recreó mientras elegías el archivo " +
                    "y se perdió la contraseña de la copia: pulsa otra vez " +
                    "«Exportar copia». No se ha escrito nada."
                return@rememberLauncherForActivityResult
            }
            run("Exportando copia cifrada…") {
                val dir = File(ctx.cacheDir, "export").apply { mkdirs() }
                val exportName = WdFotosBackup.exportFileName()
                val tmp = File(dir, exportName)
                try {
                    // Primero a un temporal en streaming y verificada
                    // dentro; solo entonces se copia al destino, para
                    // no dejar un archivo a medias si algo falla.
                    val (nChannels, nEntries) = WdFotosBackup.exportToFile(
                        ctx, password, selection, tmp)
                    val digest = java.security.MessageDigest.getInstance("SHA-256")
                    tmp.inputStream().use { input ->
                        (ctx.contentResolver.openOutputStream(uri, "wt")
                            ?: throw Exception("No se pudo escribir el archivo"))
                            .use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = input.read(buf); if (n < 0) break
                                    digest.update(buf, 0, n); out.write(buf, 0, n)
                                }
                                out.flush()
                            }
                    }
                    val expected = digest.digest()
                    val writtenDigest =
                        java.security.MessageDigest.getInstance("SHA-256")
                    (ctx.contentResolver.openInputStream(uri)
                        ?: throw Exception("No se pudo releer el archivo exportado"))
                        .use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf); if (n < 0) break
                                writtenDigest.update(buf, 0, n)
                            }
                        }
                    if (!expected.contentEquals(writtenDigest.digest()))
                        throw Exception("La copia no quedó bien escrita en el " +
                            "archivo elegido: repite la exportación")
                    val (vChannels, vEntries) =
                        (ctx.contentResolver.openInputStream(uri)
                            ?: throw Exception("No se pudo releer el archivo exportado"))
                            .use { WdFotosBackup.verifyExportStream(
                                ctx, it, password, selection) }
                    if (vChannels != nChannels || vEntries != nEntries)
                        throw Exception("La copia escrita no coincide con la verificada")
                    // Además queda una copia en Descargas del
                    // almacenamiento interno, por si el selector
                    // del sistema no la dejó donde se eligió.
                    try {
                        val dl = android.os.Environment.getExternalStoragePublicDirectory(
                            android.os.Environment.DIRECTORY_DOWNLOADS)
                        dl.mkdirs()
                        tmp.copyTo(File(dl, exportName), overwrite = true)
                    } catch (x: Exception) { }
                    "Copia .mediatel exportada y verificada donde elegiste " +
                        "(y en Descargas/$exportName): " +
                        "$nChannels canal(es) marcado(s), $nEntries ficha(s), " +
                        "${tmp.length() / 1024} KB. Se puede importar en " +
                        "mediatel, ytdltel y wdFotos"
                } finally { try { tmp.delete() } catch (x: Exception) { } }
            }
        } }
    LaunchedEffect(exportAfterPermission) {
        if (exportAfterPermission) {
            exportAfterPermission = false
            exportLauncher.launch(WdFotosBackup.exportFileName()) } }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingImport = uri }
    val plainBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) run("Guardando backup en claro…") { saveAll()
            ctx.contentResolver.openOutputStream(uri)?.use {
                it.write(PlainBackup.markdown(ctx).toByteArray(Charsets.UTF_8)) }
                ?: throw Exception("No se pudo escribir el archivo")
            "Backup Markdown en claro guardado donde elegiste. Contiene secretos: guárdalo en un sitio seguro." } }
    fun refreshFromStore() {
        channels = Store.channels(ctx); apiId = Store.secret(ctx, "api_id"); apiHash = Store.secret(ctx, "api_hash")
        phone = Store.secret(ctx, "phone"); botToken = Store.secret(ctx, "bot_token")
        encPass = Store.secret(ctx, "encryption_password")
        encPass2 = Store.secret(ctx, "encryption_password_2")
        chPassEdits.clear(); chPass2Edits.clear()
        encrypt = Store.getBool(ctx, "encrypt", true)
        chunkMb = Store.generalChunkMb(ctx).toString(); captureSec = Store.getInt(ctx, "capture_sec", 30).toString()
        webdavUrl = Store.get(ctx, "webdav_url"); webdavUser = Store.get(ctx, "webdav_user")
        webdavPass = Store.secret(ctx, "webdav_password")
    }
    if (showExport) {
        var pass by remember { mutableStateOf("") }
        var selected by remember { mutableStateOf(channels.map { it.chatId }.toSet()) }
        var dialogError by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { showExport = false },
            title = { Text("Exportar copia .mediatel") },
            text = { Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                Text("Canales que irán en la copia, marcados. Desmarca los que no " +
                    "quieras: la exportación incluirá solo los marcados, con sus " +
                    "contraseñas y ajustes por canal, además de la configuración " +
                    "general y la sesión.", color = Muted)
                if (channels.isEmpty())
                    Text("Sin canales: se exportará solo la configuración.",
                        color = Muted, modifier = Modifier.padding(top = 10.dp))
                channels.forEach { ch ->
                    Row(verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable {
                            selected = if (ch.chatId in selected)
                                selected - ch.chatId else selected + ch.chatId }) {
                        Checkbox(ch.chatId in selected, { checked ->
                            selected = if (checked) selected + ch.chatId
                                else selected - ch.chatId })
                        Text(ch.displayName +
                            if (ch.customName.isNotBlank() && ch.customName != ch.title)
                                " (${ch.title})" else "", color = OnBg)
                    }
                }
                Text("Se exportarán ${selected.size} de ${channels.size} canal(es).",
                    color = Muted, modifier = Modifier.padding(top = 6.dp))
                RoundedField(pass, { pass = it }, Modifier.fillMaxWidth().padding(top = 10.dp),
                    label = { Text("Contraseña de la copia (vacía = la general)") },
                    password = true)
                if (dialogError.isNotEmpty())
                    Text(dialogError, color = Color(0xFFFF8A80),
                        modifier = Modifier.padding(top = 8.dp))
            } },
            confirmButton = { TextButton(onClick = {
                if (pass.isEmpty() && encPass.isEmpty()) {
                    dialogError = "Escribe una contraseña para la copia o guarda " +
                        "primero la contraseña de cifrado general en Ajustes."
                } else {
                    saveAll()
                    val sel = selected.ifEmpty {
                        channels.map { it.chatId }.toSet() }
                    val pwd = pass.ifEmpty { encPass }
                    showExport = false
                    // Directo al almacenamiento interno
                    // (Descargas/<fecha>_mediatel.mediatel), sin selector
                    // del sistema: en el teléfono no aparecía y
                    // la copia no se guardaba.
                    run("Exportando copia cifrada…") {
                        val dl = android.os.Environment
                            .getExternalStoragePublicDirectory(
                                android.os.Environment.DIRECTORY_DOWNLOADS)
                        dl.mkdirs()
                        val exportName = WdFotosBackup.exportFileName()
                        val dest = File(dl, exportName)
                        val (nChannels, nEntries) =
                            WdFotosBackup.exportToFile(ctx, pwd, sel, dest)
                        "Copia .mediatel exportada y verificada en el " +
                            "almacenamiento interno: Descargas/$exportName " +
                            "($nChannels canal(es), $nEntries ficha(s), " +
                            "${dest.length() / 1024} KB)" }
                }
            }) { Text("Exportar") } },
            dismissButton = { TextButton(onClick = { showExport = false }) {
                Text("Cancelar") } })
    }
    if (pendingImport != null) {
        var pass by remember(pendingImport) { mutableStateOf("") }
        var dialogError by remember(pendingImport) {
            mutableStateOf("") }
        AlertDialog(onDismissRequest = { pendingImport = null },
            title = { Text("Importar copia") },
            text = { Column {
                Text("Contraseña de la copia que vas a importar " +
                    "(.mediatel, .wdfotos de wdFotos/ytdltel o " +
                    ".cloudtel), la misma con la que se exportó. " +
                    "Vacía = tu contraseña de cifrado general.",
                    color = Muted)
                RoundedField(pass, { pass = it },
                    Modifier.fillMaxWidth().padding(top = 10.dp),
                    label = { Text("Contraseña de la copia") },
                    password = true)
                if (dialogError.isNotEmpty())
                    Text(dialogError, color = Color(0xFFFF8A80),
                        modifier = Modifier.padding(top = 8.dp))
            } },
            confirmButton = { TextButton(onClick = {
                if (pass.isEmpty() && encPass.isEmpty()) {
                    dialogError = "Escribe la contraseña de la " +
                        "copia: sin ella no se puede importar y " +
                        "no tienes guardada la general."
                } else {
                    val uri = pendingImport!!; pendingImport = null
                    importing = true
                    run("Importando: preparando el archivo…") {
                        try {
                            // En streaming a un temporal: la copia
                            // entera en memoria cerraba la app por
                            // OOM. Cada fase se cuenta en pantalla
                            // y al aplicar se refrescan teléfono y
                            // canales al momento; la galería se
                            // reconstruye desde el wdcat al abrir
                            // cada canal, sin dejar la importación
                            // bloqueada escaneando historiales.
                            val tmp = File(ctx.cacheDir,
                                "import.mediatel")
                            try {
                                (ctx.contentResolver
                                    .openInputStream(uri)
                                    ?: throw Exception(
                                        "No se pudo leer el archivo " +
                                        "elegido. No se ha " +
                                        "importado nada"))
                                    .use { input ->
                                        tmp.outputStream().buffered()
                                            .use { out ->
                                                input.copyTo(out,
                                                    64 * 1024) } }
                                if (tmp.length() == 0L)
                                    throw Exception("El archivo " +
                                        "elegido está vacío. No se " +
                                        "ha importado nada")
                                val progress: (String) -> Unit =
                                    { msg -> scope.launch {
                                        status = msg } }
                                val applied: () -> Unit =
                                    { scope.launch {
                                        refreshFromStore() } }
                                val result = try {
                                    WdFotosBackup.importFile(ctx, tmp,
                                        pass, progress, applied) }
                                    catch (e: Exception) {
                                        // Solo se reintenta con la
                                        // general si la escrita no
                                        // era la de la copia; otro
                                        // error se cuenta tal cual,
                                        // sin repetir la importación
                                        // entera ni quedarse en
                                        // «Importando…».
                                        if (pass.isNotEmpty() &&
                                            encPass.isNotEmpty() &&
                                            pass != encPass &&
                                            e.message?.contains(
                                                "Contraseña de la " +
                                                "copia incorrecta") ==
                                                true)
                                            WdFotosBackup.importFile(
                                                ctx, tmp, encPass,
                                                progress, applied)
                                        else throw e }
                                scope.launch { refreshFromStore() }
                                "Copia importada y verificada: " +
                                    "${result.channels} canal(es) " +
                                    "guardado(s)" +
                                    (if (result.phoneImported)
                                        ", teléfono importado"
                                     else ", sin teléfono en la copia") +
                                    ", ${result.passwords} " +
                                    "contraseña(s) guardada(s)" +
                                    (if (result.sessionReady)
                                        " y sesión de Telegram " +
                                        "activa, sin pedir código"
                                     else "") +
                                    ". Al abrir cada canal se " +
                                    "reconstruirá su galería desde " +
                                    "el wdcat de Telegram" +
                                    if (result.wdcatError.isNotEmpty())
                                        " · ⚠ " + result.wdcatError
                                    else ""
                            } finally {
                                try { tmp.delete() }
                                catch (x: Exception) { } }
                        } finally {
                            scope.launch { importing = false }
                        }
                    }
                }
            }) { Text("Importar") } },
            dismissButton = { TextButton(
                onClick = { pendingImport = null }) {
                Text("Cancelar") } })
    }

    if (confirmPlainBackup) {
        AlertDialog(onDismissRequest = { confirmPlainBackup = false },
            title = { Text("⚠️ Backup en claro con secretos") },
            text = { Text("Se generará un archivo Markdown en texto plano con tus canales, " +
                "credenciales de Telegram (api_id, api_hash, teléfono, token) y contraseñas " +
                "tal como están guardadas en este dispositivo. Cualquiera que lo lea podrá usarlas. " +
                "Se guardará solo donde tú elijas y no se subirá a Telegram ni a ningún servidor. " +
                "¿Seguro que quieres generarlo?", color = Muted) },
            confirmButton = { TextButton(onClick = { confirmPlainBackup = false
                plainBackupLauncher.launch(PlainBackup.fileName()) }) { Text("Sí, generar") } },
            dismissButton = { TextButton(onClick = { confirmPlainBackup = false }) { Text("Cancelar") } })
    }
    if (confirmCreateWdcat != null) {
        val ch = confirmCreateWdcat!!
        AlertDialog(onDismissRequest = { confirmCreateWdcat = null },
            title = { Text("Crear wdcat vacío") },
            text = { Text("Se creará un wdcat.bin vacío en «${ch.displayName}» solo si el canal aún no tiene uno. " +
                "Si ya existe, no se pisará. Después podrás subir archivos o sincronizar y se irá llenando.", color = Muted) },
            confirmButton = { TextButton(onClick = { confirmCreateWdcat = null
                run("Creando wdcat vacío…") {
                    if (!Td.ensure(ctx)) throw Exception("Inicia sesión en Telegram en Ajustes")
                    Service.createWdcatIfMissing(ctx, ch.chatId) } }) { Text("Crear") } },
            dismissButton = { TextButton(onClick = { confirmCreateWdcat = null }) { Text("Cancelar") } })
    }
    if (confirmDeleteWdcat != null) {
        val ch = confirmDeleteWdcat!!
        AlertDialog(onDismissRequest = { confirmDeleteWdcat = null },
            title = { Text("Borrar wdcat") },
            text = { Text("Se eliminará el wdcat.bin de «${ch.displayName}» y el catálogo guardado. " +
                "Los archivos del canal no se borran. Al darle a sincronizar se escaneará " +
                "desde cero, con la estructura imagen, archivos, imagen, archivos, y se " +
                "creará un wdcat nuevo. ¿Seguro?", color = Muted) },
            confirmButton = { TextButton(onClick = { confirmDeleteWdcat = null
                run("Borrando wdcat…") {
                    if (!Td.ensure(ctx)) throw Exception("Inicia sesión en Telegram en Ajustes")
                    Service.deleteWdcat(ctx, ch.chatId) } }) { Text("Sí, borrar") } },
            dismissButton = { TextButton(onClick = { confirmDeleteWdcat = null }) { Text("Cancelar") } })
    }
    if (confirmResyncChannel != null) {
        val ch = confirmResyncChannel!!
        AlertDialog(onDismissRequest = { confirmResyncChannel = null },
            title = { Text("Sincronizar todo y reescribir cifrado") },
            text = { Text("Resincroniza todo el contenido de «${ch.displayName}»: lo que " +
                "no esté cifrado se cifra, y si pusiste una segunda contraseña nueva o " +
                "cambiaste alguna, se reescribe todo con las nuevas contraseñas y se " +
                "guarda en el wdcat. Cada archivo se descarga, se vuelve a subir " +
                "troceado y cifrado, el wdcat se actualiza al momento y solo después " +
                "se borran sus trozos antiguos. Puede tardar según el tamaño del canal.",
                color = Muted) },
            confirmButton = { TextButton(onClick = { confirmResyncChannel = null
                run("Sincronizando todo y reescribiendo cifrado en ${ch.displayName}…") {
                    if (!Td.ensure(ctx)) throw Exception("Inicia sesión en Telegram en Ajustes")
                    try { Service.syncCatalog(ctx, ch.chatId) }
                    catch (e: Exception) { if (Service.lastCatalogFound > 0) throw e }
                    val cat = Store.loadCatalog(ctx, ch.chatId)
                    Service.resyncRewrite(ctx, ch.chatId, cat) {
                        st -> scope.launch { status = st } } } }) { Text("Sincronizar todo") } },
            dismissButton = { TextButton(onClick = { confirmResyncChannel = null }) { Text("Cancelar") } })
    }
    if (confirmResyncWdcatChannel != null) {
        val ch = confirmResyncWdcatChannel!!
        AlertDialog(onDismissRequest = { confirmResyncWdcatChannel = null },
            title = { Text("Sincronizar todo y reescribir wdcat") },
            text = { Text("Fuerza la sincronización de todo «${ch.displayName}» sin cifrar " +
                "el contenido que no esté cifrado: escanea los mensajes por su numeración, " +
                "ordena Multimedia como carátula y archivos siguientes hasta la próxima " +
                "carátula y reescribe el índice wdcat con todas las portadas y vídeos en " +
                "ese orden. No resube ni borra archivos, solo se reescribe el wdcat. " +
                "Puede tardar según el tamaño del canal.", color = Muted) },
            confirmButton = { TextButton(onClick = { confirmResyncWdcatChannel = null
                run("Sincronizando todo y reescribiendo wdcat sin cifrar en ${ch.displayName}…") {
                    if (!Td.ensure(ctx)) throw Exception("Inicia sesión en Telegram en Ajustes")
                    val cat = Store.loadCatalog(ctx, ch.chatId)
                    Service.resyncRewriteWdcat(ctx, ch.chatId, cat) {
                        st -> scope.launch { status = st } } } }) { Text("Sincronizar todo") } },
            dismissButton = { TextButton(onClick = { confirmResyncWdcatChannel = null }) { Text("Cancelar") } })
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(if (tv) 34.dp else 16.dp).verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) { Pill("‹ Volver") { if (importing) status = "Espera a que termine la importación para salir de Ajustes" else { saveAll(); onBack() } }
            Spacer(Modifier.width(12.dp)); Text("Ajustes", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = OnBg) }
        if (status.isNotEmpty()) Text(status, color = Muted, modifier = Modifier.padding(vertical = 8.dp))

        // Canales primero y claros: nombre editable y tipo por canal.
        Spacer(Modifier.height(10.dp))
        Text("Canales de la pantalla principal", fontSize = 21.sp, fontWeight = FontWeight.Bold, color = OnBg)
        Text("Agregar un canal o grupo lo hace visible en mediatel; ocultarlo hace que no aparezca " +
            "su galería, sin salir del canal en Telegram, y puedes volver a mostrarlo o añadir otro. " +
            "El primero visible es el canal por defecto. Puedes renombrar cada canal (se mostrará tu nombre), " +
            "elegir qué tipo de archivos contiene y ponerle una contraseña de cifrado propia: " +
            "si la dejas vacía usará la general, y si pones una, esa será la de ese canal.", color = Muted)
        channels.forEachIndexed { i, ch ->
            var name by remember(ch.chatId) { mutableStateOf(ch.customName) }
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).clip(RoundedCornerShape(16.dp))
                .background(Card).padding(14.dp)) {
                Text("${if (i == 0) "★ " else ""}${i + 1}. ${ch.title}" +
                    if (ch.visible) "" else "  ·  oculto en mediatel", color = OnBg,
                    fontSize = 18.sp, fontWeight = FontWeight.Bold)
                RoundedField(name, { name = it; ch.customName = it; Store.saveChannels(ctx, channels) },
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text("Nombre a mostrar") },
                    placeholder = { Text(ch.title) })
                Spacer(Modifier.height(8.dp))
                Text("Tipo de archivos de este canal:", color = Muted)
                Row(Modifier.padding(top = 6.dp)
                        .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("video", "image", "audio", "other", "multimedia", "telegram", "todos").forEach { t ->
                        Pill(typeLabel(t), ch.typeFilter == t) {
                            ch.typeFilter = t; Store.saveChannels(ctx, channels)
                            channels = Store.channels(ctx); status = "${ch.displayName}: se mostrarán ${typeLabel(t).lowercase()}" }
                    }
                }
                var maxSyncText by remember(ch.chatId) { mutableStateOf(ch.maxSync.toString()) }
                RoundedField(maxSyncText, { v -> maxSyncText = v.filter { it.isDigit() }
                        ch.maxSync = maxSyncText.toIntOrNull()?.coerceIn(10, 100000) ?: 1000
                        Store.saveChannels(ctx, channels) },
                    Modifier.fillMaxWidth().padding(top = 10.dp),
                    label = { Text("Número máximo de sincronizados") },
                    placeholder = { Text("1000") })
                Text("Mensajes por tanda al sincronizar (defecto 1000, para evitar baneos " +
                    "en canales enormes). El avance se guarda en el wdcat y la siguiente " +
                    "sincronización continúa desde ahí.", color = Muted, modifier = Modifier.padding(top = 4.dp))
                var chunkText by remember(ch.chatId) {
                    mutableStateOf(Store.normalizeChunkMb(ch.chunkMb).toString()) }
                RoundedField(chunkText, { v -> chunkText = v.filter { it.isDigit() }
                        ch.chunkMb = Store.normalizeChunkMb(
                            chunkText.toIntOrNull() ?: Store.DEFAULT_CHUNK_MB)
                        Store.saveChannels(ctx, channels) },
                    Modifier.fillMaxWidth().padding(top = 10.dp),
                    label = { Text("Tamaño de troceo de este canal (MB)") },
                    placeholder = { Text("75") })
                Text("75 MB por defecto en cada canal: así se trocea al subir a " +
                    "Telegram y así se agrupan los trozos al consumir, " +
                    "reconstruir y contar archivos de este canal.",
                    color = Muted, modifier = Modifier.padding(top = 4.dp))
                val chPass = chPassEdits[ch.chatId]
                    ?: Store.channelPassword(ctx, ch.chatId)
                RoundedField(chPass, { chPassEdits[ch.chatId] = it },
                    Modifier.fillMaxWidth().padding(top = 10.dp),
                    label = { Text("Contraseña de cifrado de este canal") },
                    placeholder = { Text("Vacío = usa la contraseña general") }, password = true)
                Text(if (chPass.isEmpty()) "Este canal usa la contraseña general."
                     else "Este canal usa su contraseña propia, distinta de la general.",
                    color = Muted, modifier = Modifier.padding(top = 4.dp))
                val chPass2 = chPass2Edits[ch.chatId]
                    ?: Store.channelPassword2(ctx, ch.chatId)
                RoundedField(chPass2, { chPass2Edits[ch.chatId] = it },
                    Modifier.fillMaxWidth().padding(top = 10.dp),
                    label = { Text("Segunda contraseña de este canal (doble cifrado)") },
                    placeholder = { Text("Vacío = usa la segunda general, si la hay") },
                    password = true)
                Text(if (chPass2.isEmpty())
                        "Sin segunda propia: doble cifrado solo si pusiste la segunda general."
                     else "Este canal se cifra dos veces: con su contraseña y con esta segunda.",
                    color = Muted, modifier = Modifier.padding(top = 4.dp))
                var accessOn by remember(ch.chatId) { mutableStateOf(Store.hasAccessPassword(ctx, ch.chatId)) }
                var accessPass by remember(ch.chatId) { mutableStateOf("") }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    Checkbox(accessOn, { on ->
                        accessOn = on
                        if (!on) { Store.setAccessPassword(ctx, ch.chatId, ""); accessPass = ""
                            status = "${ch.displayName} ya no está protegido" }
                    })
                    Text("Proteger este canal con contraseña de acceso", color = OnBg)
                }
                if (accessOn) {
                    RoundedField(accessPass, { accessPass = it
                            if (it.isNotEmpty()) Store.setAccessPassword(ctx, ch.chatId, it) },
                        Modifier.fillMaxWidth(),
                        label = { Text("Contraseña de acceso a este canal") },
                        placeholder = { Text(if (Store.hasAccessPassword(ctx, ch.chatId))
                            "Ya tiene contraseña: escribe una nueva para cambiarla"
                            else "Escribe la contraseña de acceso") }, password = true)
                    Text("En la pantalla principal se verá sin su imagen, con un candado, y pedirá " +
                        "esta contraseña al entrar. Es distinta de la de cifrado: puede ser la misma " +
                        "si quieres, pero son campos separados. Se guarda solo su huella, nunca en claro.",
                        color = Muted, modifier = Modifier.padding(top = 4.dp))
                }
                Row(Modifier.padding(top = 10.dp)
                        .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("⟳ Sincronizar catálogo (wdcat)") { saveAll()
                        run("Sincronizando catálogo (wdcat) de ${ch.displayName}…") {
                            if (!Td.ensure(ctx)) throw Exception("Inicia sesión en Telegram en Ajustes")
                            Service.syncCatalog(ctx, ch.chatId) } }
                    Pill("Sincronizar todo y reescribir cifrado") {
                        saveAll(); confirmResyncChannel = ch }
                    Pill("Sincronizar todo y reescribir wdcat") {
                        saveAll(); confirmResyncWdcatChannel = ch }
                }
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Crear wdcat vacío") { saveAll(); confirmCreateWdcat = ch }
                    Pill("Borrar wdcat") { saveAll(); confirmDeleteWdcat = ch }
                    if (i > 0) Pill("Hacer primero") { val l = channels.toMutableList(); l.removeAt(i); l.add(0, ch)
                        channels = l; Store.saveChannels(ctx, l) }
                    Pill(if (ch.visible) "Ocultar en mediatel" else "Mostrar en mediatel") {
                        ch.visible = !ch.visible; Store.saveChannels(ctx, channels)
                        channels = Store.channels(ctx)
                        status = if (ch.visible) "${ch.displayName} se mostrará en mediatel"
                            else "${ch.displayName} ya no aparecerá en mediatel (sigues en Telegram)" }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("＋ Añadir canal") { saveAll(); run("Cargando chats…") { if (!Td.ensure(ctx)) throw Exception("Inicia sesión primero")
                val list = Td.listChats(50); scope.launch { chatChoices = list }; "Elige un canal para añadirlo" } }
            Pill("Ver todos los chats") { saveAll(); run("Cargando chats…") { if (!Td.ensure(ctx)) throw Exception("Inicia sesión primero")
                val list = Td.listChats(500); scope.launch { chatChoices = list }; "${list.size} chats" } }
        }
        if (chatChoices.isNotEmpty()) {
            // Filtrar escribiendo entre canales, grupos y contactos.
            RoundedField(chatFilter, { chatFilter = it },
                Modifier.fillMaxWidth().padding(top = 10.dp),
                label = { Text("🔍 Filtrar canales, grupos y contactos") },
                placeholder = { Text("Escribe para buscar…") })
        }
        chatChoices.filter { c -> channels.none { it.chatId == c.chatId && it.visible } &&
            (chatFilter.isBlank() ||
             c.title.lowercase().contains(chatFilter.lowercase())) }.forEach { ch ->
            val hidden = channels.find { it.chatId == ch.chatId }
            Text((if (hidden != null) "＋ Mostrar " else "＋ ") + ch.title,
                color = Accent, fontSize = 17.sp,
                modifier = Modifier.fillMaxWidth().clickable {
                    if (hidden != null) {
                        hidden.visible = true; Store.saveChannels(ctx, channels)
                        channels = Store.channels(ctx)
                    } else {
                        channels = (channels + Channel(ch.chatId, ch.title)).toMutableList()
                        Store.saveChannels(ctx, channels)
                    }
                    run("Canal añadido: creando wdcat.bin si es nuevo…") {
                        if (Td.ensure(ctx)) Service.loadChannel(ctx, ch.chatId)
                        "Canal añadido: ${ch.title}. " +
                            if (Service.lastCatalogCreated) "Era nuevo: wdcat.bin creado vacío; al sincronizar o subir se irá llenando."
                            else "Ponle nombre y tipo arriba." }
                }.padding(vertical = 8.dp))
        }
        if (chatChoices.isNotEmpty() && !chatAllLoaded) {
            Text("＋ Más canales, contactos y grupos…", color = Accent,
                fontSize = 17.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.fillMaxWidth().clickable {
                    run("Cargando todos los canales, contactos y grupos…") {
                        if (!Td.ensure(ctx)) throw Exception("Inicia sesión primero")
                        val list = Td.listChats(2000)
                        scope.launch { chatChoices = list; chatAllLoaded = true }
                        "${list.size} canales, contactos y grupos: filtra arriba escribiendo" }
                }.padding(vertical = 10.dp))
        }

        Spacer(Modifier.height(18.dp))
        Text("Cuenta de Telegram (TDLib)", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = OnBg)
        Text("Tipo de dispositivo", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = OnBg,
            modifier = Modifier.padding(top = 10.dp))
        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Móvil", device == "movil") { device = "movil"; Store.put(ctx, "device_type", device)
                status = "Tipo de dispositivo: móvil (guardado y aplicado al volver)" }
            Pill("Android TV", device == "tv") { device = "tv"; Store.put(ctx, "device_type", device)
                status = "Tipo de dispositivo: Android TV (guardado y aplicado al volver)" }
            Pill("Fire TV", device == "firetv") { device = "firetv"; Store.put(ctx, "device_type", device)
                status = "Tipo de dispositivo: Fire TV (guardado y aplicado al volver)" }
        }
        Text("Estado: ${Td.authState}${if (Td.lastError.isNotEmpty()) " · ${Td.lastError}" else ""} (actualiza $authTick)", color = Muted)
        Field("api_id", apiId) { apiId = it }; Field("api_hash", apiHash, true) { apiHash = it }
        Field("Teléfono (+34…)", phone) { phone = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Conectar") { saveAll(); run("Conectando…") { if (Td.ensure(ctx)) "Sesión de Telegram lista" else "Estado: ${Td.authState}. Introduce código o contraseña 2FA si se pide." } }
            Pill("Cerrar sesión") { run("Cerrando…") { Td.logout(); "Sesión cerrada" } }
        }
        Field("Código de Telegram", code) { code = it }
        Pill("Enviar código") { run("Enviando código…") { Td.submitCode(code); Thread.sleep(800); "Estado: ${Td.authState}" } }
        Field("Contraseña 2FA", password2fa, true) { password2fa = it }
        Pill("Enviar contraseña 2FA") { run("Enviando…") { Td.submitPassword(password2fa); Thread.sleep(800); "Estado: ${Td.authState}" } }
        Field("Token del bot de respaldo (opcional)", botToken, true) { botToken = it }

        Spacer(Modifier.height(16.dp))
        Text("Cifrado y subida", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = OnBg)
        Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(encrypt, { encrypt = it }); Text("Cifrar al subir (AES-256-GCM)", color = OnBg) }
        Field("Contraseña de cifrado general", encPass, true) { encPass = it }
        Text("La general vale para todos los canales sin contraseña propia. Cada canal puede tener la suya arriba, en su tarjeta.", color = Muted)
        Field("Segunda contraseña (opcional, doble cifrado)", encPass2, true) { encPass2 = it }
        Text("Si pones una segunda contraseña, los archivos y el wdcat se cifran dos " +
            "veces (doble cifrado WDFD, como cloudtel). Lo ya subido con una sola se " +
            "sigue abriendo; para pasarlo todo a doble, usa en el canal «Sincronizar " +
            "todo y reescribir cifrado». Si cambias alguna contraseña, esa misma " +
            "opción reescribe todo con las nuevas y lo guarda en el wdcat.", color = Muted)
        Field("Tamaño de troceo general (MB)", chunkMb) { chunkMb = it.filter { c -> c.isDigit() } }
        Text("75 MB por defecto. Cada canal tiene además su propio tamaño " +
            "arriba, en su tarjeta, también 75 MB por defecto.",
            color = Muted)
        Text("Previsualización de vídeo", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = OnBg)
        Field("Segundo de captura", captureSec) { captureSec = it.filter { c -> c.isDigit() } }
        Field("Caché máxima de reproducción (MB)", cacheMb) { cacheMb = it.filter { c -> c.isDigit() } }
        Text("Los trozos ya reproducidos se borran solos y la caché " +
            "de descargas nunca pasa de este tamaño (250 MB por defecto).",
            color = Muted, fontSize = 13.sp)
        Text("Copia wdcat en WebDAV", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = OnBg)
        Field("URL WebDAV", webdavUrl) { webdavUrl = it }; Field("Usuario WebDAV", webdavUser) { webdavUser = it }
        Field("Contraseña WebDAV", webdavPass, true) { webdavPass = it }
        Pill("Restaurar wdcat desde WebDAV") { saveAll(); run("Restaurando…") {
            val first = channels.firstOrNull() ?: throw Exception("Añade primero un canal")
            val cat = Service.webdavRestore(ctx, first.chatId) ?: throw Exception("No hay copia en WebDAV")
            "wdcat restaurado: ${cat.entries.size} fichas" } }
        Spacer(Modifier.height(16.dp))
        Text("Copia cifrada mediatel (.mediatel)", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = OnBg)
        Text("Archivo .mediatel, compatible con las copias .wdfotos de ytdltel/wdFotos (por dentro sigue el mismo formato, con app wdFotos, para que se pueda importar allí). Sesión, canales y ajustes de Telegram. Al exportar aparecen tus canales marcados con check: desmarca los que no quieras y la copia llevará solo los marcados, con sus contraseñas y ajustes por canal.", color = Muted)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Exportar copia") { saveAll(); showExport = true }
            Pill("Importar copia") { importLauncher.launch(arrayOf("*/*")) }
        }
        Spacer(Modifier.height(16.dp))
        Text("Backup en claro (Markdown)", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = OnBg)
        Text("Descarga un archivo .md en texto plano con canales, credenciales de Telegram " +
            "y contraseñas guardadas, para guardarlo en local como backup. Va en claro: " +
            "te pedirá confirmación antes de generarlo y no se sube a ningún servidor.", color = Muted)
        Pill("Descargar backup Markdown en claro") { saveAll(); confirmPlainBackup = true }
        Spacer(Modifier.height(20.dp))
        Pill("Guardar ajustes") { if (importing) status = "Espera a que termine la importación para guardar ajustes" else { saveAll(); status = "Ajustes guardados"; toast(ctx, "Ajustes guardados") } }
        Spacer(Modifier.height(12.dp))
        Text("mediatel ${Store.appVersion(ctx)} · Sin telemetría · Autor: Ángel", color = Muted)
    }
}
// Campo de texto con esquinas redondeadas en toda la app (buscador,
// ajustes, contraseñas y diálogos), contraste y foco visible en TV.
@Composable
private fun RoundedField(value: String, onChange: (String) -> Unit,
                         modifier: Modifier = Modifier,
                         label: @Composable (() -> Unit)? = null,
                         placeholder: @Composable (() -> Unit)? = null,
                         password: Boolean = false) {
    var focused by remember { mutableStateOf(false) }
    var showPass by remember { mutableStateOf(false) }
    OutlinedTextField(value, onChange,
        modifier.onFocusChanged { focused = it.isFocused },
        singleLine = true, label = label, placeholder = placeholder,
        shape = RoundedCornerShape(18.dp),
        visualTransformation = if (password && !showPass) PasswordVisualTransformation()
            else androidx.compose.ui.text.input.VisualTransformation.None,
        trailingIcon = if (password) ({ IconButton(onClick = { showPass = !showPass }) {
            Text(if (showPass) "🙈" else "👁", fontSize = 20.sp) } }) else null,
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = OnBg, unfocusedTextColor = OnBg,
            focusedLabelColor = Accent, unfocusedLabelColor = Muted,
            focusedPlaceholderColor = Muted, unfocusedPlaceholderColor = Muted,
            focusedBorderColor = if (focused) Color.White else Accent,
            unfocusedBorderColor = Muted,
            focusedContainerColor = Card, unfocusedContainerColor = Card,
            cursorColor = Accent))
}
@Composable
private fun Field(label: String, value: String, password: Boolean = false, onChange: (String) -> Unit) {
    RoundedField(value, onChange, Modifier.fillMaxWidth().padding(vertical = 6.dp),
        label = { Text(label) }, password = password)
}
