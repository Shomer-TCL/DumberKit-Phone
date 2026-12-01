package org.fossify.phone.dialogs

import android.app.Activity
import android.text.format.DateUtils
import org.fossify.commons.extensions.toast
import org.fossify.commons.models.RadioItem
import org.fossify.phone.R
import org.fossify.phone.helpers.CallRecorder
import org.fossify.phone.helpers.ClipPlayer
import org.fossify.phone.helpers.Recording

/**
 * The call recordings, newest first, with keys only: pick one to play or stop it, or delete it (asked first, with
 * Cancel picked). With [only] it shows just those (the recordings of one call from the call history); a single one
 * opens straight on its actions.
 */
class RecordingsDialog(
    val activity: Activity,
    val focusId: Int = -1,
    val only: List<Recording>? = null,
    val onDone: () -> Unit = {}
) {
    companion object {
        private const val PLAY = 0
        private const val DELETE = 1
        private const val BACK = 2
        private const val CONFIRM_DELETE = 3
        private const val CANCEL_DELETE = 4
    }

    init {
        show()
    }

    private fun show() {
        // a recording deleted or moved away in a file manager is just left out
        val files = only?.filter { CallRecorder.exists(activity, it) } ?: CallRecorder.recordings(activity)
        if (files.isEmpty()) {
            activity.toast(R.string.port_recordings_none)
            close()
            return
        }

        if (only != null && files.size == 1) {
            showActions(files.first(), 0)
            return
        }

        val items = ArrayList<RadioItem>()
        files.forEachIndexed { index, file -> items.add(RadioItem(index, label(file))) }
        DpadRadioGroupDialog(activity, items, focusId, R.string.port_recordings, cancelCallback = { close() }) { picked ->
            files.getOrNull(picked as Int)?.let { showActions(it, picked) }
        }
    }

    /** "20261130_142501_+15551234567.m4a" shows as "+15551234567 · Nov 30, 2:25 PM". */
    private fun label(file: Recording): String {
        val number = CallRecorder.numberOf(file).ifEmpty { activity.getString(R.string.unknown_caller) }
        val time = DateUtils.formatDateTime(
            activity, CallRecorder.startOf(file), DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH
        )
        val playing = if (ClipPlayer.isPlaying(file.uri)) " ▶" else ""
        return "$number · $time$playing"
    }

    private fun showActions(file: Recording, index: Int) {
        val uri = file.uri
        val playing = ClipPlayer.isPlaying(uri)
        val single = only != null && only.count { CallRecorder.exists(activity, it) } == 1
        val items = arrayListOf(
            RadioItem(PLAY, activity.getString(if (playing) R.string.port_stop else R.string.port_play)),
            RadioItem(DELETE, activity.getString(org.fossify.commons.R.string.delete)),
            RadioItem(BACK, activity.getString(if (single) org.fossify.commons.R.string.close else R.string.port_back_to_list))
        )
        val reopenList: () -> Unit = {
            if (single) close() else RecordingsDialog(activity, index, only, onDone)
        }
        DpadRadioGroupDialog(activity, items, PLAY, R.string.port_recordings, cancelCallback = { reopenList() }) { picked ->
            when (picked as Int) {
                PLAY -> {
                    if (!playing && !CallRecorder.exists(activity, file)) {
                        // deleted or moved away since the list was shown
                        activity.toast(R.string.port_recording_missing)
                        RecordingsDialog(activity, -1, only, onDone)
                    } else {
                        if (playing) {
                            ClipPlayer.stop()
                        } else if (!ClipPlayer.play(activity, uri)) {
                            activity.toast(R.string.port_play_failed)
                        }
                        showActions(file, index)
                    }
                }

                DELETE -> confirmDelete(file, index)

                else -> reopenList()
            }
        }
    }

    /** Asks before deleting; Cancel is picked, so a stray OK keeps the recording. */
    private fun confirmDelete(file: Recording, index: Int) {
        val items = arrayListOf(
            RadioItem(CONFIRM_DELETE, activity.getString(org.fossify.commons.R.string.delete)),
            RadioItem(CANCEL_DELETE, activity.getString(org.fossify.commons.R.string.cancel))
        )
        DpadRadioGroupDialog(activity, items, CANCEL_DELETE, R.string.port_delete_recording_confirm, cancelCallback = {
            showActions(file, index)
        }) { picked ->
            if (picked as Int == CONFIRM_DELETE) {
                if (ClipPlayer.isPlaying(file.uri)) {
                    ClipPlayer.stop()
                }
                if (!CallRecorder.delete(activity, file)) {
                    activity.toast(R.string.port_delete_failed)
                }
                RecordingsDialog(activity, -1, only, onDone)
            } else {
                showActions(file, index)
            }
        }
    }

    private fun close() {
        ClipPlayer.stop()
        onDone()
    }
}
