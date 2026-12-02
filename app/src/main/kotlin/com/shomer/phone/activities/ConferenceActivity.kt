package com.shomer.phone.activities

import android.os.Bundle
import android.telecom.Call
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.NavigationIcon
import com.shomer.phone.adapters.ConferenceCallsAdapter
import com.shomer.phone.databinding.ActivityConferenceBinding
import com.shomer.phone.extensions.getStateCompat
import com.shomer.phone.helpers.CallManager
import com.shomer.phone.helpers.CallManagerListener
import com.shomer.phone.models.AudioRoute

class ConferenceActivity : SimpleActivity() {
    private val binding by viewBinding(ActivityConferenceBinding::inflate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        binding.apply {
            setupEdgeToEdge(padBottomSystem = listOf(conferenceList))
            setupMaterialScrollListener(binding.conferenceList, binding.conferenceAppbar)
            conferenceList.adapter = ConferenceCallsAdapter(this@ConferenceActivity, conferenceList, ArrayList(CallManager.getConferenceCalls())) {}
            // keys: the first person has the focus when the screen opens; Back returns to the call
            conferenceList.post { conferenceList.getChildAt(0)?.requestFocus() }
        }
    }

    override fun onResume() {
        super.onResume()
        setupTopAppBar(binding.conferenceAppbar, NavigationIcon.Arrow)
        CallManager.addListener(callListener)
        refreshList()
    }

    override fun onPause() {
        super.onPause()
        CallManager.removeListener(callListener)
    }

    private val callListener = object : CallManagerListener {
        override fun onStateChanged() = refreshList()
        override fun onAudioStateChanged(audioState: AudioRoute) {}
        override fun onPrimaryCallChanged(call: Call) = refreshList()
    }

    /** Someone left or the conference ended while the screen was open: show who is still on it, or go back to the call. */
    private fun refreshList() {
        if (isFinishing || isDestroyed) return
        val current = CallManager.getConferenceCalls().filter { it.getStateCompat() != Call.STATE_DISCONNECTED && it.getStateCompat() != Call.STATE_DISCONNECTING }
        if (current.size <= 1) {
            finish()
            return
        }
        val adapter = binding.conferenceList.adapter as? ConferenceCallsAdapter ?: return
        if (adapter.data == current) return
        val list = binding.conferenceList
        val focusedIndex = list.focusedChild?.let { list.getChildAdapterPosition(it) } ?: -1
        adapter.data.clear()
        adapter.data.addAll(current)
        adapter.notifyDataSetChanged()
        // the focus stays on the list, on the same row (or the last one)
        if (focusedIndex != -1) {
            list.post { list.findViewHolderForAdapterPosition(minOf(focusedIndex, current.size - 1))?.itemView?.requestFocus() }
        }
    }
}
