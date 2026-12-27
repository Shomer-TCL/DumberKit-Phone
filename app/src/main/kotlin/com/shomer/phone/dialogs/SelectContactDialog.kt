package com.shomer.phone.dialogs

import android.content.Context
import android.os.SystemClock
import android.text.TextUtils
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentDialog
import androidx.activity.addCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.RecyclerView
import com.shomer.phone.theme.shomerLook
import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.databinding.DialogSelectContactBinding
import com.shomer.phone.databinding.ItemPickContactBinding
import com.shomer.phone.helpers.ContactPickerEntry
import com.shomer.phone.helpers.ContactPickerQuery
import com.shomer.phone.helpers.HomeShortcutPress
import com.shomer.phone.helpers.OpeningDigitKey
import com.shomer.phone.helpers.SoftKeys
import com.shomer.phone.helpers.applyDpadFocusHighlight
import com.shomer.phone.helpers.applyOwnedKeypadWindow
import com.shomer.phone.helpers.focusItem
import com.shomer.phone.helpers.focusedAdapterPosition
import com.shomer.phone.helpers.isDpadDarkTheme
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.models.contacts.Contact

/**
 * Picks one contact with the keys alone, on the whole screen. The first row is focused at once; the number keys search
 * without opening a keyboard (they spell names and find numbers), Up from the first row opens the search field for
 * letters, OK or the left softkey picks, the right softkey leaves. Back clears a search first.
 */
