package com.shomer.phone.dialogs

import android.content.Context
import android.content.DialogInterface
import android.graphics.Color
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
import com.shomer.phone.helpers.applyDpadFocusHighlight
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
    private var focusKey: Pair<Int, Long>? = null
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
                callback(it as Contact)
                dialog?.dismiss()
            })
            checkPlaceholderVisibility(contacts)
        }

        activity.getAlertDialogBuilder()
            .setNegativeButton(R.string.cancel, null)
            .setOnKeyListener { _, _, event -> handleFocusKeys(event) }
            .apply {
                activity.setupDialogStuff(binding.root, this, R.string.choose_contact) { alertDialog ->
                    dialog = alertDialog
                    alertDialog.setOnDismissListener { onDismiss() }
                    binding.root.post {
                        if (alertDialog.isShowing && !binding.contactSearchView.isSearchOpen && !searchIcon.isFocused) {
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
            updateSearchViewLeftIcon(R.drawable.ic_cross_vector)
        }
        onSearchClosedListener = {
            this@SelectContactDialog.binding.root.cancelDpadFocusRetry()
            binding.topToolbarSearch.clearFocus()
            activity.hideKeyboard(binding.topToolbarSearch)
            updateSearchViewLeftIcon(R.drawable.ic_search_vector)
            this@SelectContactDialog.binding.root.post {
                if (dialog?.isShowing == true && !isSearchOpen) {
                    filterContactListBySearchQuery("")
                    restoreClosedSearchFocus()
                }
            }
        }

        onSearchTextChangedListener = { text ->
            filterContactListBySearchQuery(text)
        }
    }

    private fun handleFocusKeys(event: KeyEvent): Boolean {
        val press = event.keyCode to event.downTime
        if (event.action == KeyEvent.ACTION_UP && focusKey == press) {
            focusKey = null
            if (!event.isCanceled) {
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    if (binding.contactSearchView.isSearchOpen) searchInput.requestFocus() else focusClosedSearch()
                } else {
                    moveToFirstResult()
                }
            }
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (focusKey == press) return true
        if (event.repeatCount != 0) return false

        val key = event.keyCode
        val confirmOrDown = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER ||
            key == KeyEvent.KEYCODE_NUMPAD_ENTER || key == KeyEvent.KEYCODE_DPAD_DOWN
        val fromInput = searchInput.isFocused && confirmOrDown
        val fromIcon = searchIcon.isFocused && key == KeyEvent.KEYCODE_DPAD_DOWN &&
            (binding.selectContactList.adapter?.itemCount ?: 0) > 0
        val fromFirstRow = key == KeyEvent.KEYCODE_DPAD_UP && binding.selectContactList.focusedAdapterPosition() == 0
        if (!fromInput && !fromIcon && !fromFirstRow) return false
        focusKey = press
        return true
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
        val adapter = binding.selectContactList.adapter as? ContactsAdapter
        var contactsToShow = contacts
        if (query.isNotEmpty()) {
            contactsToShow = contacts.filter { it.name.contains(query, true) }
        }
        checkPlaceholderVisibility(contactsToShow)

        if (adapter?.contacts != contactsToShow) {
            adapter?.updateItems(contactsToShow)
            setupLetterFastScroller(contactsToShow)

            binding.selectContactList.apply {
                post {
                    scrollToPosition(0)
                }
            }
        }
    }

    private fun checkPlaceholderVisibility(contacts: List<Contact>) = with(binding) {
        contactsEmptyPlaceholder.beVisibleIf(contacts.isEmpty())

        if (contactSearchView.isSearchOpen) {
            contactsEmptyPlaceholder.text = activity.getString(R.string.no_items_found)
        }

        letterFastscroller.beVisibleIf(contactsEmptyPlaceholder.isGone())
        letterFastscrollerThumb.beVisibleIf(contactsEmptyPlaceholder.isGone())
    }
}
