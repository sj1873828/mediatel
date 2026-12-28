package com.sj1873828.mediatel

import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import `is`.xyz.mpv.BaseMPVView
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode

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
            MediatelMpvView(c, startSec).apply {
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
                holder.start(ctx, this, url, speed,
                    onBuffering, onStatus, onError, onEnded)
                requestFocus()
            }
        },
        modifier = modifier
    )
}

private class MediatelMpvView(
    ctx: android.content.Context, private val startSec: Long
) : BaseMPVView(ctx, null) {
    override fun initOptions() {
        mpv.setOptionString("vo", "gpu")
        mpv.setOptionString("hwdec", "mediacodec-copy")
        mpv.setOptionString("ao", "audiotrack")
        mpv.setOptionString("cache", "yes")
        mpv.setOptionString("demuxer-max-bytes", "64MiB")
        mpv.setOptionString("demuxer-max-back-bytes", "16MiB")
        if (startSec > 5) mpv.setOptionString("start", startSec.toString())
    }
    override fun postInitOptions() { }
}

private class MpvHolder : MPV.EventObserver {
    private var view: MediatelMpvView? = null
    private var onBuffering: (Boolean) -> Unit = {}
    private var onStatus: (String) -> Unit = {}
    private var onError: (String) -> Unit = {}
    private var onEnded: () -> Unit = {}

    override fun event(eventId: Int, data: MPVNode) {
        when (eventId) {
            MPV.mpvEvent.MPV_EVENT_FILE_LOADED -> {
                onBuffering(false)
                onStatus("MPV interno reproduciendo")
            }
            MPV.mpvEvent.MPV_EVENT_END_FILE -> onEnded()
        }
    }
    override fun eventProperty(property: String) {}
    override fun eventProperty(property: String, value: Long) {}
    override fun eventProperty(property: String, value: Boolean) {
        if (property == "paused-for-cache") onBuffering(value)
    }
    override fun eventProperty(property: String, value: String) {}
    override fun eventProperty(property: String, value: Double) {}
    override fun eventProperty(property: String, value: MPVNode) {}

    fun start(
        ctx: android.content.Context, view: MediatelMpvView, url: String,
        speed: Float,
        onBuffering: (Boolean) -> Unit, onStatus: (String) -> Unit,
        onError: (String) -> Unit, onEnded: () -> Unit
    ) {
        this.view = view
        this.onBuffering = onBuffering; this.onStatus = onStatus
        this.onError = onError; this.onEnded = onEnded
        try {
            view.initialize(ctx.filesDir.path, ctx.cacheDir.path)
            view.mpv.addObserver(this)
            view.mpv.observeProperty(
                "paused-for-cache", MPV.mpvFormat.MPV_FORMAT_FLAG)
            view.playFile(url)
            if (speed != 1f) view.mpv.setPropertyDouble("speed", speed.toDouble())
        } catch (e: Exception) {
            onError("No se pudo iniciar MPV interno: ${e.message}")
        }
    }

    fun togglePause() {
        val mpv = view?.mpv ?: return
        try {
            val paused = mpv.getPropertyBoolean("pause") ?: false
            mpv.setPropertyBoolean("pause", !paused)
        } catch (e: Exception) { }
    }

    fun seekBy(seconds: Int) {
        try { view?.mpv?.command("seek", seconds.toString(), "relative") }
        catch (e: Exception) { }
    }

    fun setSpeed(speed: Float) {
        try { view?.mpv?.setPropertyDouble("speed", speed.toDouble()) }
        catch (e: Exception) { }
    }

    fun cycleTrack(property: String): String? {
        val mpv = view?.mpv ?: return null
        return try {
            mpv.command("cycle", property)
            if (property == "aid") "Audio: siguiente pista (MPV)"
            else "Subtítulos: siguiente pista (MPV)"
        } catch (e: Exception) { null }
    }

    fun positionSec(): Long =
        try { view?.mpv?.getPropertyLong("time-pos") ?: 0 } catch (e: Exception) { 0 }
    fun durationSec(): Long =
        try { view?.mpv?.getPropertyLong("duration") ?: 0 } catch (e: Exception) { 0 }

    fun release() {
        try { view?.mpv?.removeObserver(this) } catch (e: Exception) { }
        try { view?.destroy() } catch (e: Exception) { }
        view = null
    }
}
