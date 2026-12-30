package com.shomer.phone.fragments

import android.content.Context
import android.util.AttributeSet
import org.fossify.commons.adapters.MyRecyclerViewAdapter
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
import com.shomer.phone.helpers.PhoneContactsIndex
import com.shomer.phone.helpers.phoneScreenCopy
import java.util.IdentityHashMap

class ContactsFragment(context: Context, attributeSet: AttributeSet) : MyViewPagerFragment<MyViewPagerFragment.LettersInnerBinding>(context, attributeSet),
    RefreshItemsListener {
    private lateinit var binding: FragmentLettersLayoutBinding
    private var allContacts = ArrayList<Contact>()
    private var companionRows = IdentityHashMap<Contact, Boolean>()
    private var projection: PhoneContactsIndex.Snapshot? = null
    private fun allows(contact: Contact) = PhoneContactsIndex.isCurrent(context, projection) && companionRows.containsKey(contact)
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

    override fun refreshItems(invalidate: Boolean, callback: (() -> Unit)?) =
        refreshProjection(invalidate, callback, false, null)

    internal fun adoptProjection(snapshot: PhoneContactsIndex.Snapshot?) =
        refreshProjection(true, null, true, snapshot)

    private fun refreshProjection(invalidate: Boolean, callback: (() -> Unit)?,
        supplied: Boolean, suppliedSnapshot: PhoneContactsIndex.Snapshot?) {
        val owner = activity ?: return
        val token = ++refreshGeneration
        val hidden = context.baseConfig.ignoredContactSources.toSet()
        if (invalidate) {
            allContacts = arrayListOf()
            companionRows.clear()
            projection = null
            searchGeneration++
            if (::binding.isInitialized) gotContacts(arrayListOf())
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
        val consume: (PhoneContactsIndex.Snapshot?) -> Unit = consume@ { snapshot ->
            if (snapshot != null && snapshot === projection && PhoneContactsIndex.isCurrent(context, snapshot) &&
                requestBelongs(token, owner, hidden)) {
                callback?.invoke()
                return@consume
            }
            // Adapters and editor helpers may mutate a Contact. Never let a UI row
            // mutate the shared dial/search/caller projection.
            ensureBackgroundThread {
                val flags = IdentityHashMap<Contact, Boolean>()
                val copies = snapshot?.list?.map { entry ->
                    entry.contact.phoneScreenCopy().also { flags[it] = entry.privateProvider }
                }
                owner.runOnUiThread {
                    if (requestBelongs(token, owner, hidden) &&
                        (snapshot == null || PhoneContactsIndex.isCurrent(context, snapshot))) {
                        companionRows = flags
                        projection = snapshot
                        deliver(copies, context.hasPermission(PERMISSION_READ_CONTACTS))
                    }
                }
            }
        }
        if (supplied) consume(suppliedSnapshot) else PhoneContactsIndex.load(context, this, consume)
    }

    private fun requestBelongs(token: Long, owner: SimpleActivity, hidden: Set<String>) =
        token == refreshGeneration && activity === owner && !owner.isFinishing && !owner.isDestroyed &&
            isAttachedToWindow && hidden == context.baseConfig.ignoredContactSources.toSet()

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

    private fun gotContacts(contacts: ArrayList<Contact>, highlight: String = "") {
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
                    highlightText = highlight,
                    recyclerView = binding.fragmentList,
                    refreshItemsListener = this,
                    itemClick = {
                        (it as Contact).let { contact -> if (allows(contact)) activity?.handleGenericContactClick(contact, companionRows[contact] == true) { allows(contact) } }
                    },
                    profileIconClick = {
                        (it as Contact).let { contact -> if (allows(contact)) activity?.startContactDetailsIntent(contact, companionRows[contact] == true) { allows(contact) } }
                    },
                    privateProviderFor = { companionRows[it] == true },
                    contactAllowed = ::allows
                ).apply {
                    binding.fragmentList.adapter = this
                }

            } else {
                (binding.fragmentList.adapter as ContactsAdapter).updateItems(contacts, highlight, forceReplace = true)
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
                gotContacts(results, fixed)
            }
        }
    }

    private fun requestReadContactsPermission() {
        activity?.handlePermission(PERMISSION_READ_CONTACTS) { refreshItems(invalidate = true) }
    }
}
