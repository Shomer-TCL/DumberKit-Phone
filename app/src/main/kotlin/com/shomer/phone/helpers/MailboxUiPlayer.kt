package com.shomer.phone.helpers

import android.app.Activity
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper

/** The player owns exactly one local source, one audio focus lease and one device preference.
 * No global audio mode/speaker mutations; a call or loss of focus releases the session. */
internal class MailboxUiPlayer {
    private val main = Handler(Looper.getMainLooper())
    private data class Session(val player: MediaPlayer, val manager: AudioManager,
        val focus: AudioFocusRequest, val changed: () -> Unit, var prepared: Boolean = false)
    private var current: Session? = null
    val ownsAudio get() = current != null
    val playing get() = current?.takeIf { it.prepared }?.let { runCatching { it.player.isPlaying }.getOrDefault(false) } == true
    val position get() = current?.takeIf { it.prepared }?.let { runCatching { it.player.currentPosition }.getOrDefault(0) } ?: 0
    val duration get() = current?.takeIf { it.prepared }?.let { runCatching { it.player.duration }.getOrDefault(0) } ?: 0

    fun start(owner: Activity, uri: Uri, speaker: Boolean, valid: () -> Boolean,
        started: () -> Unit, error: () -> Unit, changed: () -> Unit): Boolean {
        stop()
        if (CallManager.getPrimaryCall() != null || !valid()) return false
        val manager = owner.getSystemService(AudioManager::class.java) ?: return false
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val media = MediaPlayer()
        var target: Session? = null
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes).setOnAudioFocusChangeListener({ change ->
                if (change < 0 && current === target) stop()
            }, main).build()
        val session = Session(media, manager, focus, changed)
        target = session
        current = session
        return runCatching {
            check(manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            media.setAudioAttributes(attributes)
            route(speaker)
            media.setDataSource(owner.applicationContext, uri)
            media.setOnPreparedListener {
                if (current !== session) return@setOnPreparedListener
                if (!valid() || CallManager.getPrimaryCall() != null) { stop(); return@setOnPreparedListener }
                session.prepared = true
                runCatching { it.start() }.onSuccess { started(); changed() }.onFailure { stop(); error() }
            }
            media.setOnCompletionListener { if (current === session) { stop(); changed() } }
            media.setOnErrorListener { _, _, _ -> if (current === session) { stop(); error() }; true }
            media.prepareAsync()
            true
        }.getOrElse { stop(); false }
    }
    fun toggle() {
        val session = current?.takeIf { it.prepared } ?: return
        if (CallManager.getPrimaryCall() != null) { stop(); return }
        runCatching { if (session.player.isPlaying) session.player.pause() else session.player.start() }
            .onFailure { stop() }
        session.changed()
    }
    fun seek(delta: Int) {
        val session = current?.takeIf { it.prepared } ?: return
        runCatching {
            val at = (session.player.currentPosition.toLong() + delta).coerceIn(0,session.player.duration.coerceAtLeast(0).toLong())
            session.player.seekTo(at, MediaPlayer.SEEK_CLOSEST)
        }
        session.changed()
    }
    fun route(speaker: Boolean): Boolean {
        val session = current ?: return true
        val type = if (speaker) AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
        val device = session.manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == type }
            ?: return false
        return runCatching { session.player.setPreferredDevice(device) }.getOrDefault(false)
    }
    fun stop() {
        val session = current ?: return
        current = null
        runCatching { session.player.release() }
        runCatching { session.manager.abandonAudioFocusRequest(session.focus) }
        session.changed()
    }
}
