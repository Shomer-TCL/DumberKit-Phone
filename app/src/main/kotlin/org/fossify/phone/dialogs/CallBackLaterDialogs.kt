package org.fossify.phone.dialogs

import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import org.fossify.commons.extensions.toast
import org.fossify.commons.models.RadioItem
import org.fossify.phone.R
import org.fossify.phone.activities.DialerActivity
import org.fossify.phone.activities.SimpleActivity
import org.fossify.phone.helpers.CallBackLater
import java.util.Calendar
import java.util.Date

/** Asks when to be reminded to call this number back, and an optional note. */
class AddCallBackLaterDialog(val activity: SimpleActivity, val number: String, val name: String) {
    init {
        val now = System.currentTimeMillis()
        val minutes = listOf(15, 30, 60, 120, 180)
        val times = ArrayList<Long>()
        val items = ArrayList<RadioItem>()
        minutes.forEach {
            val at = now + it * 60_000L
            val label = if (it < 60) {
                activity.resources.getQuantityString(R.plurals.port_minutes, it, it)
            } else {
                activity.resources.getQuantityString(R.plurals.port_hours, it / 60, it / 60)
            }
            items.add(RadioItem(times.size, activity.getString(R.string.port_in_time, label, formatTime(at))))
            times.add(at)
        }

        val evening = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 19); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }
        if (evening.timeInMillis > now + 60 * 60_000L) {
            items.add(RadioItem(times.size, activity.getString(R.string.port_this_evening, formatTime(evening.timeInMillis))))
            times.add(evening.timeInMillis)
        }

        val tomorrow = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, 1); set(Calendar.HOUR_OF_DAY, 9); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }
        items.add(RadioItem(times.size, activity.getString(R.string.port_tomorrow_morning, formatTime(tomorrow.timeInMillis))))
        times.add(tomorrow.timeInMillis)

        DpadRadioGroupDialog(activity, items, -1, R.string.port_call_back_later) {
            val dueAt = times[it as Int]
            DpadTextInputDialog(activity, R.string.port_note, allowEmpty = true) { note ->
                CallBackLater(activity).add(number, name, dueAt, note)
                activity.toast(activity.getString(R.string.port_call_back_set, formatTime(dueAt)))
            }
        }
    }

    private fun formatTime(at: Long) = formatCallBackTime(activity, at)
}

/** The list of calls to return: pick one to call now or take it off the list. */
class CallBackListDialog(val activity: SimpleActivity) {
    init {
        val helper = CallBackLater(activity)
        val entries = helper.getEntries()
        if (entries.isEmpty()) {
            activity.toast(R.string.port_call_back_list_empty)
        } else {
            val items = ArrayList(entries.mapIndexed { index, entry ->
                val who = entry.name.ifEmpty { entry.number }
                val text = listOf(who, formatCallBackTime(activity, entry.dueAt), entry.note).filter { it.isNotEmpty() }.joinToString(" · ")
                RadioItem(index, text)
            })

            DpadRadioGroupDialog(activity, items, -1, R.string.port_call_back_list) {
                val entry = entries[it as Int]
                val actions = arrayListOf(
                    RadioItem(0, activity.getString(R.string.port_call_now)),
                    RadioItem(1, activity.getString(R.string.port_remove_from_list))
                )
                DpadRadioGroupDialog(activity, actions, -1, 0) { action ->
                    helper.remove(entry.id)
                    if (action == 0) {
                        try {
                            activity.startActivity(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", entry.number, null)).setClass(activity, DialerActivity::class.java))
                        } catch (ignored: Exception) {
                        }
                    } else {
                        CallBackListDialog(activity)
                    }
                }
            }
        }
    }
}

/** "14:30" for today, "Tue 09:00" for another day. */
fun formatCallBackTime(activity: SimpleActivity, at: Long): String {
    val time = DateFormat.getTimeFormat(activity).format(Date(at))
    val today = Calendar.getInstance()
    val day = Calendar.getInstance().apply { timeInMillis = at }
    return if (today.get(Calendar.YEAR) == day.get(Calendar.YEAR) && today.get(Calendar.DAY_OF_YEAR) == day.get(Calendar.DAY_OF_YEAR)) {
        time
    } else {
        "${DateFormat.format("EEE", day)} $time"
    }
}
