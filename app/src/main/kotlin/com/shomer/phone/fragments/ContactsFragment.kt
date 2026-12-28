package com.shomer.phone.fragments

import android.content.Context
import android.util.AttributeSet
import org.fossify.commons.adapters.MyRecyclerViewAdapter
import org.fossify.commons.extensions.areSystemAnimationsEnabled
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.getColorStateList
import org.fossify.commons.extensions.getContrastColor
import com.shomer.phone.extensions.getShomerContactsCursor
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.normalizeString
import org.fossify.commons.extensions.underlineText
import org.fossify.commons.helpers.MyContactsContentProvider
import org.fossify.commons.helpers.PERMISSION_READ_CONTACTS
import org.fossify.commons.helpers.SMT_PRIVATE
import org.fossify.commons.helpers.getProperText
import org.fossify.commons.helpers.ensureBackgroundThread
import com.shomer.phone.helpers.CallHistoryPolicy
import org.fossify.commons.models.contacts.Contact
import com.shomer.phone.R
import com.shomer.phone.activities.MainActivity
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.adapters.ContactsAdapter
import com.shomer.phone.databinding.FragmentContactsBinding
import com.shomer.phone.databinding.FragmentLettersLayoutBinding
import com.shomer.phone.extensions.handleGenericContactClick
import com.shomer.phone.extensions.launchCreateNewContactIntent
import com.shomer.phone.extensions.setupWithContacts
import com.shomer.phone.extensions.startContactDetailsIntent
import com.shomer.phone.interfaces.RefreshItemsListener
import com.shomer.phone.helpers.getVisibleContacts