class SelectContactDialog(
    val activity: SimpleActivity,
    contacts: List<Contact>,
    private val onDismiss: () -> Unit = {},
    val callback: (selectedContact: Contact) -> Unit
) {
    private enum class KeyAction { CHOOSE, FIRST_RESULT, CANCEL }

    /** What a pressed key will do on its release, if nothing has moved since. */
    private data class KeyTarget(val action: KeyAction, val origin: View?, val contact: Contact?)

    private class Row(val contact: Contact, val name: String, val number: String, val entry: ContactPickerEntry)

    private val binding = DialogSelectContactBinding.inflate(activity.layoutInflater)
    private val list get() = binding.selectContactList
    private val field get() = binding.contactSearchField
    private val adapter = PickerAdapter()
    private val releaseKey = HomeShortcutPress<KeyTarget>()
    private val textColor = activity.getProperTextColor()
    private val dialog = ComponentDialog(activity, R.style.AppTheme)

    private val allRows = contacts.map { contact ->
        val name = contact.getNameToDisplay()
        val numbers = contact.phoneNumbers.map { it.value }
        Row(contact, name, numbers.firstOrNull().orEmpty().takeIf { it != name }.orEmpty(),
            ContactPickerEntry(name, contact.nickname, numbers))
    }

    init {
        setupViews()
        setupWindow()
        filter("")
        dialog.show()
        list.post { if (dialog.isShowing) focusFirstRow() }
    }

    private fun setupViews() = binding.apply {
        val background = activity.getProperBackgroundColor()
        root.setBackgroundColor(background)
        contactsEmptyPlaceholder.setTextColor(textColor)
        contactsEmptyPlaceholder.applyDpadFocusHighlight()
        contactSearchField.apply {
            setTextColor(textColor)
            setHintTextColor(activity.shomerLook().let { if (it.shomer) it.hint else textColor and 0x00FFFFFF or HINT_ALPHA })
            compoundDrawablesRelative[0]?.mutate()?.setTint(textColor)
            applyDpadFocusHighlight()
            setOnClickListener { openSearch() }
            doAfterTextChanged { filter(it.toString()) }
            setOnEditorActionListener { _, actionId, event ->
                // A key event comes through the dialog's own key handling.
                if (event == null && actionId == EditorInfo.IME_ACTION_DONE) focusFirstResult()
                true
            }
        }
        selectContactList.itemAnimator = null
        selectContactList.adapter = adapter
        SoftKeys.setLabels(selectContactSoftkeys.root, R.string.port_softkey_select, R.string.port_softkey_cancel)
    }

    private fun setupWindow() = dialog.apply {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setContentView(binding.root)
        window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            @Suppress("DEPRECATION")
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            WindowCompat.setDecorFitsSystemWindows(this, false)
            @Suppress("DEPRECATION")
            statusBarColor = activity.getProperBackgroundColor()
            WindowInsetsControllerCompat(this, decorView).isAppearanceLightStatusBars = !activity.isDpadDarkTheme()
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
            // The keyboard has the two keys to itself while it is open.
            binding.selectContactSoftkeys.root.isVisible = !insets.isVisible(WindowInsetsCompat.Type.ime())
            WindowInsetsCompat.CONSUMED
        }
        applyOwnedKeypadWindow(activity)
        setOnKeyListener { _, _, event -> handleKey(event) }
        setOnDismissListener { onDismiss() }
        onBackPressedDispatcher.addCallback(this) {
            if (field.text.isNotEmpty() || field.isFocused) {
                leaveSearch()
                field.setText("")
                focusFirstRow()
            } else {
                dialog.dismiss()
            }
        }
    }

    // ---- keys ----

    private fun handleKey(event: KeyEvent): Boolean {
        val key = OpeningDigitKey.from(event)
        val active = dialog.window?.decorView?.hasWindowFocus() == true
        if (event.action == KeyEvent.ACTION_UP && releaseKey.owns(key)) {
            val target = targetFor(event.keyCode)
            if (target != null && releaseKey.release(key, event.eventTime, SystemClock.uptimeMillis(),
                    target, active, event.isCanceled)) act(target)
            else releaseKey.reset()
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            releaseKey.reset()
            targetFor(event.keyCode)?.let {
                releaseKey.arm(key, event.eventTime, it, active, event.isCanceled)
                return true
            }
        }
        // The rest of an owned press, and a release whose press went to the window before this one.
        if (SoftKeys.isLeft(event.keyCode) || SoftKeys.isRight(event.keyCode) ||
            event.keyCode == KeyEvent.KEYCODE_MENU) return true
        return if (field.isFocused) handleFieldKey(event) else handleListKey(event)
    }

    private fun targetFor(keyCode: Int): KeyTarget? {
        val origin = dialog.window?.currentFocus
        val pick = isConfirm(keyCode) || SoftKeys.isLeft(keyCode) || keyCode == KeyEvent.KEYCODE_MENU
        return when {
            SoftKeys.isRight(keyCode) -> KeyTarget(KeyAction.CANCEL, null, null)
            !pick -> null
            origin === field -> KeyTarget(KeyAction.FIRST_RESULT, origin, null)
            else -> KeyTarget(KeyAction.CHOOSE, origin, adapter.rows.getOrNull(list.focusedAdapterPosition())?.contact)
        }
    }

    private fun act(target: KeyTarget) {
        when (target.action) {
            KeyAction.CANCEL -> dialog.dismiss()
            KeyAction.FIRST_RESULT -> focusFirstResult()
            KeyAction.CHOOSE -> target.contact?.let(::choose) ?: focusFirstRow()
        }
    }

    private fun handleFieldKey(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_DPAD_DOWN) return event.keyCode == KeyEvent.KEYCODE_DPAD_UP
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) focusFirstResult()
        return true
    }

    private fun handleListKey(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val first = down && event.repeatCount == 0
        return when (event.keyCode) {
            // Holding Up stops at the first row; the next press opens the search.
            KeyEvent.KEYCODE_DPAD_UP -> (list.focusedAdapterPosition() <= 0).also { if (it && first) openSearch() }
            // Past the last row there is nothing to go to.
            KeyEvent.KEYCODE_DPAD_DOWN -> list.focusedAdapterPosition().let {
                if (it < 0 && first) focusFirstRow()
                it < 0 || it == adapter.itemCount - 1
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> true
            KeyEvent.KEYCODE_DEL -> true.also { if (down) search(field.text.toString().dropLast(1)) }
            else -> {
                val typed = event.unicodeChar.takeIf { it > 0 }?.toChar()?.takeIf(Char::isLetterOrDigit)
                    ?: return isConfirm(event.keyCode)
                if (first) {
                    // Digits spell on the keypad; they can't continue letters typed in the search field.
                    val before = field.text.toString()
                    search(if (typed.isDigit() == before.all(Char::isDigit)) before + typed
                        else if (typed.isDigit()) typed.toString() else before.filterNot(Char::isDigit) + typed)
                }
                true
            }
        }
    }

    private fun isConfirm(keyCode: Int) = keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
        keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

    private fun choose(contact: Contact) {
        if (!dialog.isShowing || activity.isFinishing || activity.isDestroyed) return
        // The caller must know the contact before it hears that the picker is gone.
        callback(contact)
        dialog.dismiss()
    }

    // ---- search ----

    /** From the list: the text changes and the focus stays on the list, on the best match. */
    private fun search(text: String) {
        if (text == field.text.toString()) return
        field.setText(text)
        focusFirstRow()
    }

    private fun filter(text: String) {
        val query = ContactPickerQuery(text)
        adapter.rows = allRows.mapNotNull { row -> query.rank(row.entry)?.let { it to row } }
            .sortedBy { it.first }.map { it.second }
        list.scrollToPosition(0)
        binding.contactsEmptyPlaceholder.apply {
            setText(if (text.isBlank()) R.string.no_contacts_found else R.string.no_items_found)
            isVisible = adapter.rows.isEmpty()
        }
        list.isVisible = adapter.rows.isNotEmpty()
    }

    private fun openSearch() {
        field.isFocusableInTouchMode = true
        field.requestFocus()
        field.setSelection(field.text.length)
        field.post {
            if (field.isFocused) keyboard()?.showSoftInput(field, 0)
        }
    }

    private fun leaveSearch() {
        keyboard()?.hideSoftInputFromWindow(field.windowToken, 0)
        field.isFocusable = false
    }

    private fun keyboard() = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager

    /** From the search field. With nothing found it stays there, so the search can be changed. */
    private fun focusFirstResult() {
        if (adapter.rows.isEmpty()) return
        leaveSearch()
        focusFirstRow()
    }

    private fun focusFirstRow() {
        if (adapter.rows.isEmpty()) binding.contactsEmptyPlaceholder.requestFocusFromTouch()
        else list.focusItem(0, waitForLayout = true)
    }

    private inner class PickerAdapter : RecyclerView.Adapter<PickerRow>() {
        var rows: List<Row> = emptyList()
            set(value) {
                if (field == value) return
                field = value
                @Suppress("NotifyDataSetChanged")
                notifyDataSetChanged()
            }

        override fun getItemCount() = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            PickerRow(ItemPickContactBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: PickerRow, position: Int) = holder.show(rows[position])
    }

    private inner class PickerRow(private val item: ItemPickContactBinding) : RecyclerView.ViewHolder(item.root) {
        init {
            item.root.applyDpadFocusHighlight()
            item.root.setOnClickListener { adapter.rows.getOrNull(bindingAdapterPosition)?.contact?.let(::choose) }
            // A long name slides by while its row has the focus.
            item.root.setOnFocusChangeListener { _, focused -> item.pickContactName.slide(focused) }
        }

        fun show(row: Row) = item.run {
            pickContactName.setTextColor(textColor)
            pickContactNumber.setTextColor(textColor)
            pickContactName.text = row.name
            pickContactName.slide(root.isFocused)
            pickContactNumber.text = row.number
            pickContactNumber.isVisible = row.number.isNotEmpty()
        }

        private fun android.widget.TextView.slide(on: Boolean) {
            ellipsize = if (on) TextUtils.TruncateAt.MARQUEE else TextUtils.TruncateAt.END
            isSelected = on
        }
    }

    private companion object {
        const val HINT_ALPHA = 0x99000000.toInt()
    }
}
