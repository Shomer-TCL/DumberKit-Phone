package org.fossify.phone.helpers

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri

/** Plays one recording or voicemail at a time, through the loudspeaker or the earpiece as the phone routes media. */
object ClipPlayer {
    private var player: MediaPlayer? = null
    var playingUri: Uri? = null
        private set

    fun isPlaying(uri: Uri) = playingUri == uri && player != null

    /** False when the clip can't be played (missing, not downloaded yet, a format the phone doesn't know). */
    fun play(context: Context, uri: Uri, onEnd: () -> Unit = {}): Boolean {
        stop()
        val mediaPlayer = MediaPlayer()
        return try {
            mediaPlayer.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            mediaPlayer.setDataSource(context.applicationContext, uri)
            mediaPlayer.setOnCompletionListener {
                stop()
                onEnd()
            }
            mediaPlayer.prepare()
            mediaPlayer.start()
            player = mediaPlayer
            playingUri = uri
            true
        } catch (e: Exception) {
            mediaPlayer.release()
            false
        }
    }

    fun stop() {
        try {
            player?.stop()
        } catch (ignored: Exception) {
        }
        try {
            player?.release()
        } catch (ignored: Exception) {
        }
        player = null
        playingUri = null
    }
}
