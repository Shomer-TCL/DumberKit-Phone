package com.shomer.phone.dialogs

import android.content.Context
import android.content.DialogInterface
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import org.fossify.commons.extensions.*
import org.fossify.commons.models.contacts.Contact
import org.fossify.commons.views.MySearchMenu
import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.adapters.ContactsAdapter
import com.shomer.phone.databinding.DialogSelectContactBinding
import com.shomer.phone.extensions.setupWithContacts
import com.shomer.phone.helpers.ContactPickerQuery
import com.shomer.phone.helpers.HomeShortcutPress
import com.shomer.phone.helpers.OpeningDigitKey
import com.shomer.phone.helpers.SoftKeys
import com.shomer.phone.helpers.applyDpadFocusHighlight
import com.shomer.phone.helpers.applyOwnedKeypadWindow
import com.shomer.phone.helpers.cancelDpadFocusRetry
import com.shomer.phone.helpers.focusItem
import com.shomer.phone.helpers.focusedAdapterPosition

class SelectContactDialog(
    val activity: SimpleActivity,
    val contacts: List<Contact>,
    private val onDismiss: () -> Unit = {},
    val callback: (selectedContact: Contact) -> Unit
) {
    private val binding by activity.viewBinding(DialogSelectContactBinding::inflate)

    private var dialog: AlertDialog? = null
    private enum class KeyAction { ENTER_RESULTS, ENTER_SEARCH, CHOOSE_CONTACT, BACK }
    private data class KeyTarget(val action: KeyAction, val origin: View, val revision: Long, val position: Int = -1)
    private val focusKey = HomeShortcutPress<KeyTarget>()
    private var focusRevision = 0L
    private val windowFocus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
        if (!focused) invalidateFocus()
    }
    private val searchInput get() = binding.contactSearchView.binding.topToolbarSearch
    private val searchIcon get() = binding.root.findViewById<ImageView>(R.id.top_toolbar_search_icon)

    init {
        binding.apply {
            letterFastscroller.textColor = activity.getProperTextColor().getColorStateList()
            letterFastscrollerThumb.setupWithFastScroller(letterFastscroller)
            letterFastscrollerThumb.textColor = activity.getProperPrimaryColor().getContrastColor()
            letterFastscrollerThumb.thumbColor = activity.getProperPrimaryColor().getColorStateList()

            setupLetterFastScroller(contacts)
            configureSearchView()

            selectContactList.adapter = ContactsAdapter(activity, contacts.toMutableList(), selectContactList, allowLongClick = false, itemClick = {
                val contact = it as Contact
                val adapter = selectContactList.adapter as? ContactsAdapter
                if (!selectContactList.hasPendingAdapterUpdates() && adapter?.contacts?.any { current -> current === contact } == true) {
                    chooseContact(contact)
                }
            })
            checkPlaceholderVisibility(contacts)
        }

        activity.getAlertDialogBuilder()
            .setNegativeButton(R.string.cancel, null)
            .setOnKeyListener { _, _, event -> handleFocusKeys(event) }
            .apply {
                activity.setupDialogStuff(binding.root, this, R.string.choose_contact) { alertDialog ->
                    dialog = alertDialog
                    alertDialog.applyOwnedKeypadWindow(activity)
                    val observer = alertDialog.window?.decorView?.viewTreeObserver
                    observer?.addOnWindowFocusChangeListener(windowFocus)
                    alertDialog.setOnDismissListener {
                        if (observer?.isAlive == true) observer.removeOnWindowFocusChangeListener(windowFocus)
                        invalidateFocus()
                        onDismiss()
                    }
                    val revision = focusRevision
                    binding.root.post {
                        if (revision == focusRevision && alertDialog.isShowing &&
                            !binding.contactSearchView.isSearchOpen && !searchIcon.isFocused) {
                            restoreClosedSearchFocus()
                        }
                    }
                    alertDialog.onBackPressedDispatcher.addCallback(alertDialog) {
                        if (binding.contactSearchView.isSearchOpen) {
                            binding.contactSearchView.closeSearch()
                        } else {
                            isEnabled = false
                            alertDialog.onBackPressedDispatcher.onBackPressed()
                        }
                    }
                }
            }
    }

    private fun setupLetterFastScroller(contacts: List<Contact>) {
        binding.letterFastscroller.setupWithContacts(binding.selectContactList, contacts)
    }

    private fun configureSearchView() = with(binding.contactSearchView) {
        updateHintText(context.getString(R.string.search_contacts))
        binding.topToolbarSearch.imeOptions = EditorInfo.IME_ACTION_DONE
        binding.topToolbarSearch.setOnEditorActionListener { _, actionId, event ->
            if (event != null) {
                handleFocusKeys(event)
            } else if (actionId == EditorInfo.IME_ACTION_DONE && isSearchOpen) {
                moveToFirstResult()
                true
            } else {
                false
            }
        }

        toggleHideOnScroll(true)
        setupMenu()
        searchIcon.isFocusable = true
        searchIcon.applyDpadFocusHighlight()
        setSearchViewListeners()
        updateSearchViewUi()
    }

    private fun MySearchMenu.updateSearchViewUi() {
        requireToolbar().beInvisible()
        updateColors()
        setBackgroundColor(Color.TRANSPARENT)
        binding.searchBarContainer.setBackgroundColor(Color.TRANSPARENT)
    }

    private fun MySearchMenu.setSearchViewListeners() {
        onSearchOpenListener = {
            invalidateFocus()
            updateSearchViewLeftIcon(R.drawable.ic_cross_vector)
        }
        onSearchClosedListener = {
            invalidateFocus()
            binding.topToolbarSearch.clearFocus()
            activity.hideKeyboard(binding.topToolbarSearch)
            updateSearchViewLeftIcon(R.drawable.ic_search_vector)
            filterContactListBySearchQuery("")
            val revision = focusRevision
            this@SelectContactDialog.binding.root.post {
                if (focusRevision == revision && dialog?.isShowing == true && !isSearchOpen) {
                    restoreClosedSearchFocus()
                }
            }
        }

        onSearchTextChangedListener = { text ->
            filterContactListBySearchQuery(text)
        }
    }

    private fun invalidateFocus() {
        focusRevision++
        binding.root.cancelDpadFocusRetry()
    }

    private fun targetFor(keyCode: Int): KeyTarget? {
        val window = dialog?.window ?: return null
        if (SoftKeys.isLeft(keyCode)) return KeyTarget(KeyAction.BACK, window.decorView, focusRevision)
        val origin = window.currentFocus ?: return null
        val list = binding.selectContactList
        val position = list.focusedAdapterPosition()
        val confirm = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        val down = keyCode == KeyEvent.KEYCODE_DPAD_DOWN
        return when {
            origin === searchInput && (confirm || down) ->
                KeyTarget(KeyAction.ENTER_RESULTS, origin, focusRevision)
            origin === searchIcon && down && (list.adapter?.itemCount ?: 0) > 0 ->
                KeyTarget(KeyAction.ENTER_RESULTS, origin, focusRevision)
            position == 0 && keyCode == KeyEvent.KEYCODE_DPAD_UP && !list.hasPendingAdapterUpdates() ->
                KeyTarget(KeyAction.ENTER_SEARCH, origin, focusRevision, position)
            confirm && position >= 0 && !list.hasPendingAdapterUpdates() ->
                KeyTarget(KeyAction.CHOOSE_CONTACT, origin, focusRevision, position)
            else -> null
        }
    }

    private fun handleFocusKeys(event: KeyEvent): Boolean {
        val key = OpeningDigitKey.from(event)
        val active = dialog?.window?.decorView?.hasWindowFocus() == true
        if (event.action == KeyEvent.ACTION_UP && focusKey.owns(key)) {
            val target = targetFor(event.keyCode)
            if (target != null && focusKey.release(key, event.eventTime, SystemClock.uptimeMillis(),
                    target, active, event.isCanceled)) {
                when (target.action) {
                    KeyAction.ENTER_RESULTS -> moveToFirstResult()
                    KeyAction.ENTER_SEARCH -> if (binding.contactSearchView.isSearchOpen) {
                        searchInput.requestFocus()
                    } else focusClosedSearch()
                    KeyAction.CHOOSE_CONTACT -> (binding.selectContactList.adapter as? ContactsAdapter)
                        ?.contacts?.getOrNull(target.position)?.let(::chooseContact)
                    KeyAction.BACK -> dialog?.onBackPressedDispatcher?.onBackPressed()
                }
            } else focusKey.reset()
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            focusKey.reset()
            invalidateFocus()
            targetFor(event.keyCode)?.let {
                focusKey.arm(key, event.eventTime, it, active, event.isCanceled)
                return true
            }
        } else if (focusKey.owns(key)) {
            return true
        }

        // Left is owned by this picker so an orphan release cannot reach the generic softkey handler.
        if (SoftKeys.isLeft(event.keyCode)) return true

        // A rebind can temporarily remove the adapter position while the old row still has focus.
        // Do not let framework fall back to that row's recycled click listener.
        val confirm = event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        val list = binding.selectContactList
        return confirm && dialog?.window?.currentFocus?.let { list.findContainingItemView(it) } != null
    }

    private fun chooseContact(contact: Contact) {
        if (dialog?.isShowing != true || activity.isFinishing || activity.isDestroyed) return
        callback(contact)
        dialog?.dismiss()
    }

    private fun moveToFirstResult() {
        // Empty results leave the editor focused so the next keypad digit can refine the search.
        val list = binding.selectContactList
        if ((list.adapter?.itemCount ?: 0) == 0) return
        val keyboard = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        keyboard?.hideSoftInputFromWindow(searchInput.windowToken, 0)
        list.focusItem(0, waitForLayout = list.isLayoutRequested)
    }

    private fun restoreClosedSearchFocus() {
        val list = binding.selectContactList
        if (!list.focusItem(0, waitForLayout = list.isLayoutRequested)) focusClosedSearch()
    }

    private fun focusClosedSearch() {
        if (!searchIcon.isShown || !searchIcon.requestFocusFromTouch()) {
            dialog?.getButton(DialogInterface.BUTTON_NEGATIVE)?.requestFocusFromTouch()
        }
    }

    private fun updateSearchViewLeftIcon(iconResId: Int) = with(binding.root.findViewById<ImageView>(R.id.top_toolbar_search_icon)) {
        post {
            setImageResource(iconResId)
        }
    }

    private fun filterContactListBySearchQuery(query: String) {
        invalidateFocus()
        val adapter = binding.selectContactList.adapter as? ContactsAdapter
        val search = ContactPickerQuery(query)
        val contactsToShow = if (query.isBlank()) contacts else contacts.filter { contact ->
            search.matches(contact.getNameToDisplay(), contact.nickname, contact.phoneNumbers.asSequence().map { it.value })
        }
        checkPlaceholderVisibility(contactsToShow)

        if (adapter?.contacts != contactsToShow) {
            adapter?.updateItems(contactsToShow)
            setupLetterFastScroller(contactsToShow)

            if (contactsToShow.isNotEmpty()) binding.selectContactList.scrollToPosition(0)
        }
    }

    private fun checkPlaceholderVisibility(contacts: List<Contact>) = with(binding) {
        contactsEmptyPlaceholder.beVisibleIf(contacts.isEmpty())

        contactsEmptyPlaceholder.setText(
            if (contactSearchView.isSearchOpen) R.string.no_items_found else R.string.no_contacts_found
        )

        letterFastscroller.beVisibleIf(contactsEmptyPlaceholder.isGone())
        letterFastscrollerThumb.beVisibleIf(contactsEmptyPlaceholder.isGone())
    }
}
