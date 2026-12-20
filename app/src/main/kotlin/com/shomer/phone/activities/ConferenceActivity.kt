package com.shomer.phone.activities

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.telecom.Call
import com.shomer.phone.adapters.ConferenceCallsAdapter
import com.shomer.phone.databinding.ActivityConferenceBinding
import com.shomer.phone.extensions.hasCapability
import com.shomer.phone.extensions.isConference
import com.shomer.phone.helpers.CallManager
import com.shomer.phone.helpers.CallManagerListener
import com.shomer.phone.models.AudioRoute
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.NavigationIcon
import java.lang.ref.WeakReference
import java.util.UUID

class ConferenceActivity : SimpleActivity() {
    private val binding by viewBinding(ActivityConferenceBinding::inflate)
    private var conference: Call? = null
    private var restoreGeneration = 0L

    companion object {
        private const val EXTRA_SESSION = "conference_session"
        private data class Launch(val token: String, val call: WeakReference<Call>, val expiresAt: Long)
        private var launch: Launch? = null

        /** A Call is process-local. A stale/recreated intent must never pick another conference. */
        internal fun forCall(context: Context, call: Call): Intent {
            val token = UUID.randomUUID().toString()
            launch = Launch(token, WeakReference(call), SystemClock.uptimeMillis() + 3_000L)
            return Intent(context, ConferenceActivity::class.java).putExtra(EXTRA_SESSION, token)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = launch?.takeIf {
            it.token == intent.getStringExtra(EXTRA_SESSION) && SystemClock.uptimeMillis() <= it.expiresAt
        } ?: run { finish(); return }
        launch = null
        conference = target.call.get()
        val parent = currentConference() ?: run { finish(); return }
        setContentView(binding.root)
        binding.apply {
            setupEdgeToEdge(padBottomSystem = listOf(conferenceList))
            setupMaterialScrollListener(conferenceList, conferenceAppbar)
            conferenceList.adapter = ConferenceCallsAdapter(this@ConferenceActivity, conferenceList,
                ArrayList(ConferenceCallsAdapter.participants(parent)), ::currentConference)
            requestFocusAt(0, ConferenceCallsAdapter.participants(parent).firstOrNull())
        }
    }

    private fun currentConference(): Call? {
        val call = conference ?: return null
        return call.takeIf {
            CallManager.getPrimaryCall() === call && call.isConference() &&
                call.hasCapability(Call.Details.CAPABILITY_MANAGE_CONFERENCE)
        }
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing || conference == null) return
        setupTopAppBar(binding.conferenceAppbar, NavigationIcon.Arrow)
        CallManager.addListener(callListener)
        refreshList()
    }

    override fun onPause() {
        CallManager.removeListener(callListener)
        restoreGeneration++
        (binding.conferenceList.adapter as? ConferenceCallsAdapter)?.closeDialogs()
        super.onPause()
    }

    private val callListener = object : CallManagerListener {
        override fun onStateChanged() = refreshList()
        override fun onAudioStateChanged(audioState: AudioRoute) {}
        override fun onPrimaryCallChanged(call: Call) = refreshList()
    }

    private fun refreshList() {
        if (isFinishing || isDestroyed) return
        val adapter = binding.conferenceList.adapter as? ConferenceCallsAdapter ?: return
        val call = currentConference()
        val current = call?.let { ConferenceCallsAdapter.participants(it) }.orEmpty()
        if (current.size <= 1) {
            adapter.closeDialogs()
            finish()
            return
        }
        val list = binding.conferenceList
        val index = list.focusedChild?.let(list::getChildAdapterPosition) ?: -1
        val focused = adapter.data.getOrNull(index)
        if (!adapter.updateParticipants(current)) return
        restoreGeneration++
        if (index >= 0) {
            val next = current.indexOfFirst { it === focused }.takeIf { it >= 0 }
                ?: index.coerceAtMost(current.lastIndex)
            requestFocusAt(next, current[next])
        }
    }

    private fun requestFocusAt(position: Int, expected: Call?) {
        val list = binding.conferenceList
        val marker = ++restoreGeneration
        list.post {
            val adapter = list.adapter as? ConferenceCallsAdapter ?: return@post
            if (expected == null || isFinishing || isDestroyed || marker != restoreGeneration ||
                currentConference() == null || adapter.data.getOrNull(position) !== expected) return@post
            val focused = list.focusedChild
            if (focused != null && list.getChildAdapterPosition(focused) >= 0) return@post
            list.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus()
        }
    }
}
