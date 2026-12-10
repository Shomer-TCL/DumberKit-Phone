package com.shomer.phone.fragments

import android.content.Context
import android.provider.CallLog.Calls
import android.util.AttributeSet
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beGoneIf
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.getMyContactsCursor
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
import com.shomer.phone.helpers.CALL_FILTER_OUTGOING
import com.shomer.phone.helpers.RecentsCache
import com.shomer.phone.helpers.RecentsHelper
import com.shomer.phone.helpers.RecentsSearchGeneration
import com.shomer.phone.helpers.applyDpadFocusHighlight
import com.shomer.phone.interfaces.RefreshItemsListener
import com.shomer.phone.models.CallLogItem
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
        showCachedCalls()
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

        var shown = false
        val onShown = {
            activity?.runOnUiThread {
                if (!shown) {
                    shown = true
                    callback?.invoke()
                }
            }
        }

        refreshCallLog(loadAll = false, onShown = { onShown() }) {
            onShown()
            binding.recentsList.runAfterAnimations {
                refreshCallLog(loadAll = true)
            }
        }
    }

    override fun onSearchClosed() {
        searchQuery = null
        searchGeneration.invalidate()
        gotRecents(allRecentCalls)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (activity != null && searchQuery != null) updateSearchResult()
    }

    override fun onDetachedFromWindow() {
        searchGeneration.invalidate()
        super.onDetachedFromWindow()
    }

    fun setCallFilter(filter: Int) {
        if (filter == callFilter) {
            return
        }

        callFilter = filter
        searchGeneration.invalidate()
        updateFilterStrip()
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
        CALL_FILTER_MISSED -> call.type == Calls.MISSED_TYPE || call.type == Calls.REJECTED_TYPE
        CALL_FILTER_INCOMING -> call.type == Calls.INCOMING_TYPE
        CALL_FILTER_OUTGOING -> call.type == Calls.OUTGOING_TYPE
        CALL_FILTER_CONTACTS -> !call.isUnknownNumber && call.name.isNotEmpty() && call.name != call.phoneNumber
        else -> true
    }

    private fun applyCallFilter(items: List<CallLogItem>): List<CallLogItem> {
        if (callFilter == CALL_FILTER_ALL) {
            return items
        }

        return groupCallsByDate(items.filterIsInstance<RecentCall>().filter { matchesCallFilter(it, callFilter) })
    }

    override fun onSearchQueryChanged(text: String) {
        searchQuery = text
        updateSearchResult()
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
            val matches = calls.filterIsInstance<RecentCall>()
                .filter {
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

    private fun showOrHidePlaceholder(show: Boolean) {
        if (context.hasPermission(PERMISSION_READ_CALL_LOG)) {
            binding.recentsPlaceholder.text = context.getString(if (callFilter == CALL_FILTER_ALL) R.string.no_previous_calls else R.string.port_no_calls_of_kind)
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
                showOrHidePlaceholder(true)
                recentsPlaceholder2.beGoneIf(context.hasPermission(PERMISSION_READ_CALL_LOG))
                recentsList.beGone()
            }
            recentsAdapter?.updateItems(recents, highlightText)
        } else {
            binding.apply {
                showOrHidePlaceholder(false)
                recentsPlaceholder2.beGone()
                recentsList.beVisible()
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
                        val contact = findContactByCall(recentCall)
                        if (contact != null) {
                            activity?.startContactDetailsIntent(contact)
                        } else {
                            activity?.startAddContactIntent(recentCall.phoneNumber)
                        }
                    }
                )

                binding.recentsList.adapter = recentsAdapter
                recentsAdapter?.updateItems(recents, highlightText)
            } else {
                recentsAdapter?.updateItems(recents, highlightText)
            }
        }
    }

    /**
     * Counts the refreshes that started over (call history cleared). A refresh begun before one of them merges the
     * calls it knew into its result, it would bring the deleted calls back, so its result is dropped.
     */
    private var invalidations = 0

    private fun refreshCallLog(loadAll: Boolean = false, onShown: (() -> Unit)? = null, callback: (() -> Unit)? = null) {
        val started = invalidations
        val owner = activity ?: return
        getRecentCalls(loadAll, onCallsRead = { calls ->
            if (calls.isNotEmpty()) {
                val early = groupCallsByDate(calls)
                owner.runOnUiThread {
                    // Cached calls do not count as fresh; show quick provider results only if search
                    // is still closed when this UI callback actually runs.
                    if (started == invalidations && activity === owner && !owner.isFinishing && !owner.isDestroyed &&
                        allRecentCalls.isEmpty() && searchQuery == null
                    ) {
                        gotRecents(early)
                        onShown?.invoke()
                    }
                }
            }
        }) { items ->
            owner.runOnUiThread {
                if (started != invalidations || activity !== owner || owner.isFinishing || owner.isDestroyed) {
                    return@runOnUiThread
                }
                allRecentCalls = items
                if (searchQuery == null) {
                    if (!loadAll) saveCachedCalls(items)
                    gotRecents(items)
                } else {
                    updateSearchResult()
                }
                callback?.invoke()
            }
        }
    }

    /** Rows bound before the contacts were loaded showed no contact (e.g. the country of every number). */
    fun contactsLoaded() {
        recentsAdapter?.apply { notifyItemRangeChanged(0, itemCount) }
    }

    /** The calls shown at the last start, right away (see RecentsCache); the fresh list replaces them shortly after. */
    private fun showCachedCalls() {
        if (!context.hasPermission(PERMISSION_READ_CALL_LOG) || allRecentCalls.isNotEmpty()) {
            return
        }

        val calls = RecentsCache.take(context)
        if (calls.isNotEmpty()) {
            gotRecents(groupCallsByDate(calls))
        }
    }

    private fun saveCachedCalls(items: List<CallLogItem>) {
        RecentsCache.save(context, items.filterIsInstance<RecentCall>())
    }

    private fun getRecentCalls(loadAll: Boolean, onCallsRead: (List<RecentCall>) -> Unit = {}, callback: (List<CallLogItem>) -> Unit) {
        val queryCount = if (loadAll) Int.MAX_VALUE else RecentsHelper.QUERY_LIMIT
        val existingRecentCalls = allRecentCalls.filterIsInstance<RecentCall>()

        with(recentsHelper) {
            if (context.config.groupSubsequentCalls) {
                getGroupedRecentCalls(existingRecentCalls, queryCount) {
                    onCallsRead(it)
                    prepareCallLog(it, callback)
                }
            } else {
                getRecentCalls(existingRecentCalls, queryCount) {
                    onCallsRead(it)
                    prepareCallLog(it, callback)
                }
            }
        }
    }

    private fun prepareCallLog(calls: List<RecentCall>, callback: (List<CallLogItem>) -> Unit) {
        if (calls.isEmpty()) {
            callback(emptyList())
            return
        }

        // the main screen keeps all contacts loaded already, no need to load them again for every refresh
        val cached = (activity as? MainActivity)?.cachedContacts?.takeIf { it.isNotEmpty() }?.let { ArrayList(it) }
        val withContacts: (ArrayList<Contact>) -> Unit = { contacts ->
            ensureBackgroundThread {
                val privateContacts = getPrivateContacts()
                val updatedCalls = updateNamesIfEmpty(
                    calls = maybeFilterPrivateCalls(calls, privateContacts),
                    contacts = contacts,
                    privateContacts = privateContacts
                )

                callback(
                    groupCallsByDate(updatedCalls)
                )
            }
        }

        if (cached != null) {
            withContacts(cached)
        } else {
            ContactsHelper(context).getContacts(showOnlyContactsWithNumbers = true) { withContacts(it) }
        }
    }

    private fun getPrivateContacts(): ArrayList<Contact> {
        val privateCursor = context.getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
        return MyContactsContentProvider.getContacts(context, privateCursor)
    }

    private fun maybeFilterPrivateCalls(calls: List<RecentCall>, privateContacts: List<Contact>): List<RecentCall> {
        val ignoredSources = context.baseConfig.ignoredContactSources
        return if (SMT_PRIVATE in ignoredSources) {
            val privateNumbers = privateContacts.flatMap { it.phoneNumbers }.map { it.value }
            calls.filterNot { it.phoneNumber in privateNumbers }
        } else {
            calls
        }
    }

    private fun updateNamesIfEmpty(calls: List<RecentCall>, contacts: List<Contact>, privateContacts: List<Contact>): List<RecentCall> {
        if (calls.isEmpty()) return mutableListOf()

        val contactsWithNumbers = contacts.filter { it.phoneNumbers.isNotEmpty() }
        return calls.map { call ->
            if (call.phoneNumber == call.name) {
                val privateContact = privateContacts.firstOrNull { it.doesContainPhoneNumber(call.phoneNumber) }
                val contact = contactsWithNumbers.firstOrNull { it.phoneNumbers.first().normalizedNumber == call.phoneNumber }

                when {
                    privateContact != null -> withUpdatedName(call = call, name = privateContact.getNameToDisplay())
                    contact != null -> withUpdatedName(call = call, name = contact.getNameToDisplay())
                    else -> call
                }
            } else {
                call
            }
        }
    }

    private fun withUpdatedName(call: RecentCall, name: String): RecentCall {
        return call.copy(
            name = name,
            groupedCalls = call.groupedCalls
                ?.map { it.copy(name = name) }
                ?.toMutableList()
                ?.ifEmpty { null }
        )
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
        return (activity as MainActivity).cachedContacts.find { it.name == recentCall.name && it.doesHavePhoneNumber(recentCall.phoneNumber) }
    }
}
