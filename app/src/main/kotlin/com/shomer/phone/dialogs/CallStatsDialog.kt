package com.shomer.phone.dialogs

import android.provider.CallLog.Calls
import android.widget.TextView
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.getFormattedDuration
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.PERMISSION_READ_CALL_LOG
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.RadioItem
import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.helpers.RecentsHelper

/** Call counts and talk time for a period, as plain text: no charts, nothing to scroll sideways. */
class CallStatsDialog(val activity: SimpleActivity) {
    init {
        val periods = arrayListOf(
            RadioItem(7, activity.getString(R.string.port_last_days, 7)),
            RadioItem(30, activity.getString(R.string.port_last_days, 30)),
            RadioItem(0, activity.getString(R.string.port_all_calls))
        )
        DpadRadioGroupDialog(activity, periods, -1, R.string.port_call_stats) {
            showStats(it as Int)
        }
    }

    private fun showStats(days: Int) {
        if (!activity.hasPermission(PERMISSION_READ_CALL_LOG)) {
            activity.toast(R.string.phone_history_permission_missing)
            return
        }
        val helper = RecentsHelper(activity)
        var unavailable = false
        helper.getRecentCalls(queryLimit = RecentsHelper.MAX_HISTORY_READ, onUnavailable = { unavailable = true }) { logCalls ->
            if (unavailable || !activity.hasPermission(PERMISSION_READ_CALL_LOG)) {
                activity.runOnUiThread { activity.toast(R.string.phone_history_view_failed) }
                return@getRecentCalls
            }
            val allCalls = runCatching {
                helper.mergedHistory(logCalls, limit = RecentsHelper.MAX_HISTORY_READ)
            }.getOrElse {
                activity.runOnUiThread { activity.toast(R.string.phone_history_view_failed) }
                return@getRecentCalls
            }
            val since = if (days > 0) System.currentTimeMillis() - days * 86_400_000L else 0L
            val calls = allCalls.filter { it.startTS >= since }
            val incoming = calls.filter { it.type == Calls.INCOMING_TYPE }
            val outgoing = calls.filter { it.type == Calls.OUTGOING_TYPE }
            val missed = calls.filter { it.type == Calls.MISSED_TYPE }
            val talkIn = incoming.sumOf { it.duration }
            val talkOut = outgoing.sumOf { it.duration }

            val top = calls.filter { it.duration > 0 && !it.isUnknownNumber }
                .groupBy { helper.exactNumber(it.phoneNumber) ?: it.phoneNumber }
                .map { (_, list) -> list.first().let { it.name.ifEmpty { it.phoneNumber } } to list.sumOf { it.duration } }
                .sortedByDescending { it.second }
                .take(3)

            val lines = ArrayList<String>()
            lines.add(activity.getString(R.string.port_stats_total, calls.size, (talkIn + talkOut).getFormattedDuration(true)))
            lines.add(activity.getString(R.string.port_stats_incoming, incoming.size, talkIn.getFormattedDuration(true)))
            lines.add(activity.getString(R.string.port_stats_outgoing, outgoing.size, talkOut.getFormattedDuration(true)))
            lines.add(activity.getString(R.string.port_stats_missed, missed.size))
            if (top.isNotEmpty()) {
                lines.add("")
                lines.add(activity.getString(R.string.port_stats_most_talked))
                top.forEach { lines.add("${it.first}: ${it.second.getFormattedDuration(true)}") }
            }

            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed || !activity.hasPermission(PERMISSION_READ_CALL_LOG)) {
                    return@runOnUiThread
                }
                val margin = activity.resources.getDimensionPixelSize(org.fossify.commons.R.dimen.activity_margin)
                val view = TextView(activity).apply {
                    text = lines.joinToString("\n")
                    setTextColor(activity.getProperTextColor())
                    setPadding(margin, margin, margin, 0)
                }
                activity.getAlertDialogBuilder()
                    .setPositiveButton(org.fossify.commons.R.string.ok, null)
                    .apply { activity.setupDialogStuff(view, this, R.string.port_call_stats) }
            }
        }
    }
}
