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
import org.fossify.commons.helpers.PERMISSION_READ_CONTACTS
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
import com.shomer.phone.helpers.RecentsCache
import com.shomer.phone.helpers.PhonePerf
import com.shomer.phone.extensions.PrivateContactsStatus
import com.shomer.phone.helpers.PhoneContactsIndex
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
    private var rawRecentCalls = emptyList<RecentCall>()
    private var loadingCallbacks = ArrayList<() -> Unit>()
    private var reloadQueued = false
    private var activeInvalidations = -1
    private var activeFilter = -1
    private var activeSearch = false
    private var recentsAdapter: RecentCallsAdapter? = null
    private var warmAdmissionNeeded = false
    private var warmPage: RecentsCache.Page? = null

    // Search state and UI updates are confined to the main thread.
    private var searchQuery: String? = null
    private val searchGeneration = RecentsSearchGeneration()
    private var historyLimit = RecentsHelper.QUERY_LIMIT
    private var historyLoading = false
    private var pageRequest: RecentsHelper.PageRequest? = null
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
        binding.recentsList.itemAnimator = null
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
        val next = increment.coerceAtMost(RecentsHelper.MAX_HISTORY_READ - historyLimit)
        refreshCallLog(append = next)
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

    private fun detachUnprovedRows() {
        if (!::binding.isInitialized) return
        binding.recentsList.beGone()
        binding.recentsList.adapter = null
        recentsAdapter = null
    }

    override fun refreshItems(invalidate: Boolean, callback: (() -> Unit)?) {
        if (invalidate) {
            warmPage = null
            allRecentCalls = emptyList()
            rawRecentCalls = emptyList()
            invalidations++
            // Hide invalid old rows immediately; selection/OK must not target a stale caller.
            detachUnprovedRows()
            searchGeneration.invalidate()
        }

        if (invalidate) historyLimit = RecentsHelper.QUERY_LIMIT
        refreshCallLog(callback = callback)
    }

    /** New projection or failed read revokes the old labels immediately. A running
     * page already owns a fresh visibility read and will finish with the new generation.
     * Do not trigger another index load for each unretained success or failed attempt. */
    internal fun contactProjectionReplaced(snapshot: PhoneContactsIndex.Snapshot?) {
        val retained = warmPage
        if (retained != null && snapshot != null && RecentsCache.same(retained.stamp) &&
            retained.source == PhoneContactsIndex.sourceRevision()) {
            // A new private/full projection may replace provisional authority,
            // but unchanged public display is still safe. Reprove only labels.
            contactsLoaded(snapshot, force = true)
            return
        }
        if (snapshot == null) RecentsCache.invalidateContacts()
        warmPage = null
        allRecentCalls = emptyList()
        rawRecentCalls = emptyList()
        searchGeneration.invalidate()
        detachUnprovedRows()
        if (!historyLoading && isAttachedToWindow) {
            historyLimit = RecentsHelper.QUERY_LIMIT
            refreshCallLog()
        }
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

    internal fun suspendRefresh() {
        warmAdmissionNeeded = true
        warmPage = null
        // The current adapter may still have an actual private label or an
        // unproved row when Android pauses this Activity. Only a public-safe,
        // unchanged page may keep its bound holders across the transition.
        val retained = RecentsCache.current(context, context.config.groupSubsequentCalls, historyLimit)
        if (retained == null || retained.needsReproof || searchQuery != null || callFilter != CALL_FILTER_ALL) {
            allRecentCalls = emptyList()
            rawRecentCalls = emptyList()
            detachUnprovedRows()
        }
        pageRequest?.cancel()
        pageRequest = null
        refreshGeneration++
        historyLoading = false
        reloadQueued = false
        loadingCallbacks.clear()
        searchGeneration.invalidate()
    }

    override fun onDetachedFromWindow() {
        warmAdmissionNeeded = true
        warmPage = null
        pageRequest?.cancel()
        pageRequest = null
        searchGeneration.invalidate()
        refreshGeneration++
        historyLoading = false
        reloadQueued = false
        loadingCallbacks.clear()
        rawRecentCalls = emptyList()
        super.onDetachedFromWindow()
    }

    fun setCallFilter(filter: Int) {
        if (filter == callFilter) {
            return
        }

        callFilter = filter
        warmPage = null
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
        warmPage = null
        if (start) refreshCallLog() else if (historyLoading && activeSearch) {
            searchGeneration.invalidate()
            binding.recentsList.beGone()
            recentsAdapter?.updateItems(emptyList())
            binding.progressIndicator.show()
        } else updateSearchResult()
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
                            rawRecentCalls = rawRecentCalls.filterNot { it.id in deletedIds }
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
                            val owner = activity as? MainActivity
                            if (contact != null && owner != null) owner.startContactDetailsIntent(contact,
                                privateProvider = owner.isCompanionCaller(contact)) {
                                owner.isCurrentCaller(contact) && findContactByCall(recentCall) === contact &&
                                    recentsAdapter?.currentList?.any { it === recentCall } == true
                            }
                            else if (recentsAdapter?.currentList?.any { it === recentCall } == true)
                                activity?.startAddContactIntent(recentCall.phoneNumber)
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

    private fun refreshCallLog(callback: (() -> Unit)? = null, append: Int = 0,
        reprove: RecentsCache.Page? = null, freshSnapshot: PhoneContactsIndex.Snapshot? = null) {
        updateFilterStrip()
        callback?.let(loadingCallbacks::add)
        // Coalesce attach/resume/provider-change requests. If an invalidation arrives in flight
        // its result cannot publish, and exactly one current request follows it.
        if (historyLoading) {
            if (append == 0 && (activeInvalidations != invalidations || activeFilter != callFilter || activeSearch != (searchQuery != null))) reloadQueued = true
            return
        }
        val started = invalidations
        val policyEpoch = PhoneContactsIndex.prepare(context)
        val sourceEpoch = PhoneContactsIndex.sourceRevision()
        val grouped = context.config.groupSubsequentCalls
        val owner = activity ?: return
        val cached = if (append == 0 && reprove == null && searchQuery == null && callFilter == CALL_FILTER_ALL)
            RecentsCache.current(context, grouped, historyLimit) else null
        if (cached != null) {
            // All formatting/grouping was done off Main with the completed page.
            // No provider scan, archive job or caller lookup on a clean reentry.
            val unchanged = allRecentCalls === cached.presentation && binding.recentsList.isVisible()
            warmPage = cached
            warmAdmissionNeeded = false
            rawRecentCalls = cached.rows
            allRecentCalls = cached.presentation
            historyLimit = cached.limit
            hasMoreHistory = cached.more
            providerUnavailable = false
            if (!unchanged) gotRecents(allRecentCalls)
            val waiting = loadingCallbacks.toList()
            loadingCallbacks.clear()
            waiting.forEach { it() }
            PhonePerf.record("recents_cached_publish")
            binding.root.post { if (RecentsCache.same(cached.stamp)) acknowledgeShownCalls() }
            return
        }
        if (warmAdmissionNeeded && reprove == null) {
            // No observer-authorized page: don't leave unproved old rows/actions
            // visible after real source/permission/visibility changes.
            warmAdmissionNeeded = false
            warmPage = null
            allRecentCalls = emptyList()
            rawRecentCalls = emptyList()
            detachUnprovedRows()
            searchGeneration.invalidate()
        }
        val cacheStamp = RecentsCache.stamp()
        val warm = PhoneContactsIndex.currentRetainedHistory(context)
        val generation = ++refreshGeneration
        val request = RecentsHelper.PageRequest()
        pageRequest = request
        historyLoading = true
        val query = searchQuery
        val filter = callFilter
        activeInvalidations = started
        activeFilter = filter
        activeSearch = query != null
        if ((query != null || filter != CALL_FILTER_ALL) && allRecentCalls.isEmpty()) binding.progressIndicator.show()
        val prefix = if (append > 0) rawRecentCalls else emptyList()
        val before = prefix.lastOrNull()?.historyIdentity as? HistoryIdentity.Live
        val limit = if (append > 0 && before != null) append else if (query != null || filter != CALL_FILTER_ALL)
            RecentsHelper.MAX_HISTORY_READ else historyLimit
        val ignored = context.baseConfig.ignoredContactSources.toSet()
        val permittedContacts = context.hasPermission(PERMISSION_READ_CONTACTS)
        val effectivePrefix = if (before == null) emptyList() else prefix
        fun publish(page: RecentsHelper.RecentPage, final: Boolean, unavailable: Boolean) {
            val combined = page.rows
            val prepared = groupCallsByDate(if (grouped) recentsHelper.groupSubsequentCalls(combined) else combined)
            val retained = page.retainable?.takeIf { final && !unavailable && before == null && query == null &&
                filter == CALL_FILTER_ALL && limit <= RecentsCache.MAX_ROWS }
            val cachePresentation = retained?.let {
                if (it.rows == combined) prepared else groupCallsByDate(
                    if (grouped) recentsHelper.groupSubsequentCalls(it.rows) else it.rows)
            }
            owner.runOnUiThread {
                if (generation != refreshGeneration || pageRequest !== request || !request.active() ||
                    activity !== owner || !isAttachedToWindow || owner.isFinishing || owner.isDestroyed) return@runOnUiThread
                val current = started == invalidations && (query != null) == (searchQuery != null) && filter == callFilter &&
                    PhoneContactsIndex.isPolicyCurrent(context, page.projectionGeneration) && sourceEpoch == PhoneContactsIndex.sourceRevision() &&
                    RecentsCache.same(cacheStamp) &&
                    grouped == context.config.groupSubsequentCalls && ignored == context.baseConfig.ignoredContactSources.toSet() &&
                    permittedContacts == context.hasPermission(PERMISSION_READ_CONTACTS)
                val allowed = context.hasPermission(PERMISSION_READ_CALL_LOG)
                if (current && allowed) {
                    providerUnavailable = unavailable
                    if (final) {
                        warmPage = null
                        if (retained != null && cachePresentation != null) {
                            RecentsCache.store(context, RecentsCache.Page(cacheStamp, sourceEpoch, grouped, limit,
                                page.newCount >= limit, retained.isDefaultDialer, retained.rows, cachePresentation,
                                retained.needsReproof), retained.labels)
                        } else if (before == null && query == null && filter == CALL_FILTER_ALL && limit <= RecentsCache.MAX_ROWS) {
                            RecentsCache.discardIfCurrent(cacheStamp)
                        }
                    }
                    rawRecentCalls = if (unavailable) emptyList() else combined
                    allRecentCalls = if (unavailable) emptyList() else prepared
                    hasMoreHistory = !unavailable && page.newCount >= limit
                    if (query == null) gotRecents(allRecentCalls) else if (final) updateSearchResult()
                    if (final) acknowledgeShownCalls()
                    val waiting = loadingCallbacks.toList()
                    loadingCallbacks.clear()
                    waiting.forEach { it() }
                } else if (!allowed) {
                    providerUnavailable = true
                    rawRecentCalls = emptyList()
                    allRecentCalls = emptyList()
                    detachUnprovedRows()
                    gotRecents(emptyList())
                    if (final) { val waiting = loadingCallbacks.toList(); loadingCallbacks.clear(); waiting.forEach { it() } }
                }
                if (final) {
                    request.cancel()
                    pageRequest = null
                    historyLoading = false
                    if (current && allowed && before != null)
                        historyLimit = (effectivePrefix.size + limit).coerceAtMost(RecentsHelper.MAX_HISTORY_READ)
                    if (reloadQueued || (!current && allowed)) {
                        reloadQueued = false
                        refreshCallLog()
                    } else if (current && allowed) {
                        binding.recentsList.doOnPreDraw { if (generation == refreshGeneration) maybeLoadOlder(shortList = true) }
                    }
                }
            }
        }
        // Search and filters depend on contact names; do not publish false empty/raw matches.
        val early: ((RecentsHelper.RecentPage) -> Unit)? = if (query == null && filter == CALL_FILTER_ALL && reprove == null)
            { rows -> publish(rows, final = false, unavailable = false) } else null
        recentsHelper.loadRecentPage(limit, before, effectivePrefix, policyEpoch, warm, cacheStamp, sourceEpoch, reprove, freshSnapshot, request, early) { result ->
            publish(result.getOrDefault(RecentsHelper.RecentPage(emptyList(), 0, policyEpoch)), final = true, unavailable = result.isFailure)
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

    /** Only an already-open action shade needs its current caller lookup updated;
     * name/photo presentation arrives by the normal diff, not a whole list rebind. */
    internal fun contactsLoaded(snapshot: PhoneContactsIndex.Snapshot?, force: Boolean = false) {
        recentsAdapter?.refreshOpenShade()
        val cached = warmPage ?: return
        if (!RecentsCache.same(cached.stamp) || cached.source != PhoneContactsIndex.sourceRevision()) {
            warmPage = null
            refreshItems(invalidate = true)
            return
        }
        if (snapshot == null) {
            // The full public proof failed; cached labels are no longer authority.
            RecentsCache.invalidateContacts()
            warmPage = null
            refreshItems(invalidate = true)
            return
        }
        if (force || !PhoneContactsIndex.historyHasPublicProof(context) ||
            cached.needsReproof || snapshot.hasPhoneLocalPrivate || snapshot.privateRows.isNotEmpty() ||
            snapshot.privateStatus !in setOf(PrivateContactsStatus.ABSENT, PrivateContactsStatus.READY)) {
            warmPage = null
            // Keep the proved public page visible; use one fresh private/block
            // visibility + full caller projection, no unrelated call-log scan.
            refreshCallLog(reprove = cached, freshSnapshot = snapshot)
        }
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
