package com.shomer.phone.fragments

import android.content.Context
import android.util.AttributeSet
import com.google.gson.Gson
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
import org.fossify.commons.helpers.Converters
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.MyContactsContentProvider
import org.fossify.commons.helpers.PERMISSION_READ_CONTACTS
import org.fossify.commons.helpers.SMT_PRIVATE
import org.fossify.commons.helpers.VIEW_TYPE_GRID
import org.fossify.commons.models.contacts.Contact
import org.fossify.commons.views.MyGridLayoutManager
import org.fossify.commons.views.MyLinearLayoutManager
import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.adapters.ContactsAdapter
import com.shomer.phone.databinding.FragmentFavoritesBinding
import com.shomer.phone.databinding.FragmentLettersLayoutBinding
import com.shomer.phone.extensions.config
import com.shomer.phone.extensions.handleGenericContactClick
import com.shomer.phone.extensions.setupWithContacts
import com.shomer.phone.extensions.startContactDetailsIntent
import com.shomer.phone.interfaces.RefreshItemsListener
import com.shomer.phone.helpers.PhoneContactsIndex
import com.shomer.phone.helpers.phoneScreenCopy
import com.shomer.phone.extensions.readShomerPrivateContacts
import java.util.IdentityHashMap

class FavoritesFragment(context: Context, attributeSet: AttributeSet) : MyViewPagerFragment<MyViewPagerFragment.LettersInnerBinding>(context, attributeSet),
    RefreshItemsListener {
    private lateinit var binding: FragmentLettersLayoutBinding
    private var allContacts = ArrayList<Contact>()
    private var projection: PhoneContactsIndex.Snapshot? = null
    private var companionRows = IdentityHashMap<Contact, Boolean>()
    private fun allows(contact: Contact) = PhoneContactsIndex.isCurrent(context, projection) && companionRows.containsKey(contact)

    private var loadGeneration = 0L
    private var query = ""

    override fun onFinishInflate() {
        super.onFinishInflate()
        binding = FragmentLettersLayoutBinding.bind(FragmentFavoritesBinding.bind(this).favoritesFragment)
        innerBinding = LettersInnerBinding(binding)
    }

    override fun setupFragment() {
        val placeholderResId = if (context.hasPermission(PERMISSION_READ_CONTACTS)) {
            R.string.no_contacts_found
        } else {
            R.string.could_not_access_contacts
        }

        binding.fragmentPlaceholder.text = context.getString(placeholderResId)
        binding.fragmentPlaceholder2.apply {
            text = context.getString(R.string.request_access)
            setOnClickListener {
                activity?.handlePermission(PERMISSION_READ_CONTACTS) { granted ->
                    if (granted) refreshItems()
                }
            }
        }
    }

    override fun setupColors(textColor: Int, primaryColor: Int, properPrimaryColor: Int) {
        binding.apply {
            fragmentPlaceholder.setTextColor(textColor)
            (fragmentList.adapter as? MyRecyclerViewAdapter)?.updateTextColor(textColor)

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
        val request = ++loadGeneration
        if (invalidate) { projection = null; companionRows.clear(); allContacts = arrayListOf(); renderQuery() }
        if (!context.hasPermission(PERMISSION_READ_CONTACTS)) {
            allContacts.clear()
            renderQuery()
            callback?.invoke()
            return
        }
        val ignored = context.baseConfig.ignoredContactSources.toSet()
        val customOrder = owner.config.favoritesContactsOrder.takeIf { owner.config.isCustomOrderSelected }
        val consume: (PhoneContactsIndex.Snapshot?) -> Unit = { snapshot ->
            ensureBackgroundThread {
                val flags = IdentityHashMap<Contact, Boolean>()
                val public = snapshot?.list.orEmpty().filter { !it.privateProvider && it.contact.starred == 1 }
                    .map { it.contact.phoneScreenCopy().also { row -> flags[row] = false } }
                val privateFavorites = if (snapshot != null && SMT_PRIVATE !in ignored)
                    context.readShomerPrivateContacts(favoritesOnly = true).contacts.filter { privateRow ->
                        snapshot.privateRows.any { it.rawId == privateRow.rawId && it.contactId == privateRow.contactId &&
                            it.phoneNumbers == privateRow.phoneNumbers && it.getNameToDisplay() == privateRow.getNameToDisplay() }
                    }.map { it.phoneScreenCopy().also { row -> flags[row] = true } } else emptyList()
                val favorites = (public + privateFavorites)
                    .distinctBy { listOf(it.rawId, it.contactId, it.source, flags[it]) }
                val ordered = if (customOrder != null) sortByCustomOrder(favorites, customOrder) else ArrayList(favorites)
                owner.runOnUiThread {
                    if (request != loadGeneration || activity !== owner || !isAttachedToWindow ||
                        owner.isFinishing || owner.isDestroyed || ignored != context.baseConfig.ignoredContactSources.toSet() ||
                        (snapshot != null && !PhoneContactsIndex.isCurrent(context, snapshot))) return@runOnUiThread
                    projection = snapshot
                    companionRows = flags
                    allContacts = if (context.hasPermission(PERMISSION_READ_CONTACTS)) ordered else arrayListOf()
                    renderQuery()
                    callback?.invoke()
                }
            }
        }
        if (supplied) consume(suppliedSnapshot) else PhoneContactsIndex.load(context, this, consume)
    }

    override fun onDetachedFromWindow() {
        ++loadGeneration
        super.onDetachedFromWindow()
    }

    private fun gotContacts(contacts: ArrayList<Contact>) {
        setupLetterFastScroller(contacts)
        val permitted = context.hasPermission(PERMISSION_READ_CONTACTS)
        binding.apply {
            fragmentPlaceholder.setText(when {
                !permitted -> R.string.could_not_access_contacts
                query.isNotBlank() -> R.string.no_items_found
                else -> R.string.no_contacts_found
            })
            fragmentPlaceholder.beVisibleIf(contacts.isEmpty())
            fragmentPlaceholder2.beVisibleIf(!permitted)
            fragmentList.beVisibleIf(contacts.isNotEmpty())
        }
        if (contacts.isNotEmpty()) updateListAdapter(contacts) else {
            (binding.fragmentList.adapter as? ContactsAdapter)?.updateItems(contacts)
        }
    }

    private fun updateListAdapter(rows: ArrayList<Contact>) {
        val viewType = context.config.viewType
        setViewType(viewType)

        val currAdapter = binding.fragmentList.adapter as ContactsAdapter?
        if (currAdapter == null) {
            ContactsAdapter(
                activity = activity as SimpleActivity,
                contacts = rows,
                recyclerView = binding.fragmentList,
                refreshItemsListener = this,
                viewType = viewType,
                showDeleteButton = false,
                enableDrag = true,
                itemClick = {
                    (it as Contact).let { contact -> if (allows(contact)) activity?.handleGenericContactClick(contact, companionRows[contact] == true) { allows(contact) } }
                },
                profileIconClick = {
                    (it as Contact).let { contact -> if (allows(contact)) activity?.startContactDetailsIntent(contact, companionRows[contact] == true) { allows(contact) } }
                }, privateProviderFor = { companionRows[it] == true }, contactAllowed = ::allows).apply {
                binding.fragmentList.adapter = this

                onDragEndListener = {
                    val adapter = binding.fragmentList.adapter
                    if (adapter is ContactsAdapter) {
                        val items = adapter.contacts
                        saveCustomOrderToPrefs(items)
                        setupLetterFastScroller(items)
                    }
                }

                onSpanCountListener = { newSpanCount ->
                    context.config.contactsGridColumnCount = newSpanCount
                }
            }

            if (context.areSystemAnimationsEnabled) {
                binding.fragmentList.scheduleLayoutAnimation()
            }
        } else {
            currAdapter.viewType = viewType
            currAdapter.updateItems(rows, query, forceReplace = true)
        }
    }

    fun columnCountChanged() {
        (binding.fragmentList.layoutManager as? MyGridLayoutManager)?.spanCount = context!!.config.contactsGridColumnCount
        binding.fragmentList.adapter?.apply {
            notifyItemRangeChanged(0, allContacts.size)
        }
    }

    private fun sortByCustomOrder(favorites: List<Contact>, favoritesOrder: String): ArrayList<Contact> {

        if (favoritesOrder.isEmpty()) {
            return ArrayList(favorites)
        }

        val orderList = Converters().jsonToStringList(favoritesOrder)
        val map = orderList.withIndex().associate { it.value to it.index }
        val sorted = favorites.sortedBy { map[it.contactId.toString()] ?: Int.MAX_VALUE }

        return ArrayList(sorted)
    }

    private fun saveCustomOrderToPrefs(items: List<Contact>) {
        activity?.apply {
            val orderIds = items.map { it.contactId }
            val orderGsonString = Gson().toJson(orderIds)
            config.favoritesContactsOrder = orderGsonString
            allContacts = ArrayList(items)
        }
    }

    private fun setupLetterFastScroller(contacts: List<Contact>) {
        binding.letterFastscroller.setupWithContacts(binding.fragmentList, contacts)
    }

    override fun onSearchClosed() {
        query = ""
        renderQuery()
    }

    override fun onSearchQueryChanged(text: String) {
        query = text.trim().replace("""\s+""".toRegex(), " ")
        renderQuery()
    }

    private fun renderQuery() {
        val permitted = context.hasPermission(PERMISSION_READ_CONTACTS)
        val rows = when {
            !permitted -> arrayListOf()
            query.isBlank() -> ArrayList(allContacts)
            else -> allContacts.filter {
                it.getNameToDisplay().contains(query, true) ||
                    it.nickname.contains(query, true) || it.doesContainPhoneNumber(query)
            }.sortedByDescending { it.getNameToDisplay().startsWith(query, true) }.toCollection(ArrayList())
        }
        gotContacts(rows)
    }

    private fun setViewType(viewType: Int) {
        val spanCount = context.config.contactsGridColumnCount

        // the same layout already: a new layout manager would rebuild the whole list, and the selected contact lost
        // the focus for a moment ("Ab" blinked, e.g. back from a call)
        val current = binding.fragmentList.layoutManager
        val unchanged = if (viewType == VIEW_TYPE_GRID) {
            current is MyGridLayoutManager && current.spanCount == spanCount
        } else {
            current is MyLinearLayoutManager
        }
        if (unchanged) {
            binding.letterFastscroller.beGone()
            return
        }

        val layoutManager = if (viewType == VIEW_TYPE_GRID) {
            binding.letterFastscroller.beGone()
            MyGridLayoutManager(context, spanCount)
        } else {
            // the touch-only letter index stays hidden
            binding.letterFastscroller.beGone()
            MyLinearLayoutManager(context)
        }
        binding.fragmentList.layoutManager = layoutManager
    }
}
