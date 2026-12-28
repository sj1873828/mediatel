package com.sj1873828.mediatel

import android.net.Uri
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

// Reproductor interno con libVLC integrado en el paquete (1.0.31):
// decodifica por software el audio que el hardware de Fire TV no
// decodifica (AC-3/E-AC-3/DTS/TrueHD multicanal: en versiones
// antiguas esos vídeos se veían sin sonido) sin abrir VLC externo.
// Lee del mismo servidor local 127.0.0.1 por rangos que el
// reproductor externo, así que no descarga el archivo entero.
// Autor: Eva

@Composable
fun VlcPlayerView(
    url: String,
    startSec: Long,
    audioCycleTick: Int,
    subtitleCycleTick: Int,
    speed: Float,
    onBuffering: (Boolean) -> Unit,
    onStatus: (String) -> Unit,
    onError: (String) -> Unit,
    onEnded: () -> Unit,
    onPosition: (Long, Long) -> Unit,
    seekTick: Int = 0,
    seekTargetSec: Long = 0,
    onProgress: (Long, Long) -> Unit = { _, _ -> },
    onUserActivity: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    val holder = remember(url) { VlcHolder() }

    LaunchedEffect(audioCycleTick) {
        if (audioCycleTick > 0) holder.cycleAudio()?.let(onStatus)
    }
    LaunchedEffect(subtitleCycleTick) {
        if (subtitleCycleTick > 0) holder.cycleSubtitle()?.let(onStatus)
    }
    LaunchedEffect(speed) { holder.setSpeed(speed) }
    LaunchedEffect(seekTick) {
        if (seekTick > 0) holder.seekTo(seekTargetSec)
    }
    LaunchedEffect(url) {
        while (true) {
            onProgress(holder.positionSec(), holder.durationSec())
            kotlinx.coroutines.delay(1000)
        }
    }

    DisposableEffect(url) {
        onDispose {
            val pos = holder.positionSec(); val dur = holder.durationSec()
            if (pos > 0) onPosition(pos, dur)
            holder.release()
            ExternalPlayer.stopServer()
        }
    }

    AndroidView(
        factory = { c ->
            VLCVideoLayout(c).apply {
                isFocusable = true; isFocusableInTouchMode = true; keepScreenOn = true
                setOnClickListener { onUserActivity(); holder.togglePause() }
                setOnKeyListener { _, keyCode, event ->
                    if (event.action == KeyEvent.ACTION_DOWN) onUserActivity()
                    if (event.action != KeyEvent.ACTION_DOWN) false
                    else when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { holder.togglePause(); true }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> { holder.seekBy(10_000); true }
                        KeyEvent.KEYCODE_DPAD_LEFT -> { holder.seekBy(-10_000); true }
                        else -> false
                    }
                }
                holder.start(ctx, this, url, startSec, speed,
                    onBuffering, onStatus, onError, onEnded)
                requestFocus()
            }
        },
        modifier = modifier
    )
}

private class VlcHolder {
    private var libVlc: LibVLC? = null
    private var player: MediaPlayer? = null
    private var seekApplied = false

    fun start(
        ctx: android.content.Context, surface: VLCVideoLayout, url: String,
        startSec: Long, speed: Float,
        onBuffering: (Boolean) -> Unit, onStatus: (String) -> Unit,
        onError: (String) -> Unit, onEnded: () -> Unit
    ) {
        try {
            val options = arrayListOf(
                "--network-caching=3000",
                "--audio-time-stretch",
                "--no-drop-late-frames",
                "--no-skip-frames"
            )
            val vlc = LibVLC(ctx, options); libVlc = vlc
            val mp = MediaPlayer(vlc); player = mp
            mp.attachViews(surface, null, false, false)
            mp.setEventListener { event ->
                when (event.type) {
                    MediaPlayer.Event.Buffering ->
                        onBuffering(event.buffering < 100f)
                    MediaPlayer.Event.Playing -> {
                        onBuffering(false)
                        if (!seekApplied && startSec > 5) {
                            seekApplied = true
                            try { mp.time = startSec * 1000 } catch (e: Exception) { }
                        }
                        val tracks = try { mp.audioTracks } catch (e: Exception) { null }
                        if (!tracks.isNullOrEmpty()) {
                            val current = tracks.firstOrNull { it.id == mp.audioTrack }
                            onStatus("VLC interno · Audio: " +
                                (current?.name ?: "pista ${mp.audioTrack}"))
                        }
                    }
                    MediaPlayer.Event.EndReached -> onEnded()
                    MediaPlayer.Event.EncounteredError ->
                        onError("VLC interno no pudo reproducir este archivo.")
                }
            }
            val media = Media(vlc, Uri.parse(url))
            media.setHWDecoderEnabled(true, false)
            media.addOption(":network-caching=3000")
            mp.media = media
            media.release()
            if (speed != 1f) try { mp.rate = speed } catch (e: Exception) { }
            mp.play()
        } catch (e: Exception) {
            onError("No se pudo iniciar VLC interno: ${e.message}")
        }
    }

    fun togglePause() {
        val mp = player ?: return
        try { if (mp.isPlaying) mp.pause() else mp.play() } catch (e: Exception) { }
    }

    fun seekBy(deltaMs: Long) {
        val mp = player ?: return
        try {
            val target = (mp.time + deltaMs).coerceAtLeast(0)
            mp.time = target
        } catch (e: Exception) { }
    }

    fun setSpeed(speed: Float) {
        try { player?.rate = speed } catch (e: Exception) { }
    }

    fun cycleAudio(): String? {
        val mp = player ?: return null
        return try {
            val tracks = mp.audioTracks?.filter { it.id >= 0 } ?: return null
            if (tracks.isEmpty()) return "Este archivo no trae pista de audio"
            val idx = tracks.indexOfFirst { it.id == mp.audioTrack }
            val next = tracks[(idx + 1) % tracks.size]
            mp.audioTrack = next.id
            "Audio: " + next.name
        } catch (e: Exception) { null }
    }

    fun cycleSubtitle(): String? {
        val mp = player ?: return null
        return try {
            val tracks = mp.spuTracks ?: return null
            if (tracks.isEmpty()) return "Este archivo no trae subtítulos incrustados"
            val idx = tracks.indexOfFirst { it.id == mp.spuTrack }
            val next = tracks[(idx + 1) % tracks.size]
            mp.spuTrack = next.id
            "Subtítulos: " + next.name
        } catch (e: Exception) { null }
    }

    fun seekTo(sec: Long) {
        val mp = player ?: return
        try { mp.time = (sec * 1000).coerceAtLeast(0) } catch (e: Exception) { }
    }

    fun positionSec(): Long = try { (player?.time ?: 0) / 1000 } catch (e: Exception) { 0 }
    fun durationSec(): Long = try { (player?.length ?: 0) / 1000 } catch (e: Exception) { 0 }

    fun release() {
        try { player?.stop() } catch (e: Exception) { }
        try { player?.detachViews() } catch (e: Exception) { }
        try { player?.release() } catch (e: Exception) { }
        try { libVlc?.release() } catch (e: Exception) { }
        player = null; libVlc = null
    }
}
