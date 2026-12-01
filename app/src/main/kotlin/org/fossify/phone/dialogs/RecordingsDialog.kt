package org.fossify.phone.dialogs

import android.app.Activity
import android.net.Uri
import android.text.format.DateUtils
import org.fossify.commons.extensions.toast
import org.fossify.commons.models.RadioItem
import org.fossify.phone.R
import org.fossify.phone.helpers.CallRecorder
import org.fossify.phone.helpers.ClipPlayer
import java.io.File

/** The call recordings, newest first, with keys only: pick one to play or stop it, or delete it. */
class RecordingsDialog(val activity: Activity, val focusId: Int = -1, val onDone: () -> Unit = {}) {
    companion object {
        private const val PLAY = 0
        private const val DELETE = 1
        private const val BACK = 2
    }

    init {
        show()
    }

    private fun show() {
        val files = CallRecorder.recordings(activity)
        if (files.isEmpty()) {
            activity.toast(R.string.port_recordings_none)
            onDone()
            return
        }

        val items = ArrayList<RadioItem>()
        files.forEachIndexed { index, file -> items.add(RadioItem(index, label(file))) }
        DpadRadioGroupDialog(activity, items, focusId, R.string.port_recordings, cancelCallback = { close() }) { picked ->
            files.getOrNull(picked as Int)?.let { showActions(it, picked) }
        }
    }

    /** "20261130_142501_+15551234567.m4a" shows as "+15551234567 · Nov 30, 2:25 PM". */
    private fun label(file: File): String {
        val number = file.nameWithoutExtension.split('_').getOrNull(2)?.takeIf { it != "unknown" }
            ?: activity.getString(R.string.unknown_caller)
        val time = DateUtils.formatDateTime(
            activity, file.lastModified(), DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH
        )
        val playing = if (ClipPlayer.isPlaying(Uri.fromFile(file))) " ▶" else ""
        return "$number · $time$playing"
    }

    private fun showActions(file: File, index: Int) {
        val uri = Uri.fromFile(file)
        val playing = ClipPlayer.isPlaying(uri)
        val items = arrayListOf(
            RadioItem(PLAY, activity.getString(if (playing) R.string.port_stop else R.string.port_play)),
            RadioItem(DELETE, activity.getString(org.fossify.commons.R.string.delete)),
            RadioItem(BACK, activity.getString(R.string.port_back_to_list))
        )
        val reopenList = { RecordingsDialog(activity, index, onDone) }
        DpadRadioGroupDialog(activity, items, PLAY, R.string.port_recordings, cancelCallback = { reopenList() }) { picked ->
            when (picked as Int) {
                PLAY -> {
                    if (playing) {
                        ClipPlayer.stop()
                    } else if (!ClipPlayer.play(activity, uri)) {
                        activity.toast(R.string.port_play_failed)
                    }
                    showActions(file, index)
                }

                DELETE -> {
                    if (playing) {
                        ClipPlayer.stop()
                    }
                    if (!file.delete()) {
                        activity.toast(R.string.port_delete_failed)
                    }
                    RecordingsDialog(activity, -1, onDone)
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
