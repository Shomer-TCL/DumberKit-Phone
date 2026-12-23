package com.shomer.phone.fragments

import android.content.Context
import android.provider.CallLog.Calls
import android.util.AttributeSet
import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beGoneIf
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.beVisible
import com.shomer.phone.extensions.getShomerContactsCursor
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.isVisible
import org.fossify.commons.extensions.underlineText
import org.fossify.commons.helpers.ContactsHelper
import org.fossify.commons.helpers.MyContactsContentProvider
import org.fossify.commons.helpers.PERMISSION_READ_CALL_LOG
import org.fossify.commons.helpers.SMT_PRIVATE
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.contacts.Contact
import com.shomer.phone.R
import com.shomer.phone.activities.MainActivity
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.adapters.RecentCallsAdapter
import com.shomer.phone.databinding.FragmentRecentsBinding
import com.shomer.phone.extensions.config
import com.shomer.phone.extensions.runAfterAnimations
import com.shomer.phone.extensions.startAddContactIntent
import com.shomer.phone.extensions.startContactDetailsIntent
import com.shomer.phone.helpers.CALL_FILTER_ALL
import com.shomer.phone.helpers.CALL_FILTER_CONTACTS
import com.shomer.phone.helpers.CALL_FILTER_INCOMING
import com.shomer.phone.helpers.CALL_FILTER_MISSED
import com.shomer.phone.helpers.isMissedHistoryType
import com.shomer.phone.helpers.CALL_FILTER_OUTGOING
import com.shomer.phone.helpers.CallHistoryPolicy
import com.shomer.phone.helpers.HistoryViewer
import com.shomer.phone.helpers.MissedCallNotifier
import com.shomer.phone.helpers.RecentsHelper
import com.shomer.phone.helpers.RecentsSearchGeneration
import com.shomer.phone.helpers.applyDpadFocusHighlight
import com.shomer.phone.interfaces.RefreshItemsListener
import com.shomer.phone.models.CallLogItem
import com.shomer.phone.models.HistoryIdentity
import com.shomer.phone.models.RecentCall

