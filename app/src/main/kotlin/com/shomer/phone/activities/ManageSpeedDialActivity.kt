package com.shomer.phone.activities

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import com.google.gson.Gson
import com.shomer.phone.R
import com.shomer.phone.adapters.SpeedDialAdapter
import com.shomer.phone.databinding.ActivityManageSpeedDialBinding
import com.shomer.phone.dialogs.DpadRadioGroupDialog
import com.shomer.phone.dialogs.SelectContactDialog
import com.shomer.phone.dpad.pageStep
import com.shomer.phone.extensions.config
import com.shomer.phone.helpers.SpeedDialInteraction
import com.shomer.phone.helpers.SpeedDialInteraction.ContactsState
import com.shomer.phone.helpers.cancelDpadFocusRetry
import com.shomer.phone.helpers.focusItem
import com.shomer.phone.helpers.focusedAdapterPosition
import com.shomer.phone.interfaces.RemoveSpeedDialListener
import com.shomer.phone.models.SpeedDial
import org.fossify.commons.extensions.getMyContactsCursor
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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            interaction.leaveReturnSlot()
            binding.root.cancelDpadFocusRetry()
        }
        if (binding.manageSpeedDialScrollview.pageStep(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        setupEdgeToEdge(moveBottomSystem = listOf(binding.manageSpeedDialScrollview))
        setupMaterialScrollListener(binding.manageSpeedDialScrollview, binding.manageSpeedDialAppbar)
        speedDialValues = config.getSpeedDialValues()
        binding.speedDialList.adapter = SpeedDialAdapter(this, speedDialValues, this, binding.speedDialList) {
            editSlot((it as SpeedDial).id)
        }
        updateTextColors(binding.manageSpeedDialScrollview)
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
        // Contact dialogs can open the number chooser before dismissing. Wait until the
        // Activity itself really has focus again, including when the user presses Back.
        binding.speedDialList.post {
            if (hasWindowFocus() && started && !isFinishing && !isDestroyed) {
                interaction.cancelEdit()
                restoreSlotFocus()
            }
        }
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
                        val privateCursor = getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
                        val privateContacts = MyContactsContentProvider.getContacts(this, privateCursor)
                        (contacts + privateContacts)
                            .filter { contact -> contact.phoneNumbers.any { it.value.isNotBlank() } }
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
        }
    }

    private fun showContactsState(state: ContactsState) {
        contactsState = state
        val label = contactStateLabel(state)
        binding.manageSpeedDialStatus.visibility = if (label == null) View.GONE else View.VISIBLE
        if (label != null) binding.manageSpeedDialStatus.setText(label)
    }

    private fun contactStateLabel(state: ContactsState): Int? = when (state) {
        ContactsState.LOADING -> R.string.speed_dial_contacts_loading
        ContactsState.PERMISSION_NEEDED -> R.string.speed_dial_contacts_permission
        ContactsState.EMPTY -> R.string.speed_dial_contacts_empty
        ContactsState.UNAVAILABLE -> R.string.speed_dial_contacts_unavailable
        ContactsState.READY -> null
    }

    private fun editSlot(slotId: Int) {
        if (!started || isFinishing || isDestroyed) return
        val slot = speedDialValues.firstOrNull { it.id == slotId } ?: return
        if (!hasPermission(PERMISSION_READ_CONTACTS)) showContactsState(ContactsState.PERMISSION_NEEDED)
        val state = contactsState
        if (state != ContactsState.READY) {
            contactStateLabel(state)?.let { toast(it) }
            if (state == ContactsState.PERMISSION_NEEDED && !permissionRequestPending) {
                interaction.rememberSlot(slotId)
                permissionRequestPending = true
                handlePermission(PERMISSION_READ_CONTACTS) { _ ->
                    permissionRequestPending = false
                    if (started && !isFinishing && !isDestroyed) refreshContacts()
                }
            } else if (state == ContactsState.UNAVAILABLE) {
                refreshContacts()
            }
            return
        }

        val edit = interaction.beginEdit(slotId)
        SelectContactDialog(this, allContacts) { contact ->
            val numbers = contact.phoneNumbers.filter { it.value.isNotBlank() }
            when {
                numbers.isEmpty() -> if (interaction.complete(edit)) toast(R.string.speed_dial_contacts_empty)
                numbers.size == 1 -> assignNumber(edit, contact, numbers.single())
                else -> {
                    val choice = interaction.chooseNumber(edit) ?: return@SelectContactDialog
                    if (!started || isFinishing || isDestroyed) return@SelectContactDialog
                    val items = numbers.mapIndexedTo(ArrayList()) { index, number ->
                        RadioItem(index, "${number.value} (${getPhoneNumberTypeText(number.type, number.label)})", number)
                    }
                    val checked = numbers.indexOfFirst { it.value == slot.number }
                    DpadRadioGroupDialog(this, items, checkedItemId = checked,
                        cancelCallback = { interaction.complete(choice) }) { selection ->
                        assignNumber(choice, contact, selection as PhoneNumber)
                    }
                }
            }
        }
    }

    private fun assignNumber(edit: SpeedDialInteraction.Edit, contact: Contact, number: PhoneNumber) {
        if (!started || isFinishing || isDestroyed || !interaction.complete(edit)) return
        val position = speedDialValues.indexOfFirst { it.id == edit.slotId }
        if (position < 0) return
        speedDialValues[position].apply {
            displayName = contact.getNameToDisplay()
            this.number = number.value
            type = number.type
            label = number.label
        }
        config.speedDial = Gson().toJson(speedDialValues)
        binding.speedDialList.adapter?.notifyItemChanged(position)
        if (hasWindowFocus()) restoreSlotFocus()
    }

    private fun restoreSlotFocus() {
        val position = interaction.takeReturnPosition(speedDialValues.map { it.id }) ?: return
        binding.speedDialList.focusItem(position)
    }

    override fun removeSpeedDial(ids: ArrayList<Int>) {
        val selected = speedDialValues.getOrNull(binding.speedDialList.focusedAdapterPosition())?.id ?: ids.firstOrNull()
        selected?.let(interaction::rememberSlot)
        ids.forEach { id ->
            val position = speedDialValues.indexOfFirst { it.id == id }
            if (position >= 0) {
                speedDialValues[position].apply {
                    displayName = ""
                    number = ""
                    type = null
                    label = null
                }
                binding.speedDialList.adapter?.notifyItemChanged(position)
            }
        }
        config.speedDial = Gson().toJson(speedDialValues)
        if (hasWindowFocus()) restoreSlotFocus()
    }
}
