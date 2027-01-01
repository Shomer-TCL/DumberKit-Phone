package com.shomer.phone.dialogs

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import org.fossify.commons.extensions.getFormattedDuration
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.RadioItem
import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.extensions.startCallIntent
import com.shomer.phone.helpers.VisualVoicemail
import com.shomer.phone.helpers.VoicemailListFocus
import com.shomer.phone.helpers.VisualVoicemail.Voicemail
import com.shomer.phone.helpers.applyOwnedKeypadWindow
import java.util.WeakHashMap

/** One keypad-owned view of the voicemail provider and its exact current message. */
class VoicemailDialog(
    val activity: SimpleActivity,
    private val focusMessageId: Long? = null,
    private val afterDeletePosition: Int? = null,
    val onDone: () -> Unit = {},
) {
    companion object {
        private const val CALL = -1
        private const val MAILBOX = -2
        private const val PLAY = 0
        private const val CALL_BACK = 1
        private const val MARK_READ = 2
        private const val DELETE = 3
        private const val BACK = 4
        private val sessions = WeakHashMap<Activity, Any>()
        private val main = Handler(Looper.getMainLooper())
    }

    private val session = Any()
    private fun valid() = sessions[activity] === session && !activity.isFinishing && !activity.isDestroyed &&
        ((activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false)

    init {
        sessions[activity] = session
        ensureBackgroundThread {
            val rows = VisualVoicemail.load(activity)
            val active = rows.getOrNull()?.isNotEmpty() == true || VisualVoicemail.isServiceActive(activity)
            showWhenReturned { show(rows, active) }
        }
    }

    private fun showWhenReturned(attempt: Int = 0, action: () -> Unit) {
        main.postDelayed({
            if (!valid()) return@postDelayed
            if (activity.hasWindowFocus()) action()
            else if (attempt < 7) showWhenReturned(attempt + 1, action)
        }, if (attempt == 0) 0 else 35)
    }

    private fun show(result: Result<List<Voicemail>>, serviceActive: Boolean) {
        val voicemails = result.getOrDefault(emptyList())
        val items = arrayListOf(RadioItem(CALL, activity.getString(R.string.port_voicemail_call)))
        com.shomer.phone.vvm.MailboxEnrollment.recordProfile(activity)
        if (com.shomer.phone.vvm.MailboxEnrollment.eligibleAccounts(activity).isNotEmpty()) {
            items.add(RadioItem(MAILBOX, activity.getString(R.string.vvm_mailbox_setup)))
        }
        voicemails.forEachIndexed { index, voicemail -> items.add(RadioItem(index, label(voicemail))) }
        when {
            result.isFailure -> activity.toast(R.string.phone_voicemail_unavailable)
            !serviceActive -> activity.toast(R.string.port_voicemail_not_offered)
            voicemails.isEmpty() -> activity.toast(R.string.port_voicemail_empty)
        }
        val focusId = VoicemailListFocus.restoredIndex(voicemails, focusMessageId, afterDeletePosition, Voicemail::id) ?: CALL
        DpadRadioGroupDialog(activity, items, focusId, R.string.port_visual_voicemail, cancelCallback = ::close) { picked ->
            if (!valid()) return@DpadRadioGroupDialog
            val id = picked as Int
            if (id == MAILBOX) {
                close()
                MailboxSetupDialog(activity) { VoicemailDialog(activity, onDone = onDone) }.open()
            } else if (id == CALL) {
                close()
                if (!VisualVoicemail.callVoicemail(activity)) activity.toast(R.string.port_voicemail_failed)
            } else voicemails.getOrNull(id)?.let { showWhenReturned { showActions(it, id) } }
        }
    }

    private fun label(voicemail: Voicemail): String {
        val who = voicemail.number.ifEmpty { activity.getString(R.string.unknown_caller) }
        val time = DateUtils.formatDateTime(
            activity, voicemail.date, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH
        )
        val new = if (voicemail.isRead) "" else "${activity.getString(R.string.port_voicemail_new)} · "
        val pending = if (VisualVoicemail.pending(activity, voicemail)) "${activity.getString(R.string.vvm_mailbox_pending)} · " else ""
        val text = "$pending$new$who · $time · ${voicemail.durationSeconds.toInt().getFormattedDuration()}"
        return if (voicemail.transcription.isNotEmpty()) "$text\n${voicemail.transcription.take(300)}" else text
    }

    private fun showActions(voicemail: Voicemail, position: Int) {
        if (!valid()) return
        val playing = activity.voicemailPlayer.owns(activity, voicemail.uriFor(activity))
        val localMailbox = VisualVoicemail.isMailboxOwned(activity, voicemail)
        val items = arrayListOf(
            RadioItem(PLAY, activity.getString(if (playing) R.string.port_stop else R.string.port_play)),
            RadioItem(CALL_BACK, activity.getString(R.string.port_call_back)),
            RadioItem(MARK_READ, activity.getString(R.string.port_voicemail_mark_heard)),
            RadioItem(DELETE, activity.getString(org.fossify.commons.R.string.delete)),
            RadioItem(BACK, activity.getString(R.string.port_back_to_list))
        )
        val reopen = { showWhenReturned { VoicemailDialog(activity, voicemail.id, onDone = onDone) } }
        DpadRadioGroupDialog(activity, items, PLAY, R.string.port_visual_voicemail, cancelCallback = reopen) { picked ->
            if (!valid()) return@DpadRadioGroupDialog
            when (picked as Int) {
                PLAY -> {
                    if (playing) {
                        activity.voicemailPlayer.stop(activity)
                        showWhenReturned { showActions(voicemail, position) }
                    } else if (!voicemail.hasContent) {
                        ensureBackgroundThread {
                            val requested = VisualVoicemail.requestDownload(activity, voicemail)
                            showWhenReturned {
                                activity.toast(if (requested) (if (localMailbox) R.string.vvm_mailbox_audio_ready else R.string.phone_voicemail_request_sent)
                                    else R.string.phone_voicemail_unavailable)
                                VoicemailDialog(activity, voicemail.id, onDone = onDone)
                            }
                        }
                    } else {
                        val opened = activity.voicemailPlayer.start(activity, voicemail.uriFor(activity),
                            { valid() && (!localMailbox || VisualVoicemail.canStillPlay(activity, voicemail)) }, started = {
                            ensureBackgroundThread { VisualVoicemail.markRead(activity, voicemail) }
                        }, error = { activity.toast(R.string.port_play_failed) })
                        if (!opened) activity.toast(R.string.port_play_failed)
                        showWhenReturned { showActions(voicemail, position) }
                    }
                }
                CALL_BACK -> {
                    if (voicemail.number.isNotEmpty()) {
                        close()
                        activity.startCallIntent(voicemail.number)
                    } else {
                        activity.toast(R.string.port_no_number)
                        showWhenReturned { showActions(voicemail, position) }
                    }
                }
                MARK_READ -> ensureBackgroundThread {
                    val ok = VisualVoicemail.markRead(activity, voicemail)
                    showWhenReturned {
                        if (!ok) activity.toast(R.string.phone_voicemail_unavailable)
                        VoicemailDialog(activity, voicemail.id, onDone = onDone)
                    }
                }
                DELETE -> showWhenReturned {
                    val confirm = AlertDialog.Builder(activity).setTitle(R.string.phone_voicemail_delete_title)
                        .setMessage(label(voicemail))
                        .setNegativeButton(org.fossify.commons.R.string.cancel) { _, _ -> reopen() }
                        .setOnCancelListener { reopen() }
                        .setPositiveButton(org.fossify.commons.R.string.delete) { _, _ ->
                            if (!valid()) return@setPositiveButton
                            activity.voicemailPlayer.stop(activity)
                            ensureBackgroundThread {
                                val deleted = VisualVoicemail.delete(activity, voicemail)
                                showWhenReturned {
                                    if (!deleted) activity.toast(R.string.port_delete_failed)
                                    VoicemailDialog(activity, voicemail.id, afterDeletePosition = position, onDone = onDone)
                                }
                            }
                        }.show()
                    confirm.applyOwnedKeypadWindow(activity)
                    confirm.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
                }
                else -> reopen()
            }
        }
    }

    private fun close() {
        if (sessions[activity] === session) sessions.remove(activity)
        activity.voicemailPlayer.stop(activity)
        onDone()
    }
}