class RecentsFragment(
    context: Context, attributeSet: AttributeSet,
) : MyViewPagerFragment<MyViewPagerFragment.RecentsInnerBinding>(context, attributeSet), RefreshItemsListener {

    private lateinit var binding: FragmentRecentsBinding
    private var allRecentCalls = listOf<CallLogItem>()
    private var recentsAdapter: RecentCallsAdapter? = null

    // Search state and UI updates are confined to the main thread.
    private var searchQuery: String? = null
    private val searchGeneration = RecentsSearchGeneration()
    private var historyLimit = RecentsHelper.QUERY_LIMIT
    private var historyLoading = false
    private var hasMoreHistory = true

    /** Which calls the list shows (all, missed, incoming, outgoing, from contacts); not kept after the app closes. */
    var callFilter = CALL_FILTER_ALL
        private set
    private var recentsHelper = RecentsHelper(context)

    override fun onFinishInflate() {
        super.onFinishInflate()
        binding = FragmentRecentsBinding.bind(this)
        innerBinding = RecentsInnerBinding(binding)
    }

    override fun setupFragment() {
        val placeholderResId = if (context.hasPermission(PERMISSION_READ_CALL_LOG)) {
            R.string.no_previous_calls
        } else {
            R.string.could_not_access_the_call_history
        }

        binding.recentsPlaceholder.text = context.getString(placeholderResId)
        binding.recentsPlaceholder2.apply {
            underlineText()
            setOnClickListener {
                requestCallLogPermission()
            }
        }

        // the kind of calls shown, on top of the list: ← / → change it, OK lists them all
        binding.recentsFilterStrip.apply {
            applyDpadFocusHighlight()
            setOnClickListener {
                (activity as? MainActivity)?.showCallFilterDialog()
            }
        }
        updateFilterStrip()
        binding.recentsList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) {
                if (dy > 0) maybeLoadOlder()

            }
        })
    }

    private fun maybeLoadOlder(shortList: Boolean = false) {
        if (!isAttachedToWindow || !isShown || searchQuery != null || callFilter != CALL_FILTER_ALL ||
            historyLoading || !hasMoreHistory || historyLimit >= RecentsHelper.MAX_HISTORY_READ) return
        val list = binding.recentsList
        val manager = list.layoutManager as? LinearLayoutManager ?: return
        if (manager.itemCount == 0 ||
            (shortList && (list.canScrollVertically(-1) || list.canScrollVertically(1))) ||
            manager.findLastVisibleItemPosition() < manager.itemCount - 5) return
        val increment = if (shortList) historyLimit else RecentsHelper.QUERY_LIMIT
        historyLimit = (historyLimit + increment).coerceAtMost(RecentsHelper.MAX_HISTORY_READ)
        refreshCallLog()
    }

    private fun updateFilterStrip() {
        binding.recentsFilterStrip.apply {
            text = context.getString(R.string.port_filter_strip, context.getString(MainActivity.callFilterNames[callFilter]))
            beVisibleIf(context.hasPermission(PERMISSION_READ_CALL_LOG))
        }
    }

    /** ← / → on the strip above the list: the next or previous kind of calls. */
    fun stepCallFilter(delta: Int) {
        val count = MainActivity.callFilterNames.size
        setCallFilter((callFilter + delta + count) % count)
    }

    /** Puts the focus on the strip above the list, if it is there. */
    fun focusFilterStrip(): Boolean {
        val strip = binding.recentsFilterStrip
        return strip.isVisible() && strip.requestFocus()
    }

    /** True when the focus is on the strip above the list. */
    fun isFilterStripFocused(): Boolean = binding.recentsFilterStrip.isFocused

    override fun setupColors(textColor: Int, primaryColor: Int, properPrimaryColor: Int) {
        binding.recentsPlaceholder.setTextColor(textColor)
        binding.recentsPlaceholder2.setTextColor(properPrimaryColor)
        binding.recentsFilterStrip.setTextColor(textColor)

        recentsAdapter?.apply {
            updateTextColor(textColor)
            initDrawables()
        }
    }

    override fun refreshItems(invalidate: Boolean, callback: (() -> Unit)?) {
        if (invalidate) {
            allRecentCalls = emptyList()
            invalidations++
            searchGeneration.invalidate()
        }

        if (invalidate) historyLimit = RecentsHelper.QUERY_LIMIT
        refreshCallLog(callback = callback)
    }

    override fun onSearchClosed() {
        searchQuery = null
        searchGeneration.invalidate()
        historyLimit = RecentsHelper.QUERY_LIMIT
        refreshCallLog()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (activity != null && searchQuery != null) updateSearchResult()
    }

    override fun onDetachedFromWindow() {
        searchGeneration.invalidate()
        refreshGeneration++
        historyLoading = false
        super.onDetachedFromWindow()
    }

    fun setCallFilter(filter: Int) {
        if (filter == callFilter) {
            return
        }

        callFilter = filter
        searchGeneration.invalidate()
        updateFilterStrip()
        if (filter != CALL_FILTER_ALL || historyLimit < RecentsHelper.MAX_HISTORY_READ) refreshCallLog()
        if (allRecentCalls.isEmpty()) {
            // the calls are still loading, they show up filtered
            return
        }

        if (searchQuery == null) {
            gotRecents(allRecentCalls)
            binding.recentsList.scrollToPosition(0)
        } else {
            updateSearchResult()
        }
    }

    private fun matchesCallFilter(call: RecentCall, filter: Int) = when (filter) {
        CALL_FILTER_MISSED -> isMissedHistoryType(call.type)
        CALL_FILTER_INCOMING -> call.type == Calls.INCOMING_TYPE
        CALL_FILTER_OUTGOING -> call.type == Calls.OUTGOING_TYPE
        CALL_FILTER_CONTACTS -> !call.isUnknownNumber && call.name.isNotEmpty() && call.name != call.phoneNumber
        else -> true
    }

    private fun applyCallFilter(items: List<CallLogItem>): List<CallLogItem> {
        if (callFilter == CALL_FILTER_ALL) {
            return items
        }

        val filtered = CallHistoryPolicy.filteredLeaves(items.filterIsInstance<RecentCall>()) {
            matchesCallFilter(it, callFilter)
        }
        return groupCallsByDate(if (context.config.groupSubsequentCalls) recentsHelper.groupSubsequentCalls(filtered)
            else filtered)
    }

    override fun onSearchQueryChanged(text: String) {
        val start = searchQuery == null
        searchQuery = text
        if (start) refreshCallLog() else updateSearchResult()
    }

    private fun updateSearchResult() {
        val query = searchQuery ?: return
        val owner = activity ?: return
        if (!isAttachedToWindow || owner.isFinishing || owner.isDestroyed) return

        val token = searchGeneration.begin()
        val filter = callFilter
        val calls = allRecentCalls
        ensureBackgroundThread {
            val fixedText = query.trim().replace("\\s+".toRegex(), " ")
            val matches = CallHistoryPolicy.filteredLeaves(calls.filterIsInstance<RecentCall>()) {
                matchesCallFilter(it, filter) && (it.name.contains(fixedText, true) || it.doesContainPhoneNumber(fixedText))
            }
                .sortedWith(
                    compareByDescending<RecentCall> { it.dayCode }
                        .thenByDescending { it.name.startsWith(fixedText, true) }
                        .thenByDescending { it.startTS }
                )

            // allRecentCalls was already prepared with contact names and private-source filtering.
            val shown = groupCallsByDate(matches)
            owner.runOnUiThread {
                if (searchGeneration.isCurrent(token) && activity === owner && isAttachedToWindow &&
                    !owner.isFinishing && !owner.isDestroyed
                ) {
                    showRecents(shown, fixedText)
                }
            }
        }
    }

    private fun requestCallLogPermission() {
        activity?.handlePermission(PERMISSION_READ_CALL_LOG) {
            if (it) {
                binding.recentsPlaceholder.text = context.getString(R.string.no_previous_calls)
                binding.recentsPlaceholder2.beGone()
                updateFilterStrip()
                refreshCallLog()
            }
        }
    }

    private fun showOrHidePlaceholder(show: Boolean, hasSearch: Boolean) {
        if (context.hasPermission(PERMISSION_READ_CALL_LOG)) {
            binding.recentsPlaceholder.text = context.getString(when {
                providerUnavailable -> R.string.could_not_access_the_call_history
                hasSearch -> R.string.phone_history_no_matches
                callFilter == CALL_FILTER_ALL -> R.string.no_previous_calls
                else -> R.string.port_no_calls_of_kind
            })
        }

        if (show && !binding.progressIndicator.isVisible()) {
            binding.recentsPlaceholder.beVisible()
        } else {
            binding.recentsPlaceholder.beGone()
        }
    }

    private fun gotRecents(allRecents: List<CallLogItem>) {
        showRecents(applyCallFilter(allRecents))
    }

    private fun showRecents(recents: List<CallLogItem>, highlightText: String = "") {
        binding.progressIndicator.hide()
        if (recents.isEmpty()) {
            binding.apply {
                showOrHidePlaceholder(true, searchQuery != null && highlightText.isNotBlank())
                recentsPlaceholder2.beGoneIf(context.hasPermission(PERMISSION_READ_CALL_LOG))
                recentsList.beGone()
            }
            recentsAdapter?.updateItems(recents, highlightText)
        } else {
            binding.apply {
                showOrHidePlaceholder(false, false)
                recentsPlaceholder2.beGone()
                recentsList.beVisible()
            }

            val generation = refreshGeneration
            val committed: () -> Unit = {
                binding.recentsList.doOnPreDraw {
                    if (generation == refreshGeneration) maybeLoadOlder(shortList = true)
                }
            }
            if (binding.recentsList.adapter == null) {
                recentsAdapter = RecentCallsAdapter(
                    activity = activity as SimpleActivity,
                    recyclerView = binding.recentsList,
                    refreshItemsListener = this,
                    showOverflowMenu = false,
                    itemDelete = { deleted ->
                        activity?.runOnUiThread {
                            val deletedIds = deleted.map { it.id }.toSet()
                            allRecentCalls = allRecentCalls.filterNot { it is RecentCall && it.id in deletedIds }
                            invalidations++
                            searchGeneration.invalidate()
                            if (searchQuery != null) updateSearchResult()
                        }
                    },
                    // OK opens the actions under the call (call, message, contact, history...); the green key still calls
                    itemClick = {
                        recentsAdapter?.toggleShade(it as RecentCall)
                    },
                    profileIconClick = {
                        val recentCall = it as RecentCall
                        if (!recentCall.isUnknownNumber) {
                            val contact = findContactByCall(recentCall)
                            if (contact != null) activity?.startContactDetailsIntent(contact)
                            else activity?.startAddContactIntent(recentCall.phoneNumber)
                        }
                    }
                )

                binding.recentsList.adapter = recentsAdapter
                recentsAdapter?.updateItems(recents, highlightText, committed)
            } else {
                recentsAdapter?.updateItems(recents, highlightText, committed)
            }
        }
    }

    /**
     * Counts the refreshes that started over (call history cleared). A refresh begun before one of them merges the
     * calls it knew into its result, it would bring the deleted calls back, so its result is dropped.
     */
    private var invalidations = 0
    private var refreshGeneration = 0
    private var providerUnavailable = false

    private fun refreshCallLog(callback: (() -> Unit)? = null) {
        updateFilterStrip()
        val started = invalidations
        val generation = ++refreshGeneration
        val owner = activity ?: return
        var unavailable = false
        historyLoading = true
        val limit = if (searchQuery != null || callFilter != CALL_FILTER_ALL) RecentsHelper.MAX_HISTORY_READ else historyLimit
        val delivered: (List<RecentCall>) -> Unit = { calls ->
            val prepared = groupCallsByDate(calls)
            owner.runOnUiThread {
                if (generation == refreshGeneration && started == invalidations &&
                    activity === owner && isAttachedToWindow && !owner.isFinishing && !owner.isDestroyed) {
                    val stillAllowed = context.hasPermission(PERMISSION_READ_CALL_LOG)
                    historyLoading = false
                    providerUnavailable = unavailable || !stillAllowed
                    hasMoreHistory = !providerUnavailable && calls.sumOf { it.groupedCalls?.size ?: 1 } >= limit
                    allRecentCalls = if (stillAllowed) prepared else emptyList()
                    if (searchQuery == null) gotRecents(allRecentCalls) else updateSearchResult()
                    acknowledgeShownCalls()
                    callback?.invoke()
                }
            }
        }
        if (context.config.groupSubsequentCalls) {
            recentsHelper.getGroupedRecentCalls(queryLimit = limit, onUnavailable = { unavailable = true }, callback = delivered)
        } else {
            recentsHelper.getRecentCalls(queryLimit = limit, onUnavailable = { unavailable = true }, callback = delivered)
        }
    }

    /** The user is looking at the list, so its missed calls are seen: no card now, and none after a restart. */
    fun acknowledgeShownCalls() {
        val owner = activity as? MainActivity ?: return
        if (!HistoryViewer.isPresent || !owner.isShowing(this) || searchQuery != null ||
            callFilter !in listOf(CALL_FILTER_ALL, CALL_FILTER_MISSED)) return
        val newest = allRecentCalls.filterIsInstance<RecentCall>().flatMap { it.groupedCalls ?: listOf(it) }
            .maxOfOrNull { (it.historyIdentity as? HistoryIdentity.Live)?.rowId ?: 0 } ?: return
        MissedCallNotifier(owner).historySeen(newest)
    }

    /** Rows bound before contacts had finished can be redrawn from the next snapshot. */
    fun contactsLoaded() {
        recentsAdapter?.apply { notifyItemRangeChanged(0, itemCount) }
    }

    private fun groupCallsByDate(recentCalls: List<RecentCall>): MutableList<CallLogItem> {
        val callLog = mutableListOf<CallLogItem>()
        var lastDayCode = ""
        for (call in recentCalls) {
            val currentDayCode = call.dayCode
            if (currentDayCode != lastDayCode) {
                callLog += CallLogItem.Date(timestamp = call.startTS, dayCode = currentDayCode)
                lastDayCode = currentDayCode
            }

            callLog += call
        }

        return callLog
    }

    private fun findContactByCall(recentCall: RecentCall): Contact? {
        if (recentCall.isUnknownNumber) return null
        return (activity as? MainActivity)?.cachedCallers?.contact(recentCall.phoneNumber)
    }
}
