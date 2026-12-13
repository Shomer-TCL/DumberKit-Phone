package com.shomer.phone.helpers

import android.app.Activity
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner

/** Asynchronous, activity-owned playback. Recording and its legacy player are not involved. */
internal object VoicemailPlayer {
    private val main = Handler(Looper.getMainLooper())

    private class Session(
        val owner: Activity, val uri: Uri, val player: MediaPlayer,
        val audio: AudioManager, val focus: AudioFocusRequest
    ) {
        var observer: LifecycleEventObserver? = null
    }
    private var current: Session? = null

    fun owns(owner: Activity, uri: Uri) = current?.let { it.owner === owner && it.uri == uri } == true

    fun stop(owner: Activity) = current?.takeIf { it.owner === owner }?.let(::finish)

    fun start(owner: Activity, uri: Uri, valid: () -> Boolean, started: () -> Unit, error: () -> Unit): Boolean {
        if (!valid() || CallManager.getPrimaryCall() != null) return false
        current?.let(::finish)
        val audio = owner.getSystemService(AudioManager::class.java) ?: return false
        val player = MediaPlayer()
        var target: Session? = null
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener({ change ->
                val session = target
                if (change <= AudioManager.AUDIOFOCUS_LOSS_TRANSIENT && session != null) finish(session)
            }, main).build()
        val session = Session(owner, uri, player, audio, request)
        target = session
        current = session
        return runCatching {
            check(audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            session.observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) finish(session)
            }.also { (owner as? LifecycleOwner)?.lifecycle?.addObserver(it) }
            player.setAudioAttributes(attributes)
            player.setDataSource(owner.applicationContext, uri)
            player.setOnPreparedListener {
                if (current !== session) return@setOnPreparedListener
                if (!valid() || CallManager.getPrimaryCall() != null) finish(session)
                else runCatching { it.start() }.onSuccess { started() }.onFailure {
                    finish(session)
                    error()
                }
            }
            player.setOnCompletionListener { finish(session) }
            player.setOnErrorListener { _, _, _ ->
                if (current === session) {
                    finish(session)
                    if (valid()) error()
                }
                true
            }
            player.prepareAsync()
            true
        }.getOrElse { finish(session); false }
    }

    private fun finish(session: Session) {
        if (current !== session) return
        current = null
        session.observer?.let { (session.owner as? LifecycleOwner)?.lifecycle?.removeObserver(it) }
        runCatching { session.player.release() }
        runCatching { session.audio.abandonAudioFocusRequest(session.focus) }
    }
}
