package com.shomer.phone.adapters

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.graphics.drawable.Icon
import android.net.Uri
import android.text.TextUtils
import android.util.TypedValue
import android.view.*
import android.widget.ImageView
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import com.bumptech.glide.Glide
import org.fossify.commons.adapters.MyRecyclerViewAdapter
import org.fossify.commons.databinding.ItemContactWithoutNumberBinding
import org.fossify.commons.databinding.ItemContactWithoutNumberGridBinding
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.dialogs.FeatureLockedDialog
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.*
import org.fossify.commons.interfaces.ItemMoveCallback
import org.fossify.commons.interfaces.ItemTouchHelperContract
import org.fossify.commons.interfaces.StartReorderDragListener
import org.fossify.commons.models.contacts.Contact
import org.fossify.commons.views.MyRecyclerView
import com.shomer.phone.theme.shomerLook
import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.extensions.areMultipleSIMsAvailable
import com.shomer.phone.extensions.hasVerifiedSimPair
import com.shomer.phone.extensions.callContactWithSim
import com.shomer.phone.extensions.config
import com.shomer.phone.extensions.startContactDetailsIntent
import com.shomer.phone.extensions.dumberKitContacts
import com.shomer.phone.extensions.startActivityOnTop
import com.shomer.phone.extensions.startCallWithConfirmationCheck
import com.shomer.phone.activities.MainActivity
import com.shomer.phone.activities.ManageSpeedDialActivity
import com.shomer.phone.helpers.SpeedDialCodec
import com.shomer.phone.dialogs.chooseContactNumber
import com.shomer.phone.helpers.applyDpadFocusHighlight
import com.shomer.phone.helpers.ContactPopupRecipient
import com.shomer.phone.helpers.dpadPopupMenu
import android.provider.ContactsContract
import com.shomer.phone.interfaces.RefreshItemsListener
import java.util.Collections

class ContactsAdapter(
    activity: SimpleActivity,
    var contacts: MutableList<Contact>,
    recyclerView: MyRecyclerView,
    highlightText: String = "",
    private val refreshItemsListener: RefreshItemsListener? = null,
    var viewType: Int = VIEW_TYPE_LIST,
    private val showDeleteButton: Boolean = true,
    private val enableDrag: Boolean = false,
    private val allowLongClick: Boolean = true,
    itemClick: (Any) -> Unit,
    val profileIconClick: ((Any) -> Unit)? = null,
    private val privateProviderFor: ((Contact) -> Boolean)? = null,
    private val contactAllowed: (Contact) -> Boolean = { true }
) : MyRecyclerViewAdapter(activity, recyclerView, itemClick),
    ItemTouchHelperContract, MyRecyclerView.MyZoomListener {

    companion object {
        internal fun dialpadDiff(old: List<Contact>, next: List<Contact>, highlightChanged: Boolean) =
            androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
                override fun getOldListSize() = old.size
                override fun getNewListSize() = next.size
                override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                    old[oldItemPosition] === next[newItemPosition]
                override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) = !highlightChanged
            }, false)

    }

    internal fun isCurrentContact(contact: Contact) = contactAllowed(contact)
    private var textToHighlight = highlightText
    var fontSize: Float = activity.getTextSize()
    private var touchHelper: ItemTouchHelper? = null
    private var startReorderDragListener: StartReorderDragListener? = null
    var onDragEndListener: (() -> Unit)? = null
    var onSpanCountListener: (Int) -> Unit = {}


    init {
        setupDragListener(true)

        if (recyclerView.layoutManager is GridLayoutManager) {
            setupZoomListener(this)
        }

        if (enableDrag) {
            touchHelper = ItemTouchHelper(ItemMoveCallback(this, viewType == VIEW_TYPE_GRID))
            touchHelper!!.attachToRecyclerView(recyclerView)

            startReorderDragListener = object : StartReorderDragListener {
                override fun requestDrag(viewHolder: RecyclerView.ViewHolder) {
                    touchHelper?.startDrag(viewHolder)
                }
            }
        }
    }

    override fun getActionMenuId() = R.menu.cab_contacts

    private var cabVerifiedSlots = false

    override fun prepareActionMode(menu: Menu) {
        val hasMultipleSIMs = activity.areMultipleSIMsAvailable()
        val slotsVerified = hasMultipleSIMs && activity.hasVerifiedSimPair()
        cabVerifiedSlots = slotsVerified
        val isOneItemSelected = isOneItemSelected()
        val selectedNumber = getSelectedPhoneNumber().orEmpty()

        menu.apply {
            findItem(R.id.cab_call_sim_1).isVisible = hasMultipleSIMs && isOneItemSelected
            findItem(R.id.cab_call_sim_1).setTitle(if (slotsVerified) R.string.call_from_sim_1 else R.string.phone_choose_calling_line)
            findItem(R.id.cab_call_sim_2).isVisible = slotsVerified && isOneItemSelected
            findItem(R.id.cab_remove_default_sim).isVisible = isOneItemSelected && (activity.config.getCustomSIM(selectedNumber) ?: "") != ""

            findItem(R.id.cab_delete).isVisible = showDeleteButton
            findItem(R.id.cab_create_shortcut).title = activity.addLockedLabelIfNeeded(R.string.create_shortcut)
            findItem(R.id.cab_create_shortcut).isVisible = isOneItemSelected && isOreoPlus()
            findItem(R.id.cab_view_details).isVisible = isOneItemSelected
            findItem(R.id.cab_block_unblock_contact).isVisible = isOneItemSelected && isNougatPlus()
            getCabBlockContactTitle { title ->
                findItem(R.id.cab_block_unblock_contact).title = title
            }
        }
    }

    override fun actionItemPressed(id: Int) {
        if (selectedKeys.isEmpty()) {
            return
        }

        when (id) {
            R.id.cab_block_unblock_contact -> tryBlockingUnblocking()
            R.id.cab_call_sim_1 -> callContact(if (cabVerifiedSlots) true else null)
            R.id.cab_call_sim_2 -> callContact(false)
            R.id.cab_remove_default_sim -> removeDefaultSIM()
            R.id.cab_delete -> askConfirmDelete()
            R.id.cab_send_sms -> sendSMS()
            R.id.cab_view_details -> viewContactDetails()
            R.id.cab_create_shortcut -> tryCreateShortcut()
            R.id.cab_select_all -> selectAll()
        }
    }

    override fun getSelectableItemCount() = contacts.size

    override fun getIsItemSelectable(position: Int) = true

    override fun getItemSelectionKey(position: Int) = contacts.getOrNull(position)?.rawId

    override fun getItemKeyPosition(key: Int) = contacts.indexOfFirst { it.rawId == key }

    @SuppressLint("NotifyDataSetChanged")
    override fun onActionModeCreated() {
        notifyDataSetChanged()
    }

    @SuppressLint("NotifyDataSetChanged")
    override fun onActionModeDestroyed() {
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = Binding.getByItemViewType(viewType).inflate(layoutInflater, parent, false)
        return createViewHolder(binding.root)
    }

    override fun getItemViewType(position: Int): Int {
        return viewType
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val contact = contacts[position]
        holder.bindView(contact, true, allowLongClick) { itemView, _ ->
            val viewType = getItemViewType(position)
            setupView(Binding.getByItemViewType(viewType).bind(itemView), contact, holder)
        }

        // keypad phones: holding OK shows the contact's actions (instead of the touch multi-select mode), like in
        // DumberKit Contacts; set after bindView(), which puts Commons' own listeners on the row
        if (refreshItemsListener != null && allowLongClick) {
            holder.itemView.setOnLongClickListener {
                showContactActions(it, contact)
                true
            }
        }
        bindViewHolder(holder)
    }

    private fun showContactActions(anchor: View, contact: Contact) {
        val hasNumber = contact.phoneNumbers.isNotEmpty()
        val multipleSIMs = activity.areMultipleSIMsAvailable()
        val slotsVerified = multipleSIMs && activity.hasVerifiedSimPair()
        activity.isContactBlocked(contact) { blocked ->
            activity.runOnUiThread {
                val row = recyclerView.findContainingItemView(anchor)
                if (activity.isFinishing || activity.isDestroyed || !contactAllowed(contact) || !anchor.isAttachedToWindow || row == null ||
                    contacts.getOrNull(recyclerView.getChildAdapterPosition(row))?.let { sameContact(it, contact) } != true)
                    return@runOnUiThread
                activity.dpadPopupMenu(anchor).apply {
                    menu.apply {
                        if (hasNumber && multipleSIMs) {
                            add(0, R.id.cab_call_sim_1, 0, if (slotsVerified) R.string.call_from_sim_1 else R.string.phone_choose_calling_line)
                            if (slotsVerified) add(0, R.id.cab_call_sim_2, 1, R.string.call_from_sim_2)
                        } else if (hasNumber) {
                            add(0, R.id.dpad_call, 0, R.string.call)
                        }
                        if (hasNumber) {
                            add(0, R.id.cab_send_sms, 2, R.string.send_sms)
                        }
                        if (privateProviderFor?.invoke(contact) != true)
                            add(0, R.id.dpad_toggle_favorite, 3, if (contact.starred == 1) R.string.remove_from_favorites else R.string.add_to_favorites)
                        add(0, R.id.dpad_edit, 4, if (privateProviderFor?.invoke(contact) == true)
                            R.string.port_open_contact else R.string.edit_contact)
                        if (hasNumber) {
                            add(0, R.id.dpad_set_speed_dial, 4, R.string.speed_dial_set_for_contact)
                        }
                        if (isNougatPlus()) {
                            add(0, R.id.cab_block_unblock_contact, 5, if (blocked) R.string.unblock_contact else R.string.block_contact)
                        }
                        // in the favorites only taking the contact out of them, deleting is left to the contact list
                        if (showDeleteButton && privateProviderFor?.invoke(contact) != true) {
                            add(0, R.id.cab_delete, 6, R.string.delete)
                        }
                    }

                    setOnMenuItemClickListener { item ->
                        if (activity.isFinishing || activity.isDestroyed || !contactAllowed(contact) ||
                            contacts.none { sameContact(it, contact) }) return@setOnMenuItemClickListener false
                        when (item.itemId) {
                            R.id.dpad_call -> (activity as SimpleActivity).startCallWithConfirmationCheck(contact)
                            R.id.cab_call_sim_1 -> callContactFromPopup(contact, if (slotsVerified) true else null)
                            R.id.cab_call_sim_2 -> callContactFromPopup(contact, false)
                            R.id.cab_send_sms -> choosePopupNumber(contact, smsOnly = true) { number ->
                                activity.launchSendSMSIntent(number)
                            }
                            R.id.dpad_toggle_favorite -> toggleFavorite(contact)
                            R.id.dpad_edit -> editContact(contact)
                            R.id.dpad_set_speed_dial -> choosePopupNumber(contact) { number -> setSpeedDial(contact, number) }
                            R.id.cab_block_unblock_contact -> runForContact(contact) { tryBlockingUnblocking() }
                            R.id.cab_delete -> runForContact(contact) { askConfirmDelete() }
                        }
                        true
                    }
                    show()
                }
            }
        }
    }

    private fun sameContact(a: Contact, b: Contact): Boolean =
        a.rawId == b.rawId && a.contactId == b.contactId && a.source == b.source &&
            a.getNameToDisplay() == b.getNameToDisplay() &&
            a.phoneNumbers.map { it.value } == b.phoneNumbers.map { it.value }

    /** Reuses actions that pin a snapshot before their asynchronous work starts. */
    private fun runForContact(contact: Contact, action: () -> Unit) {
        if (!contactAllowed(contact) || contacts.count { it.rawId == contact.rawId } != 1 || contacts.none { sameContact(it, contact) }) {
            activity.toast(R.string.port_phone_no_action_number)
            return
        }
        selectedKeys.clear()
        selectedKeys.add(contact.rawId)
        action()
        selectedKeys.clear()
    }

    private fun toggleFavorite(contact: Contact) {
        if (!contactAllowed(contact) || contact.isPrivate()) return
        ensureBackgroundThread {
            val list = arrayListOf(contact)
            if (contact.starred == 1) {
                ContactsHelper(activity).removeFavorites(list)
            } else {
                ContactsHelper(activity).addFavorites(list)
            }
            activity.runOnUiThread {
                (activity as? MainActivity)?.refreshFragments() ?: refreshItemsListener?.refreshItems()
            }
        }
    }

    /** Opens the contact's editor in the contacts app (DumberKit Contacts). */
    private fun editContact(contact: Contact) {
        if (!contactAllowed(contact)) return
        if (privateProviderFor?.invoke(contact) == true) {
            activity.startContactDetailsIntent(contact, true) { contactAllowed(contact) && contacts.any { it === contact } }
            return
        }
        if (contact.isPrivate()) return
        ensureBackgroundThread {
            val lookupKey = SimpleContactsHelper(activity).getContactLookupKey(contact.rawId.toString())
            val uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_LOOKUP_URI, lookupKey)
            activity.runOnUiThread {
                Intent(Intent.ACTION_EDIT).apply {
                    setDataAndType(uri, ContactsContract.Contacts.CONTENT_ITEM_TYPE)
                    activity.dumberKitContacts()?.let { `package` = it }
                    activity.startActivityOnTop(this)
                }
            }
        }
    }

    override fun getItemCount() = contacts.size

    private fun getCabBlockContactTitle(callback: (String) -> Unit) {
        val contact = getSelectedItems().firstOrNull() ?: return callback("")

        activity.isContactBlocked(contact) { blocked ->
            val cabItemTitleRes = if (blocked) {
                R.string.unblock_contact
            } else {
                R.string.block_contact
            }

            callback(activity.getString(cabItemTitleRes))
        }
    }

    private fun tryBlockingUnblocking() {
        val contact = getSelectedItems().firstOrNull() ?: return

        // blocking is part of the phone app here, not a paid extra
        activity.isContactBlocked(contact) { blocked ->
            if (blocked) {
                tryUnblocking(contact)
            } else {
                tryBlocking(contact)
            }
        }
    }

    private fun tryBlocking(contact: Contact) {
        askConfirmBlock(contact) { contactBlocked ->
            val resultMsg = if (contactBlocked) {
                R.string.block_contact_success
            } else {
                R.string.block_contact_fail
            }

            activity.toast(resultMsg)
            finishActMode()
        }
    }

    private fun tryUnblocking(contact: Contact) {
        val contactUnblocked = activity.unblockContact(contact)
        val resultMsg = if (contactUnblocked) {
            R.string.unblock_contact_success
        } else {
            R.string.unblock_contact_fail
        }

        activity.toast(resultMsg)
        finishActMode()
    }

    private fun askConfirmBlock(contact: Contact, callback: (Boolean) -> Unit) {
        val baseString = R.string.block_confirmation
        val question = String.format(resources.getString(baseString), contact.name)

        ConfirmationDialog(activity, question) {
            val contactBlocked = activity.blockContact(contact)
            callback(contactBlocked)
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    fun updateItems(newItems: List<Contact>, highlightText: String = "", forceReplace: Boolean = false) {
        if (forceReplace || newItems.hashCode() != contacts.hashCode()) {
            contacts = ArrayList(newItems)
            textToHighlight = highlightText
            notifyDataSetChanged()
            finishActMode()
        } else if (textToHighlight != highlightText) {
            textToHighlight = highlightText
            notifyDataSetChanged()
        }
    }

    /** Snapshot objects are immutable for the dialpad. Never match on rawId or mutable hash. */
    fun updateDialpadItems(newItems: List<Contact>, highlightText: String,
        diff: androidx.recyclerview.widget.DiffUtil.DiffResult?) {
        val oldSize = contacts.size
        contacts = ArrayList(newItems)
        textToHighlight = highlightText
        when {
            diff != null -> diff.dispatchUpdatesTo(this)
            newItems.isEmpty() -> if (oldSize > 0) notifyItemRangeRemoved(0, oldSize)
            else -> notifyDataSetChanged()
        }
    }

    /** The speed dial list opens in "choose a slot" mode; OK on a slot (2-99) saves this number there. */
    private fun setSpeedDial(contact: Contact, number: String) {
        val destination = SpeedDialCodec.number(number)
        if (destination == null) {
            activity.toast(R.string.speed_dial_number_invalid)
            return
        }
        val phone = contact.phoneNumbers.firstOrNull { SpeedDialCodec.number(it.value) == destination }
        activity.startActivity(ManageSpeedDialActivity.getAssignIntent(activity, destination, contact.getNameToDisplay(),
            phone?.type, phone?.label))
    }

    /** The popup owns one bound row, not every contact with the same numeric raw ID. */
    private fun choosePopupNumber(contact: Contact, smsOnly: Boolean = false, action: (String) -> Unit) {
        val target = ContactPopupRecipient(contact)
        val owner = activity as SimpleActivity
        if (!contactAllowed(contact) || !target.isCurrent(contacts)) {
            owner.toast(R.string.port_phone_no_action_number)
            return
        }
        owner.chooseContactNumber(contact, smsOnly = smsOnly) { number ->
            if (!owner.isFinishing && !owner.isDestroyed) {
                if (contactAllowed(contact) && target.isCurrent(contacts)) action(number)
                else owner.toast(R.string.port_phone_no_action_number)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun callContactFromPopup(contact: Contact, useSimOne: Boolean?) {
        val owner = activity as SimpleActivity
        choosePopupNumber(contact) { number ->
            if (useSimOne == null) owner.startCallWithConfirmationCheck(number, contact.getNameToDisplay(), forceSimSelector = true)
            else owner.callContactWithSim(number, useSimOne)
        }
    }

    @SuppressLint("MissingPermission")
    private fun callContact(useSimOne: Boolean?) {
        val contact = getSelectedItems().singleOrNull() ?: return
        val owner = activity as SimpleActivity
        owner.chooseContactNumber(contact) { number ->
            if (!contacts.any { sameContact(it, contact) }) return@chooseContactNumber
            if (useSimOne == null) owner.startCallWithConfirmationCheck(number, contact.getNameToDisplay(), forceSimSelector = true)
            else owner.callContactWithSim(number, useSimOne)
        }
    }

    private fun removeDefaultSIM() {
        val contact = getSelectedItems().singleOrNull() ?: return
        (activity as SimpleActivity).chooseContactNumber(contact) { number ->
            if (contacts.any { sameContact(it, contact) }) {
                activity.config.removeCustomSIM(number)
                finishActMode()
            }
        }
    }

    private fun sendSMS() {
        val selected = getSelectedItems()
        if (selected.isEmpty() || selected.size > 30) {
            activity.toast(R.string.phone_contact_action_limit)
            return
        }
        val owner = activity as SimpleActivity
        val numbers = ArrayList<String>()
        fun choose(index: Int) {
            if (owner.isFinishing || owner.isDestroyed) return
            if (index == selected.size) {
                owner.launchSendSMSIntent(numbers.distinct().joinToString(";"))
                return
            }
            val contact = selected[index]
            if (contacts.none { sameContact(it, contact) }) return
            owner.chooseContactNumber(contact, smsOnly = true) { number ->
                if (contacts.any { sameContact(it, contact) }) {
                    numbers.add(number)
                    choose(index + 1)
                }
            }
        }
        choose(0)
    }

    private fun viewContactDetails() {
        val contact = getSelectedItems().firstOrNull() ?: return
        activity.startContactDetailsIntent(contact, privateProviderFor?.invoke(contact)) { isCurrentContact(contact) && contacts.any { it === contact } }
    }

    private fun askConfirmDelete() {
        val selected = getSelectedItems()
        if (selected.isEmpty()) return
        if (selected.any { it.isPrivate() }) {
            activity.toast(R.string.phone_private_contact_delete_in_contacts)
            return
        }
        val items = if (selected.size == 1) "\"${selected.single().getNameToDisplay()}\""
        else resources.getQuantityString(R.plurals.delete_contacts, selected.size, selected.size)
        val question = String.format(resources.getString(R.string.deletion_confirmation), items)
        ConfirmationDialog(activity, question) {
            activity.handlePermission(PERMISSION_WRITE_CONTACTS) { granted ->
                if (!granted) activity.toast(R.string.phone_contacts_delete_denied)
                else deleteContacts(selected.filter { target -> contacts.any { sameContact(it, target) } })
            }
        }
    }

    private fun deleteContacts(selected: List<Contact>) {
        val resolver = activity.contentResolver
        ensureBackgroundThread {
            var failed = 0
            val targetUri = ContactsContract.RawContacts.CONTENT_URI
            for (item in selected) {
                if (item.isPrivate()) { failed++; continue }
                val selector = "${ContactsContract.RawContacts._ID} = ? AND ${ContactsContract.RawContacts.CONTACT_ID} = ? AND ${ContactsContract.RawContacts.DELETED} = 0"
                val args = arrayOf(item.rawId.toString(), item.contactId.toString())
                val confirmed = runCatching {
                    val revision = resolver.query(targetUri, arrayOf(ContactsContract.RawContacts.VERSION,
                        ContactsContract.RawContacts.ACCOUNT_NAME), selector, args, null)?.use {
                        if (it.moveToFirst() && it.getString(1).orEmpty() == item.source) it.getString(0) else null
                    } ?: return@runCatching false
                    resolver.delete(targetUri, "$selector AND ${ContactsContract.RawContacts.VERSION} = ?",
                        args + revision) == 1
                }.getOrDefault(false)
                if (!confirmed) failed++
            }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (failed > 0 || selected.isEmpty()) activity.toast(R.string.phone_contacts_delete_unverified)
                refreshItemsListener?.refreshItems(invalidate = true)
                finishActMode()
            }
        }
    }

    private fun getSelectedItems(): ArrayList<Contact> {
        val selected = contacts.filter { selectedKeys.contains(it.rawId) && contactAllowed(it) }
        val counts = selected.groupingBy { it.rawId }.eachCount()
        return ArrayList(selected.filter { counts[it.rawId] == 1 })
    }

    private fun getSelectedPhoneNumber(): String? {
        return getSelectedItems().firstOrNull()?.getPrimaryNumber()
    }

    private fun tryCreateShortcut() {
        if (activity.isOrWasThankYouInstalled()) {
            createShortcut()
        } else {
            FeatureLockedDialog(activity) { }
        }
    }

    @SuppressLint("NewApi")
    private fun createShortcut() {
        val contact = contacts.firstOrNull { selectedKeys.contains(it.rawId) } ?: return
        val manager = activity.shortcutManager
        val owner = activity as? SimpleActivity ?: return
        if (!manager.isRequestPinShortcutSupported) return
        owner.chooseContactNumber(contact) { exactNumber ->
            if (contacts.none { sameContact(it, contact) }) return@chooseContactNumber
            val label = contact.getNameToDisplay()
            SimpleContactsHelper(owner).getShortcutImage(contact.photoUri, label) { image ->
                owner.runOnUiThread {
                    if (owner.isFinishing || owner.isDestroyed || !owner.hasWindowFocus() ||
                        contacts.none { sameContact(it, contact) }) return@runOnUiThread
                    val prefill = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", exactNumber, null))
                    val shortcut = ShortcutInfo.Builder(owner, contact.hashCode().toString())
                        .setShortLabel(label.ifBlank { exactNumber })
                        .setIcon(Icon.createWithBitmap(image))
                        .setIntent(prefill)
                        .build()
                    manager.requestPinShortcut(shortcut, null)
                }
            }
        }
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        if (!activity.isDestroyed && !activity.isFinishing) {
            Binding.getByItemViewType(holder.itemViewType).bind(holder.itemView).apply {
                Glide.with(activity).clear(itemContactImage)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupView(binding: ItemViewBinding, contact: Contact, holder: ViewHolder) {
        binding.apply {
            // only the focus frame: Commons' grey focused background faded out slowly and left grey trails on the
            // rows when an arrow was held
            root.background = null
            root.applyDpadFocusHighlight()
            itemContactFrame.isSelected = selectedKeys.contains(contact.rawId)

            itemContactImage.apply {
                if (profileIconClick != null && viewType != VIEW_TYPE_GRID) {
                    setBackgroundResource(R.drawable.selector_clickable_circle)

                    setOnClickListener {
                        if (!actModeCallback.isSelectable) {
                            profileIconClick.invoke(contact)
                        } else {
                            holder.viewClicked(contact)
                        }
                    }
                    setOnLongClickListener {
                        holder.viewLongClicked()
                        true
                    }
                }
            }

            itemContactName.apply {
                setTextColor(textColor)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, fontSize)

                val name = contact.getNameToDisplay()
                text = if (textToHighlight.isEmpty()) {
                    name
                } else {
                    val normalizedName = name.normalizeString()
                    val normalizedSearchText = textToHighlight.normalizeString()
                    if (normalizedName.contains(normalizedSearchText, true)) {
                        name.highlightTextPart(normalizedSearchText, activity.shomerLook().match)
                    } else {
                        var spacedTextToHighlight = textToHighlight
                        val strippedName = name.filterNot { it.isWhitespace() }
                        val strippedDigits = KeypadHelper.convertKeypadLettersToDigits(strippedName)
                        val startIndex = strippedDigits.indexOf(textToHighlight)

                        if (strippedDigits.contains(textToHighlight)) {
                            for (i in spacedTextToHighlight.indices) {
                                if (startIndex + i < name.length && name[startIndex + i].isWhitespace()) {
                                    spacedTextToHighlight = spacedTextToHighlight.replaceRange(i, i, " ")
                                }
                            }
                        }

                        name.highlightTextFromNumbers(spacedTextToHighlight, activity.shomerLook().match)
                    }
                }
            }

            if (enableDrag && textToHighlight.isEmpty()) {
                dragHandleIcon.apply {
                    beVisibleIf(selectedKeys.isNotEmpty())
                    applyColorFilter(textColor)
                    setOnTouchListener { _, event ->
                        if (event.action == MotionEvent.ACTION_DOWN) {
                            startReorderDragListener?.requestDrag(holder)
                        }
                        false
                    }
                }
            } else {
                dragHandleIcon.apply {
                    beGone()
                    setOnTouchListener(null)
                }
            }

            if (!activity.isDestroyed) {
                SimpleContactsHelper(root.context).loadContactImage(contact.photoUri, itemContactImage, contact.getNameToDisplay())
            }
        }
    }

    override fun onRowMoved(fromPosition: Int, toPosition: Int) {
        activity.config.isCustomOrderSelected = true

        if (fromPosition < toPosition) {
            for (i in fromPosition until toPosition) {
                Collections.swap(contacts, i, i + 1)
            }
        } else {
            for (i in fromPosition downTo toPosition + 1) {
                Collections.swap(contacts, i, i - 1)
            }
        }

        notifyItemMoved(fromPosition, toPosition)
    }

    override fun onRowSelected(myViewHolder: ViewHolder?) {}

    override fun onRowClear(myViewHolder: ViewHolder?) {
        onDragEndListener?.invoke()
    }

    override fun zoomIn() {
        val layoutManager = recyclerView.layoutManager
        if (layoutManager is GridLayoutManager) {
            val currentSpanCount = layoutManager.spanCount
            val newSpanCount = (currentSpanCount - 1).coerceIn(1, CONTACTS_GRID_MAX_COLUMNS_COUNT)
            layoutManager.spanCount = newSpanCount
            recyclerView.requestLayout()
            onSpanCountListener(newSpanCount)
        }
    }

    override fun zoomOut() {
        val layoutManager = recyclerView.layoutManager
        if (layoutManager is GridLayoutManager) {
            val currentSpanCount = layoutManager.spanCount
            val newSpanCount = (currentSpanCount + 1).coerceIn(1, CONTACTS_GRID_MAX_COLUMNS_COUNT)
            layoutManager.spanCount = newSpanCount
            recyclerView.requestLayout()
            onSpanCountListener(newSpanCount)
        }
    }

    private sealed interface Binding {
        companion object {

            fun getByItemViewType(viewType: Int): Binding {
                return when (viewType) {
                    VIEW_TYPE_GRID -> ItemContactGrid
                    else -> ItemContact
                }
            }
        }

        fun inflate(layoutInflater: LayoutInflater, viewGroup: ViewGroup, attachToRoot: Boolean): ItemViewBinding

        fun bind(view: View): ItemViewBinding

        data object ItemContactGrid : Binding {
            override fun inflate(layoutInflater: LayoutInflater, viewGroup: ViewGroup, attachToRoot: Boolean): ItemViewBinding {
                return ItemContactGridBindingAdapter(ItemContactWithoutNumberGridBinding.inflate(layoutInflater, viewGroup, attachToRoot))
            }

            override fun bind(view: View): ItemViewBinding {
                return ItemContactGridBindingAdapter(ItemContactWithoutNumberGridBinding.bind(view))
            }
        }

        data object ItemContact : Binding {
            override fun inflate(layoutInflater: LayoutInflater, viewGroup: ViewGroup, attachToRoot: Boolean): ItemViewBinding {
                return ItemContactBindingAdapter(ItemContactWithoutNumberBinding.inflate(layoutInflater, viewGroup, attachToRoot))
            }

            override fun bind(view: View): ItemViewBinding {
                return ItemContactBindingAdapter(ItemContactWithoutNumberBinding.bind(view))
            }
        }
    }

    private interface ItemViewBinding : ViewBinding {
        val itemContactName: TextView
        val itemContactImage: ImageView
        val itemContactFrame: ConstraintLayout
        val dragHandleIcon: ImageView
    }

    private class ItemContactGridBindingAdapter(val binding: ItemContactWithoutNumberGridBinding) : ItemViewBinding {
        override val itemContactName = binding.itemContactName
        override val itemContactImage = binding.itemContactImage
        override val itemContactFrame = binding.itemContactFrame
        override val dragHandleIcon = binding.dragHandleIcon

        override fun getRoot(): View = binding.root
    }

    private class ItemContactBindingAdapter(val binding: ItemContactWithoutNumberBinding) : ItemViewBinding {
        override val itemContactName = binding.itemContactName
        override val itemContactImage = binding.itemContactImage
        override val itemContactFrame = binding.itemContactFrame
        override val dragHandleIcon = binding.dragHandleIcon

        override fun getRoot(): View = binding.root
    }
}
