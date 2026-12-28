package com.sj1873828.mediatel

import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import dev.jdtech.mpv.MPVLib

// Reproductor interno MPV (libmpv integrada en el paquete,
// 1.0.33): máxima compatibilidad de códecs de vídeo y audio
// multicanal, como VLC pero con el motor de mpv. Lee del mismo
// servidor local 127.0.0.1 por rangos. Autor: Eva

@Composable
fun MpvPlayerView(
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
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    val holder = remember(url) { MpvHolder() }

    LaunchedEffect(audioCycleTick) {
        if (audioCycleTick > 0) holder.cycleTrack("aid")?.let(onStatus)
    }
    LaunchedEffect(subtitleCycleTick) {
        if (subtitleCycleTick > 0) holder.cycleTrack("sid")?.let(onStatus)
    }
    LaunchedEffect(speed) { holder.setSpeed(speed) }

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
            SurfaceView(c).apply {
                isFocusable = true; isFocusableInTouchMode = true
                setOnClickListener { holder.togglePause() }
                setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) false
                    else when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { holder.togglePause(); true }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> { holder.seekBy(10); true }
                        KeyEvent.KEYCODE_DPAD_LEFT -> { holder.seekBy(-10); true }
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

private class MpvHolder : MPVLib.EventObserver {
    private var mpv: MPVLib? = null
    private var onBuffering: (Boolean) -> Unit = {}
    private var onStatus: (String) -> Unit = {}
    private var onError: (String) -> Unit = {}
    private var onEnded: () -> Unit = {}

    override fun event(eventId: Int) {
        when (eventId) {
            MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> {
                onBuffering(false)
                onStatus("MPV interno reproduciendo")
            }
            MPVLib.MpvEvent.MPV_EVENT_END_FILE -> onEnded()
        }
    }

    override fun eventEndFile(reason: Int, error: Int) {
        if (error != 0) onError("MPV interno no pudo reproducir este archivo.")
    }

    override fun eventProperty(property: String) {}
    override fun eventProperty(property: String, value: Long) {}
    override fun eventProperty(property: String, value: Double) {}
    override fun eventProperty(property: String, value: Boolean) {
        if (property == "paused-for-cache") onBuffering(value)
    }
    override fun eventProperty(property: String, value: String) {}

    fun start(
        ctx: android.content.Context, view: SurfaceView, url: String,
        startSec: Long, speed: Float,
        onBuffering: (Boolean) -> Unit, onStatus: (String) -> Unit,
        onError: (String) -> Unit, onEnded: () -> Unit
    ) {
        this.onBuffering = onBuffering; this.onStatus = onStatus
        this.onError = onError; this.onEnded = onEnded
        try {
            val player = MPVLib.create(ctx)
            if (player == null) {
                onError("No se pudo crear MPV interno en este dispositivo.")
                return
            }
            mpv = player
            player.setOptionString("vo", "gpu")
            player.setOptionString("hwdec", "mediacodec-copy")
            player.setOptionString("ao", "audiotrack")
            player.setOptionString("cache", "yes")
            player.setOptionString("demuxer-max-bytes", "64MiB")
            player.setOptionString("demuxer-max-back-bytes", "16MiB")
            if (startSec > 5) player.setOptionString("start", startSec.toString())
            player.init()
            player.addObserver(this)
            player.observeProperty("paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
            view.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    try {
                        player.attachSurface(holder.surface)
                        player.setPropertyString("force-window", "yes")
                        player.command(arrayOf("loadfile", url))
                        if (speed != 1f) player.setPropertyDouble("speed", speed.toDouble())
                    } catch (e: Exception) {
                        onError("MPV interno: ${e.message}")
                    }
                }
                override fun surfaceChanged(
                    holder: SurfaceHolder, format: Int, width: Int, height: Int
                ) {
                    try { player.setPropertyString("android-surface-size", "${width}x$height") }
                    catch (e: Exception) { }
                }
                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    try {
                        player.setPropertyString("force-window", "no")
                        player.detachSurface()
                    } catch (e: Exception) { }
                }
            })
            if (view.holder.surface?.isValid == true) {
                player.attachSurface(view.holder.surface)
                player.command(arrayOf("loadfile", url))
            }
        } catch (e: Exception) {
            onError("No se pudo iniciar MPV interno: ${e.message}")
        }
    }

    fun togglePause() {
        val player = mpv ?: return
        try {
            val paused = player.getPropertyBoolean("pause") ?: false
            player.setPropertyBoolean("pause", !paused)
        } catch (e: Exception) { }
    }

    fun seekBy(seconds: Int) {
        try { mpv?.command(arrayOf("seek", seconds.toString(), "relative")) }
        catch (e: Exception) { }
    }

    fun setSpeed(speed: Float) {
        try { mpv?.setPropertyDouble("speed", speed.toDouble()) }
        catch (e: Exception) { }
    }

    fun cycleTrack(property: String): String? {
        val player = mpv ?: return null
        return try {
            player.command(arrayOf("cycle", property))
            if (property == "aid") "Audio: siguiente pista (MPV)"
            else "Subtítulos: siguiente pista (MPV)"
        } catch (e: Exception) { null }
    }

    fun positionSec(): Long =
        try { mpv?.getPropertyLong("time-pos") ?: 0 } catch (e: Exception) { 0 }
    fun durationSec(): Long =
        try { mpv?.getPropertyLong("duration") ?: 0 } catch (e: Exception) { 0 }

    fun release() {
        try { mpv?.removeObserver(this) } catch (e: Exception) { }
        try { mpv?.command(arrayOf("stop")) } catch (e: Exception) { }
        try { mpv?.detachSurface() } catch (e: Exception) { }
        try { mpv?.destroy() } catch (e: Exception) { }
        mpv = null
    }
}
