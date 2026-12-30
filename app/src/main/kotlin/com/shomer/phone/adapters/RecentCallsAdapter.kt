package com.shomer.phone.adapters

import android.annotation.SuppressLint
import android.graphics.drawable.GradientDrawable
import android.telephony.PhoneNumberUtils
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.TextView
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisible
import com.shomer.phone.theme.shomerLook
import com.shomer.phone.helpers.CallBackLater
import com.shomer.phone.helpers.CallRecorder
import com.shomer.phone.helpers.HistoryRowState
import android.graphics.drawable.Drawable
import android.provider.CallLog.Calls
import android.text.SpannableString
import android.text.TextUtils
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.SimpleItemAnimator
import com.bumptech.glide.Glide
import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.google.i18n.phonenumbers.Phonenumber
import com.google.i18n.phonenumbers.geocoding.PhoneNumberOfflineGeocoder
import org.fossify.commons.adapters.MyRecyclerViewListAdapter
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.extensions.addBlockedNumber
import org.fossify.commons.extensions.adjustAlpha
import org.fossify.commons.extensions.adjustForContrast
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.copyToClipboard
import org.fossify.commons.extensions.formatDateOrTime
import org.fossify.commons.extensions.formatPhoneNumber
import org.fossify.commons.extensions.formatSecondsToShortTimeString
import org.fossify.commons.extensions.formatTime
import org.fossify.commons.extensions.getColoredDrawableWithColor
import org.fossify.commons.extensions.getContrastColor
import org.fossify.commons.extensions.getPopupMenuTheme
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.getTextSize
import org.fossify.commons.extensions.highlightTextPart
import org.fossify.commons.extensions.launchSendSMSIntent
import org.fossify.commons.extensions.setupViewBackground
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.PERMISSION_WRITE_CALL_LOG
import org.fossify.commons.helpers.SimpleContactsHelper
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.isNougatPlus
import org.fossify.commons.helpers.isQPlus
import org.fossify.commons.models.contacts.Contact
import org.fossify.commons.views.MyRecyclerView
import com.shomer.phone.R
import com.shomer.phone.activities.MainActivity
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.databinding.ItemRecentCallBinding
import com.shomer.phone.databinding.ItemRecentsDateBinding
import com.shomer.phone.dialogs.AddCallBackLaterDialog
import com.shomer.phone.dialogs.NumberHistoryDialog
import com.shomer.phone.dialogs.ShowGroupedCallsDialog
import com.shomer.phone.dialogs.RecordingsDialog
import com.shomer.phone.extensions.areMultipleSIMsAvailable
import com.shomer.phone.extensions.hasVerifiedSimPair
import com.shomer.phone.extensions.callContactWithSimWithConfirmationCheck
import com.shomer.phone.extensions.config
import com.shomer.phone.extensions.isEmergencyNumberHere
import com.shomer.phone.extensions.getDayCode
import com.shomer.phone.extensions.startAddContactIntent
import com.shomer.phone.extensions.startCallWithConfirmationCheck
import com.shomer.phone.extensions.startContactDetailsIntent
import com.shomer.phone.helpers.RecentsHelper
import com.shomer.phone.helpers.RecentBlockTargets
import com.shomer.phone.helpers.applyDpadFocusHighlight
import com.shomer.phone.helpers.listCardBackground
import com.shomer.phone.helpers.dpadCardColor
import com.shomer.phone.helpers.isDpadDarkTheme
import com.shomer.phone.helpers.dpadPopupMenu
import com.shomer.phone.interfaces.RefreshItemsListener
import com.shomer.phone.models.CallLogItem
import com.shomer.phone.models.RecentCall
import org.joda.time.DateTime
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class RecentCallsAdapter(
    activity: SimpleActivity,
    recyclerView: MyRecyclerView,
    private val refreshItemsListener: RefreshItemsListener?,
    private val showOverflowMenu: Boolean,
    private val itemDelete: (List<RecentCall>) -> Unit = {},
    itemClick: (Any) -> Unit,
    val profileIconClick: ((Any) -> Unit)? = null
) : MyRecyclerViewListAdapter<CallLogItem>(activity, recyclerView, RecentCallsDiffCallback(), itemClick) {

    private lateinit var outgoingCallIcon: Drawable
    private lateinit var incomingCallIcon: Drawable
    private lateinit var incomingMissedCallIcon: Drawable
    var fontSize: Float = activity.getTextSize()
    private val areMultipleSIMsAvailable = activity.areMultipleSIMsAvailable()
    private var missedCallColor = resources.getColor(R.color.color_missed_call)
    private var secondaryTextColor = textColor.adjustAlpha(0.6f)
    private var textToHighlight = ""
    private var durationPadding = resources.getDimension(R.dimen.normal_margin).toInt()

    private val cachedSimColors = HashMap<Pair<Int,Int>, Int>()
    private val cardRadius = resources.getDimension(R.dimen.normal_margin)
    private val cardMargin = resources.getDimension(R.dimen.small_margin).toInt()

    /** The call whose actions are open under it (OK), or none. */
    private var expandedCallId = NO_EXPANDED
    private var focusShadeOnBind = false
    private var selectedAction = -1

    /** Numbers in the "call back later" list, they get a star. */
    private var callBackNumbers = listOf<String>()
    private val callBackMatches = HashMap<String, Boolean>()

    /** The look the row colors were taken from. */
    private var rowLook = activity.shomerLook()

    init {
        initDrawables()
        setupDragListener(true)
        setHasStableIds(true)
        (recyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
    }

    override fun getActionMenuId() = R.menu.cab_recent_calls

    private var cabVerifiedSlots = false

    override fun prepareActionMode(menu: Menu) {
        val hasMultipleSIMs = activity.areMultipleSIMsAvailable()
        val slotsVerified = hasMultipleSIMs && activity.hasVerifiedSimPair()
        cabVerifiedSlots = slotsVerified
        val selectedItems = getSelectedItems()
        val isOneItemSelected = selectedItems.size == 1
        val canChooseLine = selectedItems.singleOrNull()?.isUnknownNumber == false
        val selectedNumber = "tel:${getSelectedPhoneNumber()}"

        menu.apply {
            findItem(R.id.cab_call_sim_1).isVisible = hasMultipleSIMs && canChooseLine
            findItem(R.id.cab_call_sim_1).setTitle(if (slotsVerified) R.string.call_from_sim_1 else R.string.phone_choose_calling_line)
            findItem(R.id.cab_call_sim_2).isVisible = slotsVerified && canChooseLine
            findItem(R.id.cab_remove_default_sim).isVisible = isOneItemSelected && (activity.config.getCustomSIM(selectedNumber) ?: "") != ""

            findItem(R.id.cab_block_number).title = activity.getString(R.string.block_number)
            findItem(R.id.cab_block_number).isVisible = isNougatPlus()
            findItem(R.id.cab_add_number).isVisible = isOneItemSelected
            findItem(R.id.cab_copy_number).isVisible = isOneItemSelected
            findItem(R.id.cab_show_call_details).isVisible = isOneItemSelected
            findItem(R.id.cab_view_details).isVisible = isOneItemSelected && findContactByCall(selectedItems.first()) != null
        }
    }

    override fun actionItemPressed(id: Int) {
        if (selectedKeys.isEmpty()) {
            return
        }

        when (id) {
            R.id.cab_call_sim_1 -> callContact(if (cabVerifiedSlots) true else null)
            R.id.cab_call_sim_2 -> callContact(false)
            R.id.cab_remove_default_sim -> removeDefaultSIM()
            R.id.cab_block_number -> tryBlocking()
            R.id.cab_add_number -> addNumberToContact()
            R.id.cab_send_sms -> sendSMS()
            R.id.cab_show_call_details -> showCallDetails()
            R.id.cab_copy_number -> copyNumber()
            R.id.cab_remove -> askConfirmRemove()
            R.id.cab_select_all -> selectAll()
            R.id.cab_view_details -> launchContactDetailsIntent(findContactByCall(getSelectedItems().first()))
        }
    }

    override fun getItemId(position: Int) = currentList[position].getItemId().toLong()

    override fun getSelectableItemCount() = currentList.filterIsInstance<RecentCall>().size

    override fun getIsItemSelectable(position: Int) = currentList.getOrNull(position) is RecentCall

    override fun getItemSelectionKey(position: Int) = currentList.getOrNull(position)?.getItemId()

    override fun getItemKeyPosition(key: Int) = currentList.indexOfFirst { it.getItemId() == key }

    override fun onActionModeCreated() {}

    override fun onActionModeDestroyed() {}

    fun isDateHeader(position: Int) = currentList.getOrNull(position) is CallLogItem.Date

    override fun getItemViewType(position: Int): Int {
        return when (currentList[position]) {
            is CallLogItem.Date -> VIEW_TYPE_DATE
            is RecentCall -> VIEW_TYPE_CALL
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val viewHolder = when (viewType) {
            VIEW_TYPE_DATE -> RecentCallDateViewHolder(
                ItemRecentsDateBinding.inflate(layoutInflater, parent, false)
            )

            VIEW_TYPE_CALL -> RecentCallViewHolder(
                ItemRecentCallBinding.inflate(layoutInflater, parent, false)
            )

            else -> throw IllegalArgumentException("Unknown view type: $viewType")
        }

        return viewHolder
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val callRecord = currentList[position]
        keepLook()
        when (holder) {
            is RecentCallDateViewHolder -> holder.bind(callRecord as CallLogItem.Date)
            is RecentCallViewHolder -> {
                holder.bind(callRecord as RecentCall, position)
                // keypad phones: holding OK shows the call's actions (instead of the touch multi-select mode);
                // set after bind(), which puts Commons' own listeners on the row
                if (refreshItemsListener != null) {
                    holder.itemView.setOnLongClickListener {
                        showPopupMenu(holder.binding.overflowMenuAnchor, callRecord)
                        true
                    }
                }
            }
        }

        bindViewHolder(holder)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        if (!activity.isDestroyed && !activity.isFinishing) {
            if (holder is RecentCallViewHolder) {
                Glide.with(activity).clear(holder.binding.itemRecentsImage)
            }
        }
    }

    override fun submitList(list: List<CallLogItem>?) {
        val layoutManager = recyclerView.layoutManager!!
        val recyclerViewState = layoutManager.onSaveInstanceState()
        super.submitList(list) {
            layoutManager.onRestoreInstanceState(recyclerViewState)
        }
    }

    /** The card is always drawn in the present look, so the lettering on it has to come from the same one. */
    private fun keepLook() {
        val look = activity.shomerLook()
        if (look.sameAs(rowLook)) return
        rowLook = look
        textColor = activity.getProperTextColor()
        backgroundColor = look.page
        updatePrimaryColor()
        initDrawables()
    }

    fun initDrawables() {
        val theme = activity.theme
        // the standard arrow colors are made for a dark background, a light one gets deeper shades of them
        val onLight = !activity.isDpadDarkTheme()
        missedCallColor = resources.getColor(if (onLight) R.color.port_missed_call_on_light else R.color.color_missed_call, theme)
        secondaryTextColor = activity.shomerLook().let { if (it.light) it.dim else textColor.adjustAlpha(0.6f) }

        val outgoingCallColor = resources.getColor(if (onLight) R.color.port_outgoing_call_on_light else R.color.color_outgoing_call, theme)
        val incomingCallColor = resources.getColor(if (onLight) R.color.port_incoming_call_on_light else R.color.color_incoming_call, theme)
        outgoingCallIcon = resources.getColoredDrawableWithColor(R.drawable.ic_call_made_vector, outgoingCallColor)
        incomingCallIcon = resources.getColoredDrawableWithColor(R.drawable.ic_call_received_vector, incomingCallColor)
        incomingMissedCallIcon = resources.getColoredDrawableWithColor(R.drawable.ic_call_missed_vector, missedCallColor)
    }

    private fun callContact(useSimOne: Boolean?) {
        val phoneNumber = getSelectedPhoneNumber() ?: return
        val name = getSelectedName() ?: return

        if (useSimOne == null) (activity as SimpleActivity).startCallWithConfirmationCheck(phoneNumber, name, forceSimSelector = true)
        else activity.callContactWithSimWithConfirmationCheck(phoneNumber, name, useSimOne)
    }

    private fun callContact() {
        val phoneNumber = getSelectedPhoneNumber() ?: return
        val name = getSelectedName() ?: return

        (activity as SimpleActivity).startCallWithConfirmationCheck(phoneNumber, name)
    }

    private fun removeDefaultSIM() {
        val phoneNumber = getSelectedPhoneNumber() ?: return
        activity.config.removeCustomSIM(phoneNumber)
        finishActMode()
    }

    private fun tryBlocking() = askConfirmBlock(getSelectedItems())

    private fun askConfirmBlock(calls: List<RecentCall>) {
        val targets = RecentBlockTargets.capture(calls.map { call -> call.phoneNumber.takeUnless { call.isUnknownNumber } })
        if (targets.numbers.isEmpty()) {
            activity.toast(R.string.port_phone_no_action_number)
            return
        }
        val question = resources.getString(R.string.block_confirmation, targets.numbers.joinToString(", "))
        ConfirmationDialog(activity, question) {
            if (!activity.isFinishing && !activity.isDestroyed) blockNumbers(targets)
        }
    }

    private fun blockSingleVisibleCall(call: RecentCall) {
        if (currentList.none { it === call }) {
            activity.toast(R.string.port_phone_no_action_number)
            return
        }
        askConfirmBlock(listOf(call))
    }

    private fun blockNumbers(targets: RecentBlockTargets) {
        ensureBackgroundThread {
            // Keep the emergency check live, but never resolve targets from the current selection.
            val eligible = targets.eligible { activity.isEmergencyNumberHere(it) }
            eligible.forEach { number -> activity.addBlockedNumber(number) }

            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                finishActMode()
                if (eligible.isNotEmpty()) {
                    if (refreshItemsListener != null) refreshItemsListener.refreshItems(invalidate = true)
                    else submitList(currentList.filterNot { it is RecentCall && it.phoneNumber in eligible })
                }
            }
        }
    }

    private fun addNumberToContact() {
        val phoneNumber = getSelectedPhoneNumber() ?: return
        activity.startAddContactIntent(phoneNumber)
    }

    private fun sendSMS() {
        val numbers = getSelectedItems().map { it.phoneNumber }
        val recipient = TextUtils.join(";", numbers)
        activity.launchSendSMSIntent(recipient)
    }

    private fun showCallDetails() {
        val recentCall = getSelectedItems().firstOrNull() ?: return
        val recentCalls = recentCall.groupedCalls ?: listOf(recentCall)
        ShowGroupedCallsDialog(activity as SimpleActivity, recentCalls)
    }

    private fun copyNumber() {
        val recentCall = getSelectedItems().firstOrNull() ?: return
        activity.copyToClipboard(recentCall.phoneNumber)
        finishActMode()
    }

    private fun askConfirmRemove() {
        val selected = getSelectedItems()
        if (selected.isEmpty()) return
        ConfirmationDialog(activity, activity.getString(R.string.remove_confirmation)) {
            requestDelete(selected)
        }
    }

    private fun requestDelete(calls: List<RecentCall>) {
        activity.handlePermission(PERMISSION_WRITE_CALL_LOG) { granted ->
            if (!granted) {
                activity.toast(R.string.phone_history_delete_denied)
                return@handlePermission
            }
            RecentsHelper(activity).removeRecentCalls(calls) { outcome ->
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (outcome.permissionDenied) {
                        activity.toast(R.string.phone_history_delete_denied)
                    } else if (outcome.failed > 0) {
                        activity.toast(activity.getString(R.string.phone_history_delete_partial,
                            outcome.deleted, outcome.failed))
                    } else if (outcome.deleted > 0) {
                        itemDelete(calls)
                        expandedCallId = NO_EXPANDED
                        submitList(currentList.filterNot { it in calls })
                    }
                    if (outcome.deleted > 0 || outcome.failed > 0) refreshItemsListener?.refreshItems(invalidate = true)
                    finishActMode()
                }
            }
        }
    }

    /** Delete one row and all of its displayed grouped calls, after asking. */
    private fun askConfirmRemoveCall(call: RecentCall) {
        ConfirmationDialog(activity, activity.getString(R.string.remove_confirmation)) { requestDelete(listOf(call)) }
    }

    /**
     * Block on a hidden caller. Android can only block by number and a hidden caller sends none, so this switches the
     * app's "Block hidden numbers" (the same switch as in Blocked numbers): every call that comes without a number is
     * then turned away. It works while the app is the phone app or the caller ID / spam app; Android is asked for that
     * role when it is missing. Emergency services still ring through.
     */
    private fun toggleHiddenBlocking(call: RecentCall) {
        val config = activity.config
        if (config.blockHiddenNumbers) {
            config.blockHiddenNumbers = false
            activity.toast(R.string.port_hidden_unblocked)
            refreshShade(call)
            return
        }

        ConfirmationDialog(activity, activity.getString(R.string.port_block_hidden_confirm)) {
            config.blockHiddenNumbers = true
            activity.toast(R.string.port_hidden_blocked)
            refreshShade(call)
            if (isQPlus()) {
                (activity as? SimpleActivity)?.askToBeCallerIdApp()
            }
        }
    }

    private fun askConfirmRemoveNumber(call: RecentCall) {
        if (call.isUnknownNumber) return
        val shown = if (activity.config.formatPhoneNumbers) call.phoneNumber.formatPhoneNumber() else call.phoneNumber
        ConfirmationDialog(activity, activity.getString(R.string.port_delete_number_calls_confirm, shown)) {
            NumberHistoryDialog.loadCallsForNumber(activity as SimpleActivity, call.phoneNumber,
                limit = RecentsHelper.MAX_HISTORY_READ) { matching ->
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (matching == null) activity.toast(R.string.port_redial_history_unavailable)
                    else requestDelete(matching)
                }
            }
        }
    }

    private fun findContactByCall(recentCall: RecentCall): Contact? {
        if (recentCall.isUnknownNumber) return null
        return (activity as? MainActivity)?.cachedCallers?.contact(recentCall.phoneNumber)
    }

    private fun launchContactDetailsIntent(contact: Contact?) {
        val owner = activity as? MainActivity
        if (contact != null && owner?.isCurrentCaller(contact) == true) {
            activity.startContactDetailsIntent(contact, privateProvider = owner.isCompanionCaller(contact)) { owner.isCurrentCaller(contact) }
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    fun updateItems(newItems: List<CallLogItem>, highlightText: String = "", committed: () -> Unit = {}) {
        if (refreshItemsListener != null) {
            val numbers = CallBackLater(activity).getEntries().map { it.number }
            if (numbers != callBackNumbers) { callBackNumbers = numbers; callBackMatches.clear() }
        }

        if (textToHighlight != highlightText) {
            textToHighlight = highlightText
            submitList(newItems) {
                recyclerView.post {
                    notifyDataSetChanged()
                }
                committed()
            }
            finishActMode()
        } else {
            submitList(newItems) { committed() }
        }
    }

    private fun getSelectedItems() = currentList.filterIsInstance<RecentCall>()
        .filter { selectedKeys.contains(it.getItemId()) }

    private fun getSelectedPhoneNumber() = getSelectedItems().firstOrNull()?.phoneNumber

    private fun getSelectedName() = getSelectedItems().firstOrNull()?.name

    private fun showPopupMenu(view: View, call: RecentCall) {
        finishActMode()
        val contact = findContactByCall(call)
        val selectedNumber = "tel:${call.phoneNumber}"

        activity.dpadPopupMenu(view).apply {
            inflate(R.menu.menu_recent_item_options)
            val areMultipleSIMsAvailable = activity.areMultipleSIMsAvailable()
            val slotsVerified = areMultipleSIMsAvailable && activity.hasVerifiedSimPair()
            menu.apply {
                findItem(R.id.cab_call).isVisible = !areMultipleSIMsAvailable && !call.isUnknownNumber
                findItem(R.id.cab_call_sim_1).isVisible = areMultipleSIMsAvailable && !call.isUnknownNumber
                findItem(R.id.cab_call_sim_1).setTitle(if (slotsVerified) R.string.call_from_sim_1 else R.string.phone_choose_calling_line)
                findItem(R.id.cab_call_sim_2).isVisible = slotsVerified && !call.isUnknownNumber
                findItem(R.id.cab_send_sms).isVisible = !call.isUnknownNumber
                findItem(R.id.cab_view_details).isVisible = contact != null && !call.isUnknownNumber
                findItem(R.id.cab_add_number).isVisible = !call.isUnknownNumber
                findItem(R.id.cab_copy_number).isVisible = !call.isUnknownNumber
                findItem(R.id.cab_show_call_details).isVisible = !call.isUnknownNumber
                findItem(R.id.cab_number_history).isVisible = !call.isUnknownNumber
                findItem(R.id.cab_call_back_later).isVisible = !call.isUnknownNumber
                findItem(R.id.cab_delete_number_calls).isVisible = !call.isUnknownNumber
                findItem(R.id.cab_block_number).title = activity.getString(R.string.block_number)
                findItem(R.id.cab_block_number).isVisible = isNougatPlus() && !call.isUnknownNumber
                findItem(R.id.cab_remove_default_sim).isVisible = (activity.config.getCustomSIM(selectedNumber) ?: "") != "" && !call.isUnknownNumber
            }

            setOnMenuItemClickListener { item ->
                val callId = call.id
                when (item.itemId) {
                    R.id.cab_call -> {
                        executeItemMenuOperation(callId) {
                            callContact()
                        }
                    }

                    R.id.cab_call_sim_1 -> {
                        executeItemMenuOperation(callId) {
                            callContact(if (slotsVerified) true else null)
                        }
                    }

                    R.id.cab_call_sim_2 -> {
                        executeItemMenuOperation(callId) {
                            callContact(false)
                        }
                    }

                    R.id.cab_send_sms -> {
                        executeItemMenuOperation(callId) {
                            sendSMS()
                        }
                    }

                    R.id.cab_view_details -> {
                        executeItemMenuOperation(callId) {
                            launchContactDetailsIntent(contact)
                        }
                    }

                    R.id.cab_add_number -> {
                        executeItemMenuOperation(callId) {
                            addNumberToContact()
                        }
                    }

                    R.id.cab_show_call_details -> {
                        executeItemMenuOperation(callId) {
                            showCallDetails()
                        }
                    }

                    R.id.cab_block_number -> blockSingleVisibleCall(call)

                    R.id.cab_remove -> {
                        selectedKeys.add(callId)
                        askConfirmRemove()
                    }

                    R.id.cab_number_history -> NumberHistoryDialog(activity as SimpleActivity, call.phoneNumber, contact?.getNameToDisplay() ?: call.name)

                    R.id.cab_delete_number_calls -> askConfirmRemoveNumber(call)

                    R.id.cab_call_back_later -> AddCallBackLaterDialog(activity as SimpleActivity, call.phoneNumber, contact?.getNameToDisplay() ?: call.name)

                    R.id.cab_copy_number -> {
                        executeItemMenuOperation(callId) {
                            copyNumber()
                        }
                    }

                    R.id.cab_remove_default_sim -> {
                        executeItemMenuOperation(callId) {
                            removeDefaultSIM()
                        }
                    }
                }
                true
            }
            show()
        }
    }

    private fun executeItemMenuOperation(callId: Int, callback: () -> Unit) {
        selectedKeys.add(callId)
        callback()
        selectedKeys.remove(callId)
    }

    private inner class RecentCallViewHolder(val binding: ItemRecentCallBinding) : ViewHolder(binding.root) {
        fun bind(call: RecentCall, position: Int) = bindView(
            item = call,
            // OK works on a hidden caller too: its short list has only Delete and Block
            allowSingleClick = refreshItemsListener != null,
            allowLongClick = refreshItemsListener != null && !call.isUnknownNumber
        ) { _, _ ->
            binding.apply {
                // only the focus frame: Commons' grey focused background faded out slowly and left grey trails on
                // the rows when an arrow was held
                root.background = activity.listCardBackground()
                root.applyDpadFocusHighlight()

                val currentFontSize = fontSize * 0.94f
                itemRecentsHolder.isSelected = selectedKeys.contains(call.id)
                val matchingContact = if (call.id == expandedCallId) findContactByCall(call) else null
                val name = call.name
                val formatPhoneNumbers = activity.config.formatPhoneNumbers
                var nameToShow = if (name == call.phoneNumber && formatPhoneNumbers) {
                    name.formatPhoneNumber()
                } else {
                    name
                }
                val isMissed = call.type == Calls.MISSED_TYPE || call.type == Calls.REJECTED_TYPE
                val shouldShowDuration = !isMissed && call.duration > 0

                if (refreshItemsListener == null) {
                    // show specific number at "Show call details" dialog too
                    val typePart = call.specificType
                        .takeIf { it.isNotBlank() }?.let { " - $it" }.orEmpty()

                    val numPart = call.specificNumber
                        .takeIf { it.isNotBlank() }
                        ?.let { if (formatPhoneNumbers) it.formatPhoneNumber() else it }
                        ?.let { ", $it" }
                        .orEmpty()

                    nameToShow = "$name$typePart$numPart"
                }

                val shownName = SpannableStringBuilder(
                    if (textToHighlight.isNotEmpty() && nameToShow.contains(textToHighlight, true)) {
                        nameToShow.highlightTextPart(textToHighlight, rowLook.match)
                    } else {
                        SpannableString(nameToShow)
                    }
                )

                // several calls in a row with the same number: "(4)" in the main color, like the count of a group
                if (call.groupedCalls != null) {
                    val start = shownName.length
                    shownName.append(" (${call.groupedCalls.size})")
                    shownName.setSpan(ForegroundColorSpan(rowLook.match), start, shownName.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }

                itemRecentsName.apply {
                    text = shownName
                    setTextColor(textColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, currentFontSize)
                    isSelected = false
                }

                // in the "call back later" list: a star before the name
                itemRecentsStar.apply {
                    val starred = refreshItemsListener != null && !call.isUnknownNumber && isInCallBackList(call.phoneNumber)
                    beVisibleIf(starred)
                    if (starred) {
                        applyColorFilter(properPrimaryColor)
                    }
                }

                // second line: number type (a contact) or place (an unknown number) • time • how long; red when missed
                itemRecentsDateTime.apply {
                    val parts = ArrayList<String>(3)
                    if (refreshItemsListener != null) {
                        call.specificType.takeIf { it.isNotBlank() }?.let { parts.add(it) }
                        parts.add(getTimeText(call.startTS))
                    } else {
                        parts.add(call.startTS.formatDateOrTime(context, hideTimeOnOtherDays = false, showCurrentYear = false, hideTodaysDate = false))
                    }

                    if (shouldShowDuration) {
                        parts.add(context.formatSecondsToShortTimeString(call.duration))
                    }

                    val rendered = parts.joinToString(" • ")
                    text = rendered
                    val token = Any()
                    tag = token
                    if (refreshItemsListener != null && call.specificType.isBlank() && !call.isUnknownNumber) {
                        val locale = Locale.getDefault()
                        locationLookup.execute {
                            val detail = runCatching { getDetailLabel(call, locale) }.getOrNull()
                            if (!detail.isNullOrBlank()) activity.runOnUiThread {
                                if (!activity.isFinishing && !activity.isDestroyed && tag === token &&
                                    isAttachedToWindow && currentList.any { it === call }) text = "$detail • $rendered"
                            }
                        }
                    }
                    setTextColor(if (isMissed) missedCallColor else secondaryTextColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, currentFontSize * 0.8f)
                    if (!showOverflowMenu) {
                        setPadding(0, 0, durationPadding, 0)
                    }
                }

                itemRecentsSimImage.beVisibleIf(areMultipleSIMsAvailable && call.simID != -1)
                itemRecentsSimId.beVisibleIf(areMultipleSIMsAvailable && call.simID != -1)
                if (areMultipleSIMsAvailable && call.simID != -1) {
                    val simColor = getAdjustedSimColor(call.simColor)
                    itemRecentsSimImage.applyColorFilter(simColor)
                    itemRecentsSimId.setTextColor(simColor.getContrastColor())
                    itemRecentsSimId.text = call.simID.toString()
                }

                SimpleContactsHelper(root.context).loadContactImage(call.photoUri, itemRecentsImage, call.name)

                itemRecentsImage.apply {
                    setOnClickListener(null)
                    setOnLongClickListener(null)
                    if (profileIconClick != null && !call.isUnknownNumber) {
                        setBackgroundResource(R.drawable.selector_clickable_circle)

                        setOnClickListener {
                            if (!actModeCallback.isSelectable) {
                                profileIconClick.invoke(call)
                            } else {
                                viewClicked(call)
                            }
                        }
                        setOnLongClickListener {
                            viewLongClicked()
                            true
                        }
                    }
                }

                val drawable = when (call.type) {
                    Calls.OUTGOING_TYPE -> outgoingCallIcon
                    Calls.MISSED_TYPE, Calls.REJECTED_TYPE -> incomingMissedCallIcon
                    else -> incomingCallIcon
                }

                itemRecentsType.setImageDrawable(drawable)
                val stateLabel = when (HistoryRowState.fromCallType(call.type)) {
                    HistoryRowState.INCOMING -> R.string.phone_history_state_incoming
                    HistoryRowState.OUTGOING -> R.string.phone_history_state_outgoing
                    HistoryRowState.MISSED -> R.string.phone_history_state_missed
                    HistoryRowState.REJECTED -> R.string.phone_history_state_rejected
                    null -> null
                }
                ViewCompat.setStateDescription(root, stateLabel?.let { resources.getString(it) })


                overflowMenuIcon.beVisibleIf(showOverflowMenu)
                overflowMenuIcon.drawable.apply {
                    mutate()
                    setTint(activity.getProperTextColor())
                }

                overflowMenuIcon.setOnClickListener {
                    showPopupMenu(overflowMenuAnchor, call)
                }

                if (refreshItemsListener != null) {
                    applyDayCard(root, position)
                    bindShade(this, call, matchingContact)
                    // another row got the focus: the open actions close
                    root.setOnFocusChangeListener { _, hasFocus ->
                        if (hasFocus && expandedCallId != NO_EXPANDED && expandedCallId != call.id) {
                            closeShade(focusRow = false)
                        }
                    }
                }
            }
        }
    }

    /** The calls of one day sit together on one rounded card, like the history on newer phones. */
    private fun applyDayCard(row: View, position: Int) {
        val previousIsCall = currentList.getOrNull(position - 1) is RecentCall
        val nextIsCall = currentList.getOrNull(position + 1) is RecentCall
        val top = if (previousIsCall) 0f else cardRadius
        val bottom = if (nextIsCall) 0f else cardRadius
        row.background = GradientDrawable().apply {
            cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
            setColor(activity.dpadCardColor())
        }

        (row.layoutParams as? ViewGroup.MarginLayoutParams)?.apply {
            leftMargin = cardMargin
            rightMargin = cardMargin
            bottomMargin = if (nextIsCall) 0 else cardMargin
        }
    }

    /** "Mobile" for a contact's number, the town or country for a number that is not saved. */
    private fun getDetailLabel(call: RecentCall, locale: Locale): String? {
        if (call.isUnknownNumber) {
            return null
        }

        if (call.specificType.isNotBlank()) {
            return call.specificType
        }

        val phoneNumber = try {
            PhoneNumberUtil.getInstance().parse(call.phoneNumber, locale.country)
        } catch (_: NumberParseException) {
            null
        } ?: return null

        val location = PhoneNumberOfflineGeocoder.getInstance().getDescriptionForNumber(phoneNumber, locale, locale.country)
        return when {
            location.isNullOrBlank() -> null
            call.specificNumber.isEmpty() -> location
            // a saved contact: only a number from abroad says where it is
            phoneNumber.countryCodeSource != Phonenumber.PhoneNumber.CountryCodeSource.FROM_DEFAULT_COUNTRY &&
                location != locale.displayCountry -> location

            else -> null
        }
    }

    /** "Just now" and "12 min ago" for the last hour, the time of day after that. */
    private fun getTimeText(timestamp: Long): String {
        val ago = System.currentTimeMillis() - timestamp
        return when {
            ago in 0 until MINUTE_MS -> activity.getString(R.string.port_just_now)
            ago in MINUTE_MS until HOUR_MS -> activity.getString(R.string.port_minutes_ago, (ago / MINUTE_MS).toInt())
            else -> timestamp.formatTime(activity)
        }
    }

    private fun isInCallBackList(number: String): Boolean {
        if (callBackMatches.size >= 4_000) callBackMatches.clear()
        return callBackMatches.getOrPut(number) { callBackNumbers.any { PhoneNumberUtils.compare(it, number) } }
    }

    // ---- the actions under a call, opened with OK ----

    internal fun refreshOpenShade() {
        val position = currentList.indexOfFirst { it is RecentCall && it.id == expandedCallId }
        if (position >= 0) notifyItemChanged(position)
    }

    /** OK on a call: its actions open under it (or close again); the first one gets the focus. */
    fun toggleShade(call: RecentCall) {
        if (expandedCallId == call.id) {
            closeShade(focusRow = true)
            return
        }

        val previous = currentList.indexOfFirst { it is RecentCall && it.id == expandedCallId }
        expandedCallId = call.id
        focusShadeOnBind = true
        if (previous >= 0) {
            notifyItemChanged(previous)
        }

        val position = currentList.indexOfFirst { it is RecentCall && it.id == call.id }
        if (position >= 0) {
            notifyItemChanged(position)
        }
    }

    /** Back with the actions open: they close and the call keeps the focus. Returns false if none were open. */
    fun closeShade(focusRow: Boolean = true): Boolean {
        if (expandedCallId == NO_EXPANDED) {
            return false
        }

        val position = currentList.indexOfFirst { it is RecentCall && it.id == expandedCallId }
        expandedCallId = NO_EXPANDED
        focusShadeOnBind = false
        if (position >= 0) {
            val row = recyclerView.findViewHolderForAdapterPosition(position)?.itemView
            if (focusRow && row != null && row.hasFocus()) {
                // the action that had the focus goes away: the row itself takes it first
                row.requestFocus()
            }
            notifyItemChanged(position)
        }
        return true
    }

    /**
     * ↑ / ↓ on a call with its actions open: from the call down into the actions, through them, and from the first
     * one back up to the call. Returns false when the arrow leaves the call, the list moves on to the next one then.
     */
    fun moveInShade(focused: View, direction: Int): Boolean {
        val row = recyclerView.findContainingItemView(focused) ?: return false
        val shade = row.findViewById<ViewGroup>(R.id.item_recents_actions) ?: return false
        if (shade.visibility != View.VISIBLE || shade.childCount == 0) {
            return false
        }

        val index = if (focused == row) -1 else shade.indexOfChild(focused)
        if (focused != row && index < 0) {
            return false
        }

        val target = index + direction
        return when {
            target in 0 until shade.childCount -> shade.getChildAt(target).requestFocus()
            target == -1 -> row.requestFocus()
            else -> false
        }
    }

    /** After a recording was deleted: the call's actions are built again, the focus back on them. */
    private fun refreshShade(call: RecentCall) {
        val position = currentList.indexOfFirst { it is RecentCall && it.id == call.id }
        if (position >= 0 && expandedCallId == call.id) {
            focusShadeOnBind = true
            notifyItemChanged(position)
        }
    }

    private fun bindShade(binding: ItemRecentCallBinding, call: RecentCall, contact: Contact?) {
        val shade = binding.itemRecentsActions
        val scope = Any()
        shade.tag = scope
        // the open actions are built again (e.g. in new colors): the selected one stays selected
        if (call.id == expandedCallId) shade.focusedChild?.let { selectedAction = shade.indexOfChild(it) }
        if (shade.childCount > 0) {
            shade.removeAllViews()
        }

        if (call.id != expandedCallId) {
            shade.beGone()
            return
        }

        val shownName = contact?.getNameToDisplay() ?: call.name
        val simpleActivity = activity as SimpleActivity
        val actions = ArrayList<Pair<Int, () -> Unit>>()
        if (call.isUnknownNumber) {
            // a private / unknown caller: no number to call, text or save, so only these two
            actions.add(org.fossify.commons.R.string.delete to { askConfirmRemoveCall(call) })
            val on = activity.config.blockHiddenNumbers
            actions.add((if (on) R.string.port_unblock_hidden_action else R.string.port_block_hidden_action) to {
                toggleHiddenBlocking(call)
            })
            addShadeViews(binding, call, actions)
            return
        }
        if (!call.isUnknownNumber) {
            actions.add(R.string.call to { simpleActivity.startCallWithConfirmationCheck(call.phoneNumber, call.name) })
            actions.add(R.string.port_message to { activity.launchSendSMSIntent(call.phoneNumber) })
            if (contact != null) {
                actions.add(R.string.port_open_contact to {
                    if (findContactByCall(call) === contact)
                        activity.startContactDetailsIntent(contact, privateProvider = (activity as? MainActivity)?.isCompanionCaller(contact) == true) { findContactByCall(call) === contact }
                })
            } else {
                actions.add(R.string.add_number_to_contact to { activity.startAddContactIntent(call.phoneNumber) })
            }
            actions.add(R.string.port_number_history to { NumberHistoryDialog(simpleActivity, call.phoneNumber, shownName) })
            actions.add(R.string.port_call_back_later to { AddCallBackLaterDialog(simpleActivity, call.phoneNumber, shownName) })
        }
        // block straight from the list (asks first); unblocking stays in the menu's "Blocked numbers"
        if (!call.isUnknownNumber && isNougatPlus() && !activity.isEmergencyNumberHere(call.phoneNumber)) {
            actions.add(R.string.block_number to { blockSingleVisibleCall(call) })
        }
        actions.add(R.string.port_more_actions to { showPopupMenu(binding.overflowMenuAnchor, call) })
        addShadeViews(binding, call, actions)
        // Don't delay opening or keyboard focus while MediaStore/Telecom are queried.
        val snapshot = call.groupedCalls?.take(256) ?: listOf(call)
        val context = activity.applicationContext
        recordingLookup.execute {
            val recordings = CallRecorder.forCalls(context, snapshot)
            if (recordings.isEmpty()) return@execute
            activity.runOnUiThread {
                fun current() = !activity.isFinishing && !activity.isDestroyed && expandedCallId == call.id &&
                    shade.tag === scope && shade.isShown && shade.isAttachedToWindow &&
                    currentList.any { it === call }
                if (!current()) return@runOnUiThread
                addShadeAction(shade, R.string.port_call_recording) {
                    if (current()) RecordingsDialog(activity, only = recordings, onDone = { refreshShade(call) })
                }
            }
        }
    }

    private fun addShadeViews(binding: ItemRecentCallBinding, call: RecentCall, actions: List<Pair<Int, () -> Unit>>) {
        val shade = binding.itemRecentsActions
        actions.forEach { (title, action) -> addShadeAction(shade, title, action) }
        shade.beVisible()
        if (selectedAction != -1) shade.post {
            // after the list has settled: it gives the focus to the whole row first
            val action = shade.getChildAt(selectedAction)
            selectedAction = -1
            if (expandedCallId == call.id && binding.root.isFocused) action?.requestFocus()
        }

        if (focusShadeOnBind) {
            focusShadeOnBind = false
            shade.post {
                if (expandedCallId == call.id) {
                    shade.getChildAt(0)?.requestFocus()
                }
            }
        }
    }

    private fun addShadeAction(shade: ViewGroup, title: Int, action: () -> Unit) {
        val padding = resources.getDimension(R.dimen.normal_margin).toInt()
        val view = TextView(activity).apply {
            text = activity.getString(title)
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, fontSize * 0.9f)
            setPadding(padding, padding / 2, padding, padding / 2)
            isFocusable = true
            isClickable = true
            applyDpadFocusHighlight()
            setOnClickListener { action() }
        }
        shade.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun getAdjustedSimColor(simColor: Int): Int {
        return cachedSimColors.getOrPut(simColor to backgroundColor) {
            simColor.adjustForContrast(backgroundColor)
        }
    }

    private inner class RecentCallDateViewHolder(val binding: ItemRecentsDateBinding) : ViewHolder(binding.root) {
        fun bind(date: CallLogItem.Date) {
            // only a header, the arrows skip it
            itemView.isFocusable = false
            binding.dateTextView.apply {
                setTextColor(secondaryTextColor)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, fontSize * 0.76f)

                val now = DateTime.now()
                text = when (date.dayCode) {
                    now.millis.getDayCode() -> activity.getString(R.string.today)
                    now.minusDays(1).millis.getDayCode() -> activity.getString(R.string.yesterday)
                    else -> date.timestamp.formatDateOrTime(
                        context = activity,
                        hideTimeOnOtherDays = true,
                        showCurrentYear = false
                    )
                }
            }
        }
    }

    companion object {
        private val locationLookup = ThreadPoolExecutor(1, 1, 15L, TimeUnit.SECONDS,
            ArrayBlockingQueue(12), ThreadPoolExecutor.DiscardOldestPolicy()).apply { allowCoreThreadTimeOut(true) }
        private val recordingLookup = ThreadPoolExecutor(1, 1, 15L, TimeUnit.SECONDS,
            ArrayBlockingQueue(1), ThreadPoolExecutor.DiscardOldestPolicy()).apply { allowCoreThreadTimeOut(true) }
        private const val VIEW_TYPE_DATE = 0
        private const val VIEW_TYPE_CALL = 1
        private const val NO_EXPANDED = Int.MIN_VALUE
        private const val MINUTE_MS = 60_000L
        private const val HOUR_MS = 3_600_000L
    }
}

class RecentCallsDiffCallback : DiffUtil.ItemCallback<CallLogItem>() {

    override fun areItemsTheSame(oldItem: CallLogItem, newItem: CallLogItem) = oldItem.getItemId() == newItem.getItemId()

    override fun areContentsTheSame(oldItem: CallLogItem, newItem: CallLogItem): Boolean {
        return when {
            oldItem is CallLogItem.Date && newItem is CallLogItem.Date -> oldItem.timestamp == newItem.timestamp && oldItem.dayCode == newItem.dayCode
            oldItem is RecentCall && newItem is RecentCall -> {
                oldItem.phoneNumber == newItem.phoneNumber &&
                        oldItem.name == newItem.name &&
                        oldItem.photoUri == newItem.photoUri &&
                        oldItem.startTS == newItem.startTS &&
                        oldItem.duration == newItem.duration &&
                        oldItem.type == newItem.type &&
                        oldItem.simID == newItem.simID &&
                        oldItem.simColor == newItem.simColor &&
                        oldItem.historyIdentity == newItem.historyIdentity &&
                        oldItem.specificNumber == newItem.specificNumber &&
                        oldItem.specificType == newItem.specificType &&
                        oldItem.isUnknownNumber == newItem.isUnknownNumber &&
                        oldItem.groupedCalls == newItem.groupedCalls
            }

            else -> false
        }
    }
}