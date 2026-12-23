package com.shomer.phone.activities

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.lifecycleScope
import com.shomer.phone.dpad.isOk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.view.KeyEvent
import android.view.View
import com.shomer.phone.R
import com.shomer.phone.adapters.SpeedDialAdapter
import com.shomer.phone.databinding.ActivityManageSpeedDialBinding
import com.shomer.phone.dialogs.DpadRadioGroupDialog
import com.shomer.phone.dialogs.DpadTextInputDialog
import com.shomer.phone.dialogs.SelectContactDialog
import com.shomer.phone.extensions.config
import com.shomer.phone.extensions.openSettingsSafely
import com.shomer.phone.helpers.SpeedDialCodec
import com.shomer.phone.helpers.SpeedDialInteraction
import com.shomer.phone.helpers.SpeedDialSlotJump
import com.shomer.phone.helpers.MIN_SPEED_DIAL_CODE
import com.shomer.phone.helpers.MAX_SPEED_DIAL_CODE
import com.shomer.phone.helpers.SpeedDialInteraction.ContactsState
import com.shomer.phone.helpers.cancelDpadFocusRetry
import com.shomer.phone.helpers.focusItem
import com.shomer.phone.helpers.focusedAdapterPosition
import com.shomer.phone.interfaces.RemoveSpeedDialListener
import com.shomer.phone.models.SpeedDial
import com.shomer.phone.extensions.getShomerContactsCursor
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.getPhoneNumberTypeText
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.ContactsHelper
import org.fossify.commons.helpers.MyContactsContentProvider
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.commons.helpers.PERMISSION_READ_CONTACTS
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.PhoneNumber
import org.fossify.commons.models.RadioItem
import org.fossify.commons.models.contacts.Contact

class ManageSpeedDialActivity : SimpleActivity(), RemoveSpeedDialListener {
    private val binding by viewBinding(ActivityManageSpeedDialBinding::inflate)
    override val okClicksOnRelease = true

    private val interaction = SpeedDialInteraction()
    private var allContacts: List<Contact> = emptyList()
    private var contactsState = ContactsState.LOADING
    private var permissionRequestPending = false
    private var started = false
    private var speedDialValues = mutableListOf<SpeedDial>()
    private var storageNeedsReview = false
    private var writing = false
    private val slotJump = SpeedDialSlotJump()
    // a contact picked while the contacts were still loading opens once they are in
    private var pendingContactSlot: Int? = null
    // opened from a contact's "Set speed dial": OK on a slot saves this number there
    private var assigning: SpeedDial? = null

    override fun focusedActionIdentity(view: View?): Any? {
        val list = binding.speedDialList
        val row = view?.let { list.findContainingItemView(it) } ?: return null
        return speedDialValues.getOrNull(list.getChildAdapterPosition(row))?.copy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (!isOk(event.keyCode)) cancelOkGesture()
            interaction.leaveReturnSlot()
            binding.root.cancelDpadFocusRetry()
        }
        if (event.keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                slotJump.digit(event.keyCode - KeyEvent.KEYCODE_0, SystemClock.uptimeMillis())?.let { focusSlot(it) }
            }
            return true
        }
        val delta = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> -1
            KeyEvent.KEYCODE_DPAD_DOWN -> 1
            else -> 0
        }
        if (delta != 0 && event.action == KeyEvent.ACTION_DOWN) {
            val position = binding.speedDialList.focusedAdapterPosition()
            val next = position + delta
            if (position >= 0 && next in speedDialValues.indices && binding.speedDialList.focusItem(next)) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        setupEdgeToEdge(moveBottomSystem = listOf(binding.speedDialList))
        val stored = config.speedDialState()
        storageNeedsReview = stored.needsReview
        speedDialValues = stored.values
        binding.speedDialList.adapter = SpeedDialAdapter(this, speedDialValues, this, binding.speedDialList) {
            editSlot((it as SpeedDial).id)
        }
        updateTextColors(binding.manageSpeedDialHolder)
        // only this app's own screens may hand over a contact to save; Shomer Settings (the alias) opens the list
        val ownLaunch = intent.component?.className == ManageSpeedDialActivity::class.java.name
        assigning = if (ownLaunch) assignmentFrom(intent) else null
        if (savedInstanceState == null) {
            intent.getIntExtra(EXTRA_SLOT, 0).takeIf { it in MIN_SPEED_DIAL_CODE..MAX_SPEED_DIAL_CODE }?.let { slot ->
                binding.speedDialList.post {
                    focusSlot(slot) { if (assigning == null) editSlot(slot) }
                }
            }
        }
    }

    private fun assignmentFrom(intent: Intent): SpeedDial? {
        val number = SpeedDialCodec.number(intent.getStringExtra(EXTRA_ASSIGN_NUMBER)) ?: return null
        val type = intent.getIntExtra(EXTRA_ASSIGN_TYPE, -1).takeIf { it >= 0 }
        return SpeedDial(0, number, intent.getStringExtra(EXTRA_ASSIGN_NAME).orEmpty(), type,
            intent.getStringExtra(EXTRA_ASSIGN_LABEL)?.takeIf { type != null })
    }

    private fun focusSlot(slot: Int, onFinished: () -> Unit = {}) {
        val position = speedDialValues.indexOfFirst { it.id == slot }
        if (position < 0) return
        binding.speedDialList.focusItem(position, onFinished = onFinished)
    }

    override fun onStart() {
        super.onStart()
        started = true
        refreshContacts()
    }

    override fun onResume() {
        super.onResume()
        setupTopAppBar(binding.manageSpeedDialAppbar, NavigationIcon.Arrow)
    }

    override fun onStop() {
        started = false
        interaction.invalidateLoad()
        interaction.cancelEdit()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        // Window focus may briefly return between the contact and number dialogs.
        // Only their own callbacks can complete an edit.
        scheduleSlotFocusRestore()
    }

    private fun refreshContacts() {
        val request = interaction.beginLoad()
        allContacts = emptyList()
        if (!hasPermission(PERMISSION_READ_CONTACTS)) {
            showContactsState(ContactsState.PERMISSION_NEEDED)
            return
        }

        showContactsState(ContactsState.LOADING)
        try {
            ContactsHelper(this).getContacts(showOnlyContactsWithNumbers = true) { contacts ->
                ensureBackgroundThread {
                    val result = runCatching {
                        val privateCursor = getShomerContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
                        val privateContacts = MyContactsContentProvider.getContacts(this, privateCursor)
                        (contacts + privateContacts)
                            .filter { contact -> contact.phoneNumbers.any { SpeedDialCodec.number(it.value) != null } }
                            .sorted()
                    }.getOrNull()
                    publishContacts(request, result)
                }
            }
        } catch (_: RuntimeException) {
            publishContacts(request, null)
        }
    }

    private fun publishContacts(request: Long, contacts: List<Contact>?) {
        runOnUiThread {
            if (!started || isFinishing || isDestroyed || !interaction.isCurrentLoad(request)) return@runOnUiThread
            allContacts = contacts.orEmpty()
            showContactsState(SpeedDialInteraction.contactState(hasPermission(PERMISSION_READ_CONTACTS), contacts?.size))
            val pending = pendingContactSlot
            pendingContactSlot = null
            if (pending != null && contactsState == ContactsState.READY && hasWindowFocus() && !writing) {
                speedDialValues.firstOrNull { it.id == pending }?.let(::pickContact)
            }
        }
    }

    private fun showContactsState(state: ContactsState) {
        contactsState = state
        val status = binding.manageSpeedDialStatus
        val assignment = assigning
        if (assignment != null) {
            status.visibility = View.VISIBLE
            status.text = getString(R.string.speed_dial_choose_slot_for, assignment.displayName.ifBlank { assignment.number })
            return
        }
        val label = contactStateLabel(state) ?: if (storageNeedsReview) R.string.speed_dial_storage_review else null
        status.visibility = if (label == null) View.GONE else View.VISIBLE
        if (label != null) status.setText(label)
    }

    private fun contactStateLabel(state: ContactsState): Int? = when (state) {
        ContactsState.LOADING -> R.string.speed_dial_contacts_loading
        ContactsState.PERMISSION_NEEDED -> R.string.speed_dial_contacts_permission
        ContactsState.EMPTY -> R.string.speed_dial_contacts_empty
        ContactsState.UNAVAILABLE -> R.string.speed_dial_contacts_unavailable
        ContactsState.READY -> null
    }

    private fun editSlot(slotId: Int) {
        if (!started || writing || isFinishing || isDestroyed) return
        val slot = speedDialValues.firstOrNull { it.id == slotId } ?: return
        assigning?.let { assignment ->
            assignTo(slot, assignment)
            return
        }
        if (!slot.isValid()) {
            chooseSource(slot)
            return
        }
        interaction.rememberSlot(slotId)
        getAlertDialogBuilder()
            .setTitle(getString(R.string.speed_dial_slot_title, slotId))
            .setMessage(slot.managementSummary(this))
            .setPositiveButton(R.string.speed_dial_edit_number) { _, _ -> chooseSource(slot) }
            .setNeutralButton(R.string.speed_dial_clear_number) { _, _ -> clearSlots(listOf(slotId)) }
            .setNegativeButton(android.R.string.cancel, null)
            .show().getButton(android.content.DialogInterface.BUTTON_NEGATIVE).requestFocusFromTouch()
    }

    /** Opened from a contact: save its number on the chosen slot, asking first if the slot already has one. */
    private fun assignTo(slot: SpeedDial, assignment: SpeedDial) {
        val save = { writeSlots(listOf(assignment.copy(id = slot.id))) }
        if (!slot.isValid()) {
            save()
            return
        }
        interaction.rememberSlot(slot.id)
        getAlertDialogBuilder()
            .setTitle(getString(R.string.speed_dial_slot_title, slot.id))
            .setMessage(getString(R.string.speed_dial_replace_confirm, slot.managementSummary(this)))
            .setPositiveButton(R.string.speed_dial_replace) { _, _ -> save() }
            .setNegativeButton(android.R.string.cancel, null)
            .show().getButton(android.content.DialogInterface.BUTTON_NEGATIVE).requestFocusFromTouch()
    }

    /** Set a slot from a contact or from a number typed with the keypad. */
    private fun chooseSource(slot: SpeedDial) {
        interaction.rememberSlot(slot.id)
        val items = arrayListOf(
            RadioItem(SOURCE_CONTACT, getString(R.string.speed_dial_from_contact), SOURCE_CONTACT),
            RadioItem(SOURCE_NUMBER, getString(R.string.speed_dial_type_number), SOURCE_NUMBER)
        )
        DpadRadioGroupDialog(this, items, titleId = R.string.speed_dial_set_how,
            cancelCallback = { scheduleSlotFocusRestore() }) { choice ->
            if (!started || isFinishing || isDestroyed) return@DpadRadioGroupDialog
            if (choice == SOURCE_NUMBER) typeNumber(slot) else pickContact(slot)
        }
    }

    private fun typeNumber(slot: SpeedDial) {
        interaction.rememberSlot(slot.id)
        val current = slot.number.takeIf { slot.isValid() && slot.displayName.isBlank() }.orEmpty()
        DpadTextInputDialog(this, R.string.speed_dial_type_number, text = current, inputType = InputType.TYPE_CLASS_PHONE,
            onDiscard = { scheduleSlotFocusRestore() }) { typed ->
            if (!started || isFinishing || isDestroyed) return@DpadTextInputDialog
            val destination = SpeedDialCodec.number(typed)
            if (destination == null) {
                toast(R.string.speed_dial_number_invalid)
                scheduleSlotFocusRestore()
            } else {
                writeSlots(listOf(SpeedDial(slot.id, destination, "")))
            }
        }
    }

    private fun pickContact(slot: SpeedDial) {
        val slotId = slot.id
        if (!hasPermission(PERMISSION_READ_CONTACTS)) showContactsState(ContactsState.PERMISSION_NEEDED)
        val state = contactsState
        if (state != ContactsState.READY) {
            contactStateLabel(state)?.let { toast(it) }
            if (state == ContactsState.LOADING) {
                interaction.rememberSlot(slotId)
                pendingContactSlot = slotId
            }
            if (state == ContactsState.PERMISSION_NEEDED && !permissionRequestPending) {
                interaction.rememberSlot(slotId)
                permissionRequestPending = true
                handlePermission(PERMISSION_READ_CONTACTS) { granted ->
                    permissionRequestPending = false
                    if (started && !isFinishing && !isDestroyed) {
                        refreshContacts()
                        if (!granted) getAlertDialogBuilder()
                            .setMessage(R.string.speed_dial_contacts_permission)
                            .setPositiveButton(R.string.speed_dial_open_app_settings) { _, _ ->
                                openSettingsSafely {
                                    startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", packageName, null)))
                                }
                            }.setNegativeButton(android.R.string.cancel, null).show()
                    }
                }
            } else if (state == ContactsState.UNAVAILABLE) {
                refreshContacts()
            }
            return
        }

        val edit = interaction.beginEdit(slotId)
        SelectContactDialog(this, allContacts, onDismiss = { finishPicker(edit) }) { contact ->
            val numbers = contact.phoneNumbers.filter { SpeedDialCodec.number(it.value) != null }
            when {
                numbers.isEmpty() -> if (finishPicker(edit)) toast(R.string.speed_dial_contacts_empty)
                numbers.size == 1 -> assignNumber(edit, contact, numbers.single())
                else -> {
                    val choice = interaction.chooseNumber(edit) ?: return@SelectContactDialog
                    if (!started || isFinishing || isDestroyed) return@SelectContactDialog
                    val items = numbers.mapIndexedTo(ArrayList()) { index, number ->
                        RadioItem(index, "${number.value} (${getPhoneNumberTypeText(number.type, number.label)})", number)
                    }
                    val checked = numbers.indexOfFirst { SpeedDialCodec.number(it.value) == slot.number }
                    DpadRadioGroupDialog(this, items, checkedItemId = checked,
                        cancelCallback = { finishPicker(choice) }) { selection ->
                        assignNumber(choice, contact, selection as PhoneNumber)
                    }
                }
            }
        }
    }

    private fun assignNumber(edit: SpeedDialInteraction.Edit, contact: Contact, number: PhoneNumber) {
        if (!started || isFinishing || isDestroyed || !interaction.complete(edit)) return
        val destination = SpeedDialCodec.number(number.value)
        if (destination == null) {
            toast(R.string.speed_dial_contacts_empty)
            scheduleSlotFocusRestore()
            return
        }
        writeSlots(listOf(SpeedDial(edit.slotId, destination, contact.getNameToDisplay(), number.type, number.label)))
    }

    private fun finishPicker(edit: SpeedDialInteraction.Edit): Boolean {
        if (!interaction.complete(edit)) return false
        scheduleSlotFocusRestore()
        return true
    }

    private fun scheduleSlotFocusRestore() {
        binding.speedDialList.post { restoreSlotFocus() }
    }

    private fun restoreSlotFocus() {
        if (!hasWindowFocus() || !started || isFinishing || isDestroyed) return
        val position = interaction.takeReturnPosition(speedDialValues.map { it.id }, ready = !writing) ?: return
        val list = binding.speedDialList
        list.focusItem(position, waitForLayout = list.isLayoutRequested || list.hasPendingAdapterUpdates())
    }

    override fun removeSpeedDial(ids: ArrayList<Int>) { clearSlots(ids) }

    private fun clearSlots(ids: List<Int>) {
        if (ids.isEmpty() || writing) return
        val label = ids.joinToString(", ")
        val dialog = getAlertDialogBuilder().setMessage(getString(R.string.speed_dial_clear_confirm, label))
            .setPositiveButton(R.string.speed_dial_clear_number) { _, _ ->
                ids.firstOrNull()?.let(interaction::rememberSlot)
                writeSlots(ids.distinct().map { SpeedDial(it, "", "") })
            }.setNegativeButton(android.R.string.cancel, null).show()
        dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).requestFocusFromTouch()
    }

    private fun writeSlots(changes: List<SpeedDial>) {
        if (writing) return
        changes.firstOrNull()?.id?.let(interaction::rememberSlot)
        writing = true
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { config.updateSpeedDialSlots(changes) }.getOrDefault(false) }
            writing = false
            if (!saved) {
                toast(R.string.speed_dial_store_failed)
                scheduleSlotFocusRestore()
                return@launch
            }
            val stored = config.speedDialState()
            storageNeedsReview = stored.needsReview
            for (id in changes.map { it.id }) {
                val position = speedDialValues.indexOfFirst { it.id == id }
                if (position >= 0) {
                    speedDialValues[position] = stored.values[position]
                    binding.speedDialList.adapter?.notifyItemChanged(position)
                }
            }
            showContactsState(contactsState)
            if (assigning != null) {
                val slot = changes.first().id
                toast(getString(R.string.speed_dial_saved_on, slot))
                finish()
                return@launch
            }
            scheduleSlotFocusRestore()
        }
    }

    companion object {
        private const val EXTRA_SLOT = "com.shomer.phone.extra.SPEED_DIAL_SLOT"
        private const val EXTRA_ASSIGN_NUMBER = "com.shomer.phone.extra.SPEED_DIAL_NUMBER"
        private const val EXTRA_ASSIGN_NAME = "com.shomer.phone.extra.SPEED_DIAL_NAME"
        private const val EXTRA_ASSIGN_TYPE = "com.shomer.phone.extra.SPEED_DIAL_TYPE"
        private const val EXTRA_ASSIGN_LABEL = "com.shomer.phone.extra.SPEED_DIAL_LABEL"
        private const val SOURCE_CONTACT = 0
        private const val SOURCE_NUMBER = 1

        /** The speed dial list, on [slot], with its "set it" choices open (an empty slot held in the dial pad). */
        fun getSlotIntent(context: Context, slot: Int): Intent =
            Intent(context, ManageSpeedDialActivity::class.java).putExtra(EXTRA_SLOT, slot)

        /** The speed dial list in "choose a slot" mode: OK on a slot saves this contact number there. */
        fun getAssignIntent(context: Context, number: String, name: String, type: Int?, label: String?): Intent =
            Intent(context, ManageSpeedDialActivity::class.java)
                .putExtra(EXTRA_ASSIGN_NUMBER, number)
                .putExtra(EXTRA_ASSIGN_NAME, name)
                .putExtra(EXTRA_ASSIGN_TYPE, type ?: -1)
                .putExtra(EXTRA_ASSIGN_LABEL, label)
    }
}