class ContactsFragment(context: Context, attributeSet: AttributeSet) : MyViewPagerFragment<MyViewPagerFragment.LettersInnerBinding>(context, attributeSet),
    RefreshItemsListener {
    private lateinit var binding: FragmentLettersLayoutBinding
    private var allContacts = ArrayList<Contact>()
    private var searchQuery: String? = null
    private var refreshGeneration = 0L
    private var searchGeneration = 0L
    private var unavailable = false

    override fun onFinishInflate() {
        super.onFinishInflate()
        binding = FragmentLettersLayoutBinding.bind(FragmentContactsBinding.bind(this).contactsFragment)
        innerBinding = LettersInnerBinding(binding)
    }

    override fun setupFragment() {
        val placeholderResId = if (context.hasPermission(PERMISSION_READ_CONTACTS)) {
            R.string.no_contacts_found
        } else {
            R.string.could_not_access_contacts
        }

        binding.fragmentPlaceholder.text = context.getString(placeholderResId)

        val placeholderActionResId = if (context.hasPermission(PERMISSION_READ_CONTACTS)) {
            R.string.create_new_contact
        } else {
            R.string.request_access
        }

        binding.fragmentPlaceholder2.apply {
            text = context.getString(placeholderActionResId)
            underlineText()
            setOnClickListener {
                if (context.hasPermission(PERMISSION_READ_CONTACTS)) {
                    activity?.launchCreateNewContactIntent()
                } else {
                    requestReadContactsPermission()
                }
            }
        }
    }

    override fun setupColors(textColor: Int, primaryColor: Int, properPrimaryColor: Int) {
        binding.apply {
            (fragmentList.adapter as? MyRecyclerViewAdapter)?.updateTextColor(textColor)
            fragmentPlaceholder.setTextColor(textColor)
            fragmentPlaceholder2.setTextColor(properPrimaryColor)

            letterFastscroller.textColor = textColor.getColorStateList()
            letterFastscroller.pressedTextColor = properPrimaryColor
            letterFastscrollerThumb.setupWithFastScroller(letterFastscroller)
            letterFastscrollerThumb.textColor = properPrimaryColor.getContrastColor()
            letterFastscrollerThumb.thumbColor = properPrimaryColor.getColorStateList()
        }
    }

    override fun refreshItems(invalidate: Boolean, callback: (() -> Unit)?) {
        val owner = activity ?: return
        val token = ++refreshGeneration
        val hidden = context.baseConfig.ignoredContactSources.toSet()
        if (invalidate) {
            allContacts = arrayListOf()
            searchGeneration++
        }
        fun deliver(rows: List<Contact>?, permission: Boolean) {
            owner.runOnUiThread {
                if (token != refreshGeneration || activity !== owner || owner.isFinishing ||
                    owner.isDestroyed || !isAttachedToWindow || hidden != context.baseConfig.ignoredContactSources.toSet()) {
                    return@runOnUiThread
                }
                val allowed = permission && context.hasPermission(PERMISSION_READ_CONTACTS)
                unavailable = allowed && rows == null
                allContacts = if (allowed) ArrayList(rows.orEmpty()) else arrayListOf()
                updatePermissionPresentation()
                if (searchQuery == null) gotContacts(allContacts) else runSearch()
                callback?.invoke()
            }
        }
        if (!context.hasPermission(PERMISSION_READ_CONTACTS)) {
            deliver(emptyList(), false)
            return
        }
        ensureBackgroundThread {
            try {
                context.getVisibleContacts(onlyWithNumbers = true) { contacts ->
                    // getVisibleContacts delivers on Main, despite the outer worker. Keep
                    // private-provider I/O, mapping and sorting off the UI thread too.
                    ensureBackgroundThread {
                        val snapshot = runCatching {
                            val private = if (SMT_PRIVATE in hidden) emptyList() else {
                                val cursor = context.getShomerContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
                                try { MyContactsContentProvider.getContacts(context, cursor) }
                                finally { runCatching { cursor?.close() } }
                            }
                            (contacts + private).sorted()
                        }.getOrNull()
                        deliver(snapshot, true)
                    }
                }
            } catch (_: Exception) {
                deliver(null, true)
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (::binding.isInitialized && activity != null) refreshItems()
    }

    override fun onDetachedFromWindow() {
        refreshGeneration++
        searchGeneration++
        super.onDetachedFromWindow()
    }

    private fun updatePermissionPresentation() {
        val allowed = context.hasPermission(PERMISSION_READ_CONTACTS)
        binding.fragmentPlaceholder.setText(when {
            !allowed -> R.string.could_not_access_contacts
            unavailable -> R.string.phone_contacts_read_failed
            searchQuery != null -> R.string.phone_history_no_matches
            else -> R.string.no_contacts_found
        })
        binding.fragmentPlaceholder2.setText(if (allowed) R.string.create_new_contact else R.string.request_access)
    }

    private fun gotContacts(contacts: ArrayList<Contact>) {
        setupLetterFastScroller(contacts)
        if (contacts.isEmpty()) {
            binding.apply {
                fragmentPlaceholder.beVisible()
                fragmentPlaceholder2.beVisible()
                fragmentList.beGone()
                (fragmentList.adapter as? ContactsAdapter)?.updateItems(emptyList())
            }
        } else {
            binding.apply {
                fragmentPlaceholder.beGone()
                fragmentPlaceholder2.beGone()
                fragmentList.beVisible()
            }

            if (binding.fragmentList.adapter == null) {
                ContactsAdapter(
                    activity = activity as SimpleActivity,
                    contacts = contacts,
                    recyclerView = binding.fragmentList,
                    refreshItemsListener = this,
                    itemClick = {
                        activity?.handleGenericContactClick(it as Contact)
                    },
                    profileIconClick = {
                        activity?.startContactDetailsIntent(it as Contact)
                    }
                ).apply {
                    binding.fragmentList.adapter = this
                }

                if (context.areSystemAnimationsEnabled) {
                    binding.fragmentList.scheduleLayoutAnimation()
                }
            } else {
                (binding.fragmentList.adapter as ContactsAdapter).updateItems(contacts)
            }
        }
    }

    private fun setupLetterFastScroller(contacts: ArrayList<Contact>) {
        binding.letterFastscroller.setupWithContacts(binding.fragmentList, contacts)
    }

    override fun onSearchClosed() {
        searchQuery = null
        searchGeneration++
        updatePermissionPresentation()
        gotContacts(allContacts)
    }

    override fun onSearchQueryChanged(text: String) {
        searchQuery = text
        runSearch()
    }

    private fun runSearch() {
        val owner = activity ?: return
        val fixed = searchQuery.orEmpty().trim().replace("\\s+".toRegex(), " ")
        val contacts = allContacts.toList()
        val token = ++searchGeneration
        val hidden = context.baseConfig.ignoredContactSources.toSet()
        ensureBackgroundThread {
            val shouldNormalize = fixed.normalizeString() == fixed
            val digits = CallHistoryPolicy.digitsForSearch(fixed)
            val filtered = contacts.filter { contact ->
                getProperText(contact.getNameToDisplay(), shouldNormalize).contains(fixed, true) ||
                    getProperText(contact.nickname, shouldNormalize).contains(fixed, true) ||
                    (digits != null && contact.phoneNumbers.any { number ->
                        CallHistoryPolicy.digitsForSearch(number.value)?.contains(digits) == true
                    }) ||
                    contact.emails.any { it.value.contains(fixed, true) } ||
                    contact.addresses.any { getProperText(it.value, shouldNormalize).contains(fixed, true) } ||
                    contact.IMs.any { it.value.contains(fixed, true) } ||
                    getProperText(contact.notes, shouldNormalize).contains(fixed, true) ||
                    getProperText(contact.organization.company, shouldNormalize).contains(fixed, true) ||
                    getProperText(contact.organization.jobPosition, shouldNormalize).contains(fixed, true) ||
                    contact.websites.any { it.contains(fixed, true) }
            }.sortedBy { !getProperText(it.getNameToDisplay(), shouldNormalize).startsWith(fixed, true) }
            owner.runOnUiThread {
                if (searchGeneration != token || activity !== owner || !isAttachedToWindow ||
                    owner.isFinishing || owner.isDestroyed || hidden != context.baseConfig.ignoredContactSources.toSet()) {
                    return@runOnUiThread
                }
                updatePermissionPresentation()
                val results = if (context.hasPermission(PERMISSION_READ_CONTACTS)) ArrayList(filtered) else arrayListOf()
                gotContacts(results)
                (binding.fragmentList.adapter as? ContactsAdapter)?.updateItems(results, fixed)
            }
        }
    }

    private fun requestReadContactsPermission() {
        activity?.handlePermission(PERMISSION_READ_CONTACTS) { refreshItems(invalidate = true) }
    }
}
