package com.shomer.phone.activities

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import org.fossify.commons.helpers.TAB_CALL_HISTORY
import com.shomer.phone.dialogs.showMissedHistoryPreview
import com.shomer.phone.extensions.config
import org.fossify.commons.extensions.launchSendSMSIntent
import com.shomer.phone.helpers.*

/** An old shade card can open history, but it never calls/messages another caller or marks newer misses seen. */
class MissedCallActionActivity : SimpleActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            finish()
            return
        }
        val token = intent.getStringExtra(MissedCallNotifier.EXTRA_EVENT)
        val actionOpened = runCatching {
            when (intent.action) {
                MISSED_CALL_ACTION_CALL_BACK -> {
                    val number = MissedCallNotifier.takeDestination(token) ?: return@runCatching false
                    // Callback is a preview, not an immediate placeCall from a persisted card.
                    startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))
                        .setClass(this, DialpadActivity::class.java).apply {
                            if (canReorderDialpad(this@MissedCallActionActivity)) addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                        })
                    true
                }
                MISSED_CALL_ACTION_MESSAGE -> {
                    val number = MissedCallNotifier.takeDestination(token) ?: return@runCatching false
                    launchSendSMSIntent(number)
                    true
                }
                else -> false
            }
        }.getOrDefault(false)
        if (!actionOpened && intent.action in setOf(
                MISSED_CALL_ACTION_OPEN, MISSED_CALL_ACTION_CALL_BACK, MISSED_CALL_ACTION_MESSAGE
            ) && TAB_CALL_HISTORY !in visibleTabs(config.showTabs)
        ) {
            // Stay inside the existing non-exported notification entry point. Closing the
            // read-only preview returns to the previous screen and keeps the saved tabs intact.
            if (!showMissedHistoryPreview(onShown = { acknowledge(token) })) finish()
            return
        }
        val opened = actionOpened || runCatching {
            startActivity(Intent(this, MainActivity::class.java).apply {
                putExtra(EXTRA_SHOW_MISSED_CALLS, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            })
        }.isSuccess
        if (opened) acknowledge(token)
        finish()
    }

    private fun acknowledge(token: String?) =
        MissedCallNotifier(this).acknowledge(token, MissedCallNotifier.coverOf(intent))
}
