package org.fossify.phone.dialogs

import android.app.Activity
import android.text.format.DateUtils
import org.fossify.commons.extensions.getFormattedDuration
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.RadioItem
import org.fossify.phone.R
import org.fossify.phone.activities.SimpleActivity
import org.fossify.phone.extensions.startCallIntent
import org.fossify.phone.helpers.ClipPlayer
import org.fossify.phone.helpers.VisualVoicemail
import org.fossify.phone.helpers.VisualVoicemail.Voicemail

/**
 * Voicemail with keys only: "Call voicemail" on top, then the visual voicemails, newest first (new ones marked).
 * A voicemail opens its choices: play or stop, call back, mark as heard, delete.
 */
class VoicemailDialog(val activity: Activity, val focusId: Int = CALL, val onDone: () -> Unit = {}) {
    companion object {
        private const val CALL = -1

        private const val PLAY = 0
        private const val CALL_BACK = 1
        private const val MARK_READ = 2
        private const val DELETE = 3
        private const val BACK = 4
    }

    init {
        ensureBackgroundThread {
            val voicemails = VisualVoicemail.list(activity)
            val active = voicemails.isNotEmpty() || VisualVoicemail.isServiceActive(activity)
            activity.runOnUiThread { show(voicemails, active) }
        }
    }

    private fun show(voicemails: List<Voicemail>, serviceActive: Boolean) {
        if (activity.isFinishing || activity.isDestroyed) {
            return
        }

        val items = arrayListOf(RadioItem(CALL, activity.getString(R.string.port_voicemail_call)))
        voicemails.forEachIndexed { index, voicemail -> items.add(RadioItem(index, label(voicemail))) }
        if (!serviceActive) {
            activity.toast(R.string.port_voicemail_not_offered)
        } else if (voicemails.isEmpty()) {
            activity.toast(R.string.port_voicemail_empty)
        }

        DpadRadioGroupDialog(activity, items, focusId, R.string.port_visual_voicemail, cancelCallback = { close() }) { picked ->
            val id = picked as Int
            if (id == CALL) {
                close()
                if (!VisualVoicemail.callVoicemail(activity)) {
                    activity.toast(R.string.port_voicemail_failed)
                }
            } else {
                voicemails.getOrNull(id)?.let { showActions(it, id) }
            }
        }
    }

    private fun label(voicemail: Voicemail): String {
        val who = voicemail.number.ifEmpty { activity.getString(R.string.unknown_caller) }
        val time = DateUtils.formatDateTime(
            activity, voicemail.date, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH
        )
        val new = if (voicemail.isRead) "" else "${activity.getString(R.string.port_voicemail_new)} · "
        val text = "$new$who · $time · ${voicemail.durationSeconds.toInt().getFormattedDuration()}"
        return if (voicemail.transcription.isNotEmpty()) "$text\n${voicemail.transcription}" else text
    }

    private fun showActions(voicemail: Voicemail, index: Int) {
        val playing = ClipPlayer.isPlaying(voicemail.uri)
        val items = arrayListOf(
            RadioItem(PLAY, activity.getString(if (playing) R.string.port_stop else R.string.port_play)),
            RadioItem(CALL_BACK, activity.getString(R.string.port_call_back)),
            RadioItem(MARK_READ, activity.getString(R.string.port_voicemail_mark_heard)),
            RadioItem(DELETE, activity.getString(org.fossify.commons.R.string.delete)),
            RadioItem(BACK, activity.getString(R.string.port_back_to_list))
        )
        val reopenList = { VoicemailDialog(activity, index, onDone) }
        DpadRadioGroupDialog(activity, items, PLAY, R.string.port_visual_voicemail, cancelCallback = { reopenList() }) { picked ->
            when (picked as Int) {
                PLAY -> {
                    if (playing) {
                        ClipPlayer.stop()
                    } else if (!voicemail.hasContent) {
                        VisualVoicemail.requestDownload(activity, voicemail)
                        activity.toast(R.string.port_voicemail_downloading)
                    } else if (ClipPlayer.play(activity, voicemail.uri)) {
                        VisualVoicemail.markRead(activity, voicemail)
                    } else {
                        activity.toast(R.string.port_play_failed)
                    }
                    showActions(voicemail.copy(isRead = voicemail.isRead || ClipPlayer.isPlaying(voicemail.uri)), index)
                }

                CALL_BACK -> {
                    ClipPlayer.stop()
                    val simple = activity as? SimpleActivity
                    if (voicemail.number.isNotEmpty() && simple != null) {
                        close()
                        simple.startCallIntent(voicemail.number)
                    } else {
                        activity.toast(R.string.port_no_number)
                        showActions(voicemail, index)
                    }
                }

                MARK_READ -> ensureBackgroundThread {
                    VisualVoicemail.markRead(activity, voicemail)
                    activity.runOnUiThread { reopenList() }
                }

                DELETE -> {
                    if (ClipPlayer.isPlaying(voicemail.uri)) {
                        ClipPlayer.stop()
                    }
                    ensureBackgroundThread {
                        val deleted = VisualVoicemail.delete(activity, voicemail)
                        activity.runOnUiThread {
                            if (!deleted) {
                                activity.toast(R.string.port_delete_failed)
                            }
                            VoicemailDialog(activity, CALL, onDone)
                        }
                    }
                }

                else -> reopenList()
            }
        }
    }

    private fun close() {
        ClipPlayer.stop()
        onDone()
    }
}
