package com.shomer.phone.activities


import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.telecom.Call
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager.widget.ViewPager
import com.shomer.phone.helpers.MessageKeyTarget
import com.shomer.phone.theme.ShomerRecolored
import com.shomer.phone.helpers.PhoneContactsIndex
import com.shomer.phone.helpers.RecentsCache
import me.grantland.widget.AutofitHelper
import org.fossify.commons.dialogs.ChangeViewTypeDialog
import org.fossify.commons.dialogs.ConfirmationDialog
import com.shomer.phone.dialogs.CallArchiveDialog
import com.shomer.phone.dialogs.BlockedNumbersDialog
import com.shomer.phone.dialogs.RecordingsDialog
import com.shomer.phone.dialogs.VoicemailDialog
import com.shomer.phone.dialogs.CallStatsDialog
import com.shomer.phone.dialogs.CallBackListDialog
import com.shomer.phone.dialogs.DpadRadioGroupDialog
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.*
import org.fossify.commons.models.RadioItem
import org.fossify.commons.models.contacts.Contact
import com.shomer.phone.BuildConfig
import com.shomer.phone.helpers.PhoneTaskScreens
import com.shomer.phone.R
import com.shomer.phone.theme.shomerLook
import com.shomer.phone.adapters.ContactsAdapter
import com.shomer.phone.adapters.RecentCallsAdapter
import com.shomer.phone.adapters.ViewPagerAdapter
import com.shomer.phone.databinding.ActivityMainBinding
import com.shomer.phone.dialogs.ChangeSortingDialog
import com.shomer.phone.dialogs.chooseContactNumber
import com.shomer.phone.dpad.isOk
import com.shomer.phone.dialogs.DpadLetterDialog
import com.shomer.phone.dialogs.FilterContactSourcesDialog
import com.shomer.phone.extensions.config
import com.shomer.phone.extensions.isOwnDefaultDialer
import com.shomer.phone.extensions.launchCreateNewContactIntent
import com.shomer.phone.extensions.startCallWithConfirmationCheck
import com.shomer.phone.fragments.ContactsFragment
import com.shomer.phone.fragments.FavoritesFragment
import com.shomer.phone.fragments.MyViewPagerFragment
import com.shomer.phone.fragments.RecentsFragment
import com.shomer.phone.helpers.showStatusBar
import com.shomer.phone.helpers.CALL_FILTER_ALL
import com.shomer.phone.helpers.CALL_FILTER_MISSED
import com.shomer.phone.helpers.AppForeground
import com.shomer.phone.helpers.CallManager
import com.shomer.phone.helpers.CallerNames
import com.shomer.phone.helpers.CallManagerListener
import com.shomer.phone.helpers.DialpadOpeningHandoff
import com.shomer.phone.helpers.OpeningDigitKey
import com.shomer.phone.helpers.SoftKeys
import com.shomer.phone.helpers.EXTRA_OPEN_CALL_HISTORY
import com.shomer.phone.helpers.EXTRA_SHOW_MISSED_CALLS
import com.shomer.phone.helpers.HistoryViewer
import com.shomer.phone.helpers.FlipWatcher
import com.shomer.phone.helpers.RecentsHelper
import com.shomer.phone.helpers.ClearHistoryFeedback
import com.shomer.phone.helpers.applyDpadFocusHighlight
import com.shomer.phone.helpers.dpadPopupMenu
import com.shomer.phone.helpers.focusItem
import com.shomer.phone.helpers.BackRowRecovery
import com.shomer.phone.helpers.HomeShortcutPress
import com.shomer.phone.helpers.FocusedRowShortcut
import com.shomer.phone.helpers.PageFocusHandoff
import com.shomer.phone.helpers.cancelDpadFocusRetry
import com.shomer.phone.helpers.LetterJumpAlphabet
import com.shomer.phone.helpers.focusedAdapterPosition
import com.shomer.phone.helpers.visibleTabs
import com.shomer.phone.models.AudioRoute
import com.shomer.phone.models.Events
import com.shomer.phone.models.RecentCall
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import java.util.Locale

/**
 * Keypad-first call history. Contacts and Favorites are opened from the menu;
 * a digit opens the Dialpad and holds remain tied to the original key press.
 */
class MainActivity : SimpleActivity(), ShomerRecolored, MessageKeyTarget {
    override fun onShomerLookChanged() {
        // the lists may have been filled in again while this screen was still half in the old look (back from a call)
        appliedListColors = null
        updateScreenColors()
    }

    private val binding by viewBinding(ActivityMainBinding::inflate)
    override val okClicksOnRelease = true

    private var storedShowTabs = 0
    private var storedFontSize = 0
    private var storedStartNameWithSurname = false
    private var focusListOnStart = true
    private var isFirstResume = true
    private var appliedListColors: Pair<Int, Int>? = null
    private var allowLeavingList = false
    private val backRowRecovery = BackRowRecovery()
    private val homeShortcutPress = HomeShortcutPress<HomeShortcutTarget>()
    private var callersSnapshot: PhoneContactsIndex.Snapshot? = null
    internal val cachedCallers: CallerNames? get() = callersSnapshot
        ?.takeIf { PhoneContactsIndex.isCurrent(this, it) }?.callers
    internal fun isCurrentCaller(contact: Contact): Boolean = cachedCallers?.let { callers ->
        contact.phoneNumbers.any { callers.contact(it.value) === contact }
    } == true
    internal fun isCompanionCaller(contact: Contact): Boolean =
        callersSnapshot?.takeIf { PhoneContactsIndex.isCurrent(this, it) }?.privateRows?.any { it === contact } == true
    private var lastContactsEpoch = -1L
    private var lastHistorySource = -1L
    private val contactsChanged: (PhoneContactsIndex.Change) -> Unit = { change ->
        lastContactsEpoch = PhoneContactsIndex.prepare(this)
        lastHistorySource = PhoneContactsIndex.sourceRevision()
        callersSnapshot = (change as? PhoneContactsIndex.Change.ProjectionReplaced)?.snapshot
        if (!isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            when (change) {
                PhoneContactsIndex.Change.SourceInvalidated -> {
                    getContactsFragment()?.refreshItems(invalidate = true)
                    getFavoritesFragment()?.refreshItems(invalidate = true)
                    getRecentsFragment()?.refreshItems(invalidate = true)
                    cacheContacts()
                }
                is PhoneContactsIndex.Change.ProjectionReplaced -> {
                    getContactsFragment()?.adoptProjection(change.snapshot)
                    getFavoritesFragment()?.adoptProjection(change.snapshot)
                    getRecentsFragment()?.contactProjectionReplaced(change.snapshot)
                }
            }
        }
    }
    private val callLogChanged = Runnable {
        if (!isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            getRecentsFragment()?.refreshItems(invalidate = true)
    }
    private val historyChanged: () -> Unit = {
        binding.root.removeCallbacks(callLogChanged)
        binding.root.postDelayed(callLogChanged, 100)
    }
    private var observingCallLog = false
    private var contactsCacheGeneration = 0L

    private val firstRunPreferences by lazy { getSharedPreferences("phone_setup_prompts", MODE_PRIVATE) }

    private fun firstPrompt(key: String): Boolean {
        if (firstRunPreferences.getBoolean(key, false)) return false
        firstRunPreferences.edit().putBoolean(key, true).apply()
        return true
    }

    private val isSearchOpen get() = binding.mainSearchBar.visibility == View.VISIBLE
    private val toolbarButtons get() = listOf(binding.mainLetters, binding.mainSearch, binding.mainDialpad, binding.mainVoicemail, binding.mainMore)

    private val callListener = object : CallManagerListener {
        override fun onStateChanged() = scheduleCallSoftkeyUpdate()
        override fun onPrimaryCallChanged(call: Call) = scheduleCallSoftkeyUpdate()
        override fun onAudioStateChanged(audioState: AudioRoute) = Unit
    }

    private fun scheduleCallSoftkeyUpdate() {
        // Telecom updates its call list within the callback; read the settled state after it returns.
        binding.mainSoftkeys.root.post { updateCallSoftkey() }
    }

    private fun updateCallSoftkey() {
        val right = if (CallManager.hasActiveCall()) R.string.port_softkey_back_to_call else R.string.port_softkey_dial
        SoftKeys.setLabels(binding.mainSoftkeys.root, R.string.port_softkey_menu, right)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) PhoneTaskScreens.primaryEntered(this, retireKeypads = canReorderDialpad(this))
        setContentView(binding.root)
        appLaunched(BuildConfig.APPLICATION_ID)
        setupToolbar()
        keepFocusInList()
        // a margin, not padding: the tabs have a fixed height, padding squeezed them under the navigation bar
        setupEdgeToEdge(
            padTopSystem = listOf(binding.mainTopBar),
            moveBottomSystem = listOf(binding.mainSoftkeys.root),
        )
        updateCallSoftkey()
        SoftKeys.hideUnderKeyboard(binding.mainSoftkeys.root)

        EventBus.getDefault().register(this)

        // Request the role once during first setup. A decline is respected; users can retry in Settings.
        if (savedInstanceState == null &&
            (isOwnDefaultDialer() || !firstPrompt("default_dialer") || !askToBeDefaultDialer())) {
            checkPermissions()
        }

        if (isQPlus() && (config.blockUnknownNumbers || config.blockHiddenNumbers)) {
            askToBeCallerIdApp()
        }

        setupTabs()
        Contact.sorting = config.sorting

        // until the first call is there the pager holds the focus (no frame); the top bar is out of reach meanwhile,
        // Android would otherwise give the focus to "Ab" while the list is still empty
        toolbarButtons.forEach { it.isFocusable = false }
        binding.viewPager.isFocusable = true
        binding.viewPager.defaultFocusHighlightEnabled = false
        binding.viewPager.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        binding.viewPager.requestFocus()
        focusListAtStart()
        // the app starts on the call history anyway (getDefaultTab)
        intent?.removeExtra(EXTRA_OPEN_CALL_HISTORY)
        showMissedCallsIfAsked(intent)
        if (savedInstanceState == null) HistoryViewer.userIsHere()
    }

    override fun onResume() {
        super.onResume()
        if (CallManager.getState() != Call.STATE_RINGING) HistoryViewer.screenCameUp()
        CallManager.addListener(callListener)
        updateCallSoftkey()
        PhoneContactsIndex.addListener(contactsChanged)
        val epoch = PhoneContactsIndex.prepare(this)
        if (lastContactsEpoch >= 0L && lastContactsEpoch != epoch) {
            getContactsFragment()?.refreshItems(invalidate = true)
            getFavoritesFragment()?.refreshItems(invalidate = true)
            // Merely stopping the app revokes recipient authority, not the observed
            // public history source. Do not blank its still-current named page.
            if (lastHistorySource != PhoneContactsIndex.sourceRevision())
                getRecentsFragment()?.refreshItems(invalidate = true)
        }
        lastContactsEpoch = epoch
        lastHistorySource = PhoneContactsIndex.sourceRevision()
        observingCallLog = RecentsCache.install(this)
        RecentsCache.addListener(historyChanged)
        // the app is on the inner screen, so the flip is open: let the flip sensor learn its "open" value
        FlipWatcher.learnOpen(this)
        // a ringing call hidden with Back comes back when the phone app is opened
        if (CallManager.getState() == Call.STATE_RINGING) {
            startActivity(CallActivity.getStartIntent(this))
        }

        if (storedShowTabs != config.showTabs) {
            config.lastUsedViewPagerPage = 0
            finish()
            startActivity(intent)
            return
        }

        updateScreenColors()

        val configStartNameWithSurname = config.startNameWithSurname
        if (storedStartNameWithSurname != configStartNameWithSurname) {
            getContactsFragment()?.startNameWithSurnameChanged(configStartNameWithSurname)
            getFavoritesFragment()?.startNameWithSurnameChanged(configStartNameWithSurname)
            storedStartNameWithSurname = config.startNameWithSurname
        }

        if (!isSearchOpen) {
            refreshItems()
        } else {
            getRecentsFragment()?.refreshItems()
            getContactsFragment()?.refreshItems(invalidate = true)
            cacheContacts()
        }

        // back from the background (the launcher, the flip, another app): always on the call history again
        if (AppForeground.consumeWasInBackground()) {
            showCallHistoryTab()
        }

        val configFontSize = config.fontSize
        if (storedFontSize != configFontSize) {
            getAllFragments().forEach {
                it?.fontSizeChanged()
            }
        }

        checkShortcuts()
        // a call that just ended may show up in the call log a moment later; not needed on the first start
        if (!isFirstResume && !observingCallLog) {
            binding.root.removeCallbacks(callLogChanged)
            binding.root.postDelayed(callLogChanged, 2000)
        }
        isFirstResume = false
    }

    private fun updateScreenColors() {
        updateToolbarColors()
        updateTextColors(binding.mainHolder)
        binding.mainTabsHolder.background = ColorDrawable(getProperBackgroundColor())
        setupTabColors()

        // only when the colors really changed: setting them redraws the contact lists from scratch, the selected
        // contact lost the focus for a moment and "Ab" blinked (e.g. back from a call)
        val colors = getProperTextColor() to getProperPrimaryColor()
        if (colors != appliedListColors) {
            appliedListColors = colors
            getAllFragments().forEach {
                it?.setupColors(colors.first, colors.second, colors.second)
            }
        }
    }

    override fun onPause() {
        pageFocusHandoff.cancel()
        backRowRecovery.reset()
        homeShortcutPress.reset()
        CallManager.removeListener(callListener)
        PhoneContactsIndex.removeListener(contactsChanged)
        callersSnapshot = null
        getRecentsFragment()?.suspendRefresh()
        contactsCacheGeneration++
        RecentsCache.removeListener(historyChanged)
        binding.root.removeCallbacks(callLogChanged)
        super.onPause()
        storedShowTabs = config.showTabs
        storedStartNameWithSurname = config.startNameWithSurname
        storedFontSize = config.fontSize
        config.lastUsedViewPagerPage = binding.viewPager.currentItem
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) homeShortcutPress.reset()
        else pageFocusHandoff.current?.let { request -> binding.root.post { finishPageFocus(request) } }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, resultData: Intent?) {
        super.onActivityResult(requestCode, resultCode, resultData)
        // the app can work without being the default Dialer too
        if (requestCode == REQUEST_CODE_SET_DEFAULT_DIALER) {
            checkPermissions()
        } else if (requestCode == REQUEST_CODE_SET_DEFAULT_CALLER_ID && resultCode != Activity.RESULT_OK) {
            toast(R.string.must_make_default_caller_id_app, length = Toast.LENGTH_LONG)
            baseConfig.blockUnknownNumbers = false
            baseConfig.blockHiddenNumbers = false
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshItems()
    }

    override fun onBackPressedCompat(): Boolean {
        if (isSearchOpen) {
            backRowRecovery.reset()
            closeSearch()
            return true
        }

        if (backToHistory()) {
            backRowRecovery.reset()
            return true
        }

        // anywhere else than on the first row, Back first jumps there, only then it leaves the app
        val fragment = getCurrentFragment()
        val list = fragment?.getListView()

        // the actions open under a call close first
        if ((list?.adapter as? RecentCallsAdapter)?.closeShade() == true) {
            backRowRecovery.reset()
            return true
        }

        val first = fragment?.firstItemPosition()
        val needsFirstRow = list != null && first != null && list.isShown &&
            first in 0 until (list.adapter?.itemCount ?: 0) && list.focusedAdapterPosition() != first
        return backRowRecovery.handle(needsFirstRow) {
            list != null && first != null && focusRowAt(list, first)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        PhoneContactsIndex.removeListener(contactsChanged)
        RecentsCache.removeListener(historyChanged)
        binding.root.removeCallbacks(callLogChanged)
        EventBus.getDefault().unregister(this)
    }

    /** Contacts, then the call history, both shown right away instead of behind a "Request access" link. */
    private fun checkPermissions() {
        handlePermission(PERMISSION_READ_CONTACTS) {
            handlePermission(PERMISSION_READ_CALL_LOG) {
                // the lists only fill now on a fresh install: focus the first call once they're there
                focusListOnStart = true
                observingCallLog = RecentsCache.install(this)
                refreshFragments()
                // Ask only for the normal incoming-call notification permission here.
                // Full-screen, outer-display, and device-admin access are explicit Settings actions.
                if (isTiramisuPlus() && !hasPermission(PERMISSION_POST_NOTIFICATIONS) && firstPrompt("notifications")) {
                    handleNotificationPermission { /* Settings always shows the current state. */ }
                }
            }
        }
    }

    // ---- top bar ----

    private fun setupToolbar() {
        toolbarButtons.forEach { it.applyDpadFocusHighlight() }
        binding.mainSearchClose.applyDpadFocusHighlight()

        binding.mainSearch.setOnClickListener { openSearch() }
        binding.mainLetters.setOnClickListener { showLetterDialog() }
        binding.mainDialpad.setOnClickListener { launchDialpad() }
        binding.mainVoicemail.setOnClickListener { VisualVoicemailActivity.open(this) }
        binding.mainMore.setOnClickListener { showMoreMenu() }
        binding.mainSearchClose.setOnClickListener { closeSearch() }

        // Let the user's active IME language enter the same scripts the contact lists show.

        binding.mainSearchInput.doAfterTextChanged { text ->
            if (isSearchOpen && !searchFromHistory) {
                getCurrentFragment()?.onSearchQueryChanged(text?.toString() ?: "")
            }
        }
    }

    private fun updateToolbarColors() {
        val textColor = getProperTextColor()
        val barColor = shomerLook().bar
        binding.mainTopBar.setBackgroundColor(barColor)
        binding.mainTitle.setTextColor(textColor)
        binding.mainSearchInput.setTextColor(textColor)
        binding.mainSearchInput.setHintTextColor(textColor.adjustAlpha(0.5f))
        (toolbarButtons + binding.mainSearchClose).forEach { it.applyColorFilter(textColor) }
        showStatusBar(barColor)
    }

    private fun showMoreMenu() {
        invalidateDeferredFocus()
        val anchor = if (isSearchOpen) binding.mainSearchClose else binding.mainMore
        dpadPopupMenu(anchor).apply {
            inflate(R.menu.menu)
            refreshMenuItems(menu)
            setOnMenuItemClickListener { onMenuItemClicked(it) }
            show()
        }
    }

    private fun refreshMenuItems(menu: Menu) {
        val currentFragment = getCurrentFragment()
        menu.apply {
            // the dialpad has its own button in the top bar
            findItem(R.id.dpad_dialpad).isVisible = false
            findItem(R.id.port_open_contacts).isVisible = currentFragment !is ContactsFragment
            findItem(R.id.port_open_favorites).isVisible = currentFragment !is FavoritesFragment
            findItem(R.id.clear_call_history).isVisible = currentFragment is RecentsFragment
            findItem(R.id.port_search_history).isVisible = currentFragment is RecentsFragment
            findItem(R.id.port_call_stats).isVisible = currentFragment is RecentsFragment
            findItem(R.id.port_call_archive).isVisible = currentFragment is RecentsFragment
            findItem(R.id.port_call_back_list).isVisible = currentFragment is RecentsFragment
            findItem(R.id.port_recordings).isVisible = currentFragment is RecentsFragment
            findItem(R.id.port_call_filter).apply {
                isVisible = currentFragment is RecentsFragment
                val filter = getRecentsFragment()?.callFilter ?: CALL_FILTER_ALL
                title = getString(R.string.port_show_calls, getString(callFilterNames[filter]))
            }
            findItem(R.id.sort).isVisible = currentFragment !is RecentsFragment
            findItem(R.id.filter).isVisible = currentFragment !is RecentsFragment
            findItem(R.id.create_new_contact).isVisible = currentFragment is ContactsFragment
            findItem(R.id.change_view_type).isVisible = currentFragment is FavoritesFragment
            findItem(R.id.column_count).isVisible = currentFragment is FavoritesFragment && config.viewType == VIEW_TYPE_GRID
            findItem(R.id.more_apps_from_us).isVisible = false
        }
    }

    private fun onMenuItemClicked(menuItem: MenuItem): Boolean {
        when (menuItem.itemId) {
            R.id.dpad_dialpad -> launchDialpad()
            R.id.port_open_contacts -> openContactsPage()
            R.id.port_open_favorites -> openPage(TAB_FAVORITES)
            R.id.clear_call_history -> clearCallHistory()
            R.id.port_call_filter -> showCallFilterDialog()
            R.id.port_call_stats -> CallStatsDialog(this)
            R.id.port_call_archive -> CallArchiveDialog(this)
            R.id.port_call_back_list -> CallBackListDialog(this)
            R.id.port_voicemail -> VisualVoicemailActivity.open(this)
            R.id.port_recordings -> RecordingsDialog(this)
            R.id.port_blocked_numbers -> BlockedNumbersDialog(this)
            R.id.port_search_history -> openSearch(historyOnly = true)
            R.id.create_new_contact -> launchCreateNewContactIntent()
            R.id.sort -> showSortingDialog(showCustomSorting = getCurrentFragment() is FavoritesFragment)
            R.id.filter -> showFilterDialog()
            R.id.settings -> launchSettings()
            R.id.change_view_type -> changeViewType()
            R.id.column_count -> changeColumnCount()
            else -> return false
        }
        return true
    }

    /** [historyOnly]: "Search call history" from the menu looks in the calls themselves, not in the contacts. */
    private fun openSearch(historyOnly: Boolean = false) {
        invalidateDeferredFocus()
        val request = ++searchUiGeneration
        searchFromHistory = !historyOnly && getCurrentFragment() is RecentsFragment && visibleTabs(config.showTabs).contains(TAB_CONTACTS)
        if (!isSearchOpen) {
            getAllFragments().forEach { it?.finishActMode() }
            binding.mainToolbar.beGone()
            binding.mainSearchBar.beVisible()
        }

        binding.mainSearchInput.apply {
            setText("")
            moveFocusOutOfList { requestFocus() }
            showSearchKeyboard(this, request)
        }
        if (!searchFromHistory) {
            getCurrentFragment()?.onSearchQueryChanged("")
        }
    }

    /** Connects the phone's keyboard (e.g. Traditional T9) right away, so it's active before the first key press. */
    private var searchUiGeneration = 0L
    private fun showSearchKeyboard(input: EditText, request: Long, attemptsLeft: Int = 10) {
        input.postDelayed({
            if (request != searchUiGeneration || !isSearchOpen || !input.isFocused || isFinishing || isDestroyed) {
                return@postDelayed
            }

            val inputMethodManager = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            if (!input.hasWindowFocus() || !inputMethodManager.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)) {
                if (attemptsLeft > 0) {
                    showSearchKeyboard(input, request, attemptsLeft - 1)
                }
            }
        }, 50)
    }

    private fun closeSearch(restoreList: Boolean = true) {
        invalidateDeferredFocus()
        val request = ++searchUiGeneration
        if (!isSearchOpen) {
            return
        }

        hideKeyboardKeepingFocus()
        searchFromHistory = false
        binding.mainSearchInput.setText("")
        binding.mainSearchBar.beGone()
        binding.mainToolbar.beVisible()
        getAllFragments().forEach { it?.onSearchClosed() }
        val navigation = focusNavigation
        val original = getCurrentFragment()
        if (restoreList) binding.root.post {
            if (request != searchUiGeneration || navigation != focusNavigation || isSearchOpen ||
                original !== getCurrentFragment() || !hasWindowFocus()) return@post
            if (!focusCurrentList()) binding.mainSearch.requestFocus()
        }
    }

    private fun getCurrentQuery() = if (isSearchOpen) binding.mainSearchInput.text.toString() else ""

    /** Unlike Commons' hideKeyboard() this keeps the focus, which would otherwise flash on the top bar. */
    private fun hideKeyboardKeepingFocus() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(window.decorView.windowToken, 0)
    }

    /**
     * Search and "Ab" look for contacts, like in Fossify Phone. From the call history the history stays on screen while
     * typing or picking a letter, the contacts tab shows up only once OK confirms it.
     */
    private var searchFromHistory = false

    /** "Contacts" in the menu: the contacts list, on its first row. Back returns to the call history. */
    private fun openContactsPage() = openPage(TAB_CONTACTS)

    private fun openPage(page: Int) {
        val index = visibleTabs(config.showTabs).indexOf(page)
        if (index < 0) return
        closeSearch(restoreList = false)
        switchTab(index - binding.viewPager.currentItem)
        if (page == TAB_FAVORITES) {
            val navigation = focusNavigation
            getFavoritesFragment()?.refreshItems {
                if (navigation == focusNavigation && getCurrentFragment() is FavoritesFragment &&
                    binding.viewPager.isFocused) focusCurrentList()
            }
        }
    }

    /** Back on either contact page returns to History. */
    private fun backToHistory(): Boolean {
        val historyTab = visibleTabs(config.showTabs).indexOf(TAB_CALL_HISTORY)
        val current = getCurrentFragment() ?: return false
        if (current is RecentsFragment || historyTab < 0) return false
        switchTab(historyTab - binding.viewPager.currentItem)
        return true
    }

    private fun switchToContacts(then: () -> Unit) {
        val contactsTab = visibleTabs(config.showTabs).indexOf(TAB_CONTACTS)
        if (contactsTab < 0) {
            return
        }

        binding.viewPager.setCurrentItem(contactsTab, false)
        queuePageFocus(then)
    }

    private fun pageFocusState() = PageFocusHandoff.State(binding.viewPager.currentItem,
        focusNavigation, searchUiGeneration, isSearchOpen)

    private fun queuePageFocus(then: () -> Unit) {
        val request = pageFocusHandoff.schedule(pageFocusState(), then)
        binding.root.post { finishPageFocus(request) }
    }

    private fun finishPageFocus(request: PageFocusHandoff.Request) {
        if (isFinishing || isDestroyed) return
        pageFocusHandoff.take(request, pageFocusState(), hasWindowFocus())?.invoke()
    }

    // ---- jump to letter ----

    /** The "Ab" button or *: pick a letter, the list jumps to the first contact (or call) starting with it. */
    private fun showLetterDialog() {
        invalidateDeferredFocus()
        // From history, the picker targets the contacts tab.
        val fromHistory = getCurrentFragment() is RecentsFragment
        val list = (if (fromHistory) getContactsFragment() else getCurrentFragment())?.getListView() ?: return

        fun lettersAtPositions(): Sequence<Pair<Int, String>> = when (val adapter = list.adapter) {
            is ContactsAdapter -> adapter.contacts.asSequence().mapIndexed { index, contact ->
                index to LetterJumpAlphabet.group(contact.getFirstLetter(), contact.getNameToDisplay())
            }
            is RecentCallsAdapter -> adapter.currentList.asSequence().mapIndexedNotNull { index, item ->
                (item as? RecentCall)?.let {
                    index to LetterJumpAlphabet.group(it.name.normalizeString().take(1).uppercase(), it.name)
                }
            }
            else -> emptySequence()
        }

        val available = lettersAtPositions().toList()
        if (available.isEmpty()) return
        val focusedPosition = list.focusedAdapterPosition()
        val current = if (fromHistory) null else available.firstOrNull { it.first == focusedPosition }?.second
        DpadLetterDialog(this, available.mapTo(linkedSetOf()) { it.second }, current) { letter ->
            fun jumpToCurrentPosition() {
                // The adapter may have changed while the picker was open; resolve the letter again.
                val position = lettersAtPositions().firstOrNull { it.second == letter }?.first ?: return
                focusRowAt(list, position)
            }
            if (fromHistory) switchToContacts(::jumpToCurrentPosition)
            else queuePageFocus(::jumpToCurrentPosition)
        }
    }

    // ---- focus ----

    /**
     * Commons' hideKeyboard() clears the focus before opening a contact, calling etc., which throws the D-pad focus
     * to the toolbar. Put it back on the row unless we moved it away on purpose.
     */
    /** The row keepFocusInList puts the focus back on; forgotten when the tab changes (it was the other tab's row). */
    private var lastListIdentity: RowIdentity? = null

    /** While a tab switch puts the focus on the first row nothing else moves it (keepFocusInList stays out). */
    private var switchingTabs = false
    private var focusNavigation = 0L
    private val pageFocusHandoff = PageFocusHandoff()

    private fun invalidateDeferredFocus() {
        focusNavigation++
        pageFocusHandoff.cancel()
        binding.root.cancelDpadFocusRetry()
    }

    private fun keepFocusInList() {
        binding.root.viewTreeObserver.addOnGlobalFocusChangeListener { _, newFocus ->
            val list = getCurrentFragment()?.getListView() ?: return@addOnGlobalFocusChangeListener
            val item = newFocus?.let { list.findContainingItemView(it) }
            if (newFocus != null && newFocus != binding.viewPager) {
                releaseEmptyTabFocus()
            }
            when {
                item != null -> {
                    lastListIdentity = list.identityAt(list.getChildAdapterPosition(item))
                }
                switchingTabs || allowLeavingList || newFocus == null || newFocus.isInside(binding.viewPager) -> {
                    lastListIdentity = null
                }
                lastListIdentity != null -> {
                    val expected = lastListIdentity
                    val position = list.positionOf(expected)
                    val row = list.findViewHolderForAdapterPosition(position)?.itemView
                    if (row != null && position >= 0) {
                        row.requestFocus()
                    } else if (position >= 0) {
                        val navigation = focusNavigation
                        list.post {
                            if (navigation != focusNavigation || getCurrentFragment()?.getListView() !== list ||
                                currentFocus !== newFocus || !list.hasWindowFocus() || switchingTabs) return@post
                            val currentPosition = list.positionOf(expected)
                            if (currentPosition >= 0) list.focusItem(currentPosition)
                        }
                    }
                }
            }
        }
    }

    private fun moveFocusOutOfList(action: () -> Unit) {
        invalidateDeferredFocus()
        moveFocusAllowingDeparture(action)
    }

    private fun moveFocusAllowingDeparture(action: () -> Unit) {
        allowLeavingList = true
        try {
            action()
        } finally {
            allowLeavingList = false
        }
    }

    /** Focuses the row at [position], scrolled to the top of the list unless it's fully on screen already. */
    private fun focusRowAt(list: RecyclerView, position: Int): Boolean {
        if (getCurrentFragment()?.getListView() !== list || position !in 0 until (list.adapter?.itemCount ?: 0)) return false
        invalidateDeferredFocus()
        val holder = list.findViewHolderForAdapterPosition(position)?.itemView
        val fullyShown = holder != null && holder.top >= 0 && holder.bottom <= list.height
        if (holder != null && (fullyShown || position <= 1)) {
            val moved = holder.requestFocus()
            if (moved && position <= 1) list.scrollToPosition(0)
            return moved
        }

        // Park focus on the list while its rows recycle; restoring it must not resurrect an older request.
        val wasFocusable = list.isFocusable
        list.isFocusable = true
        moveFocusAllowingDeparture { list.requestFocus() }
        // Keep the date above the first call visible.
        val offset = if (position > 0 && (list.adapter as? RecentCallsAdapter)?.isDateHeader(position - 1) == true) position - 1 else position
        val queued = list.focusItem(position, waitForLayout = true, scroll = {
            (layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(offset, 0) ?: scrollToPosition(it)
        }, onFinished = { list.isFocusable = wasFocusable })
        if (!queued) list.isFocusable = wasFocusable
        return queued
    }

    /**
     * ↑ / ↓ in a list (one column): the list scrolls right away and only then the row gets the focus. Android's own
     * way scrolls with an animation once the focus is on a half visible row; holding the arrow sent the next key
     * before it ended, and the focus jumped around (to "Ab" for a moment too, under not yet laid out rows). The call
     * history's date headers are skipped, its first call of a day comes with its date.
     */
    private fun stepInList(list: RecyclerView, direction: Int): Boolean {
        val adapter = list.adapter ?: return false
        val history = adapter as? RecentCallsAdapter
        var target = list.focusedAdapterPosition() + direction
        while (history != null && target in 0 until adapter.itemCount && history.isDateHeader(target)) {
            target += direction
        }

        if (target < 0) {
            list.scrollToPosition(0)
            // the call history has the strip with the kind of calls above its list
            if (history == null || getRecentsFragment()?.focusFilterStrip() != true) {
                focusTopBar()
            }
            return true
        }

        if (target >= adapter.itemCount) {
            return true
        }

        var row = list.findViewHolderForAdapterPosition(target)?.itemView
        if (row == null) {
            // not laid out yet: one row further, the layout happens right in scrollBy
            val focusedRow = currentFocus?.let { list.findContainingItemView(it) }
            list.scrollBy(0, direction * (focusedRow?.height ?: (list.height / 4)))
            row = list.findViewHolderForAdapterPosition(target)?.itemView
        }

        if (row == null) {
            return focusRowAt(list, target)
        }

        // fully into view before the focus moves, so nothing animates afterwards
        val top = list.paddingTop
        val bottom = list.height - list.paddingBottom
        val header = if (direction < 0 && history?.isDateHeader(target - 1) == true) list.findViewHolderForAdapterPosition(target - 1)?.itemView else null
        when {
            row.bottom > bottom -> list.scrollBy(0, row.bottom - bottom)
            direction < 0 && history?.isDateHeader(target - 1) == true && (header == null || header.top < top) ->
                list.scrollBy(0, (header?.top ?: (row.top - row.height / 2)) - top)
            row.top < top -> list.scrollBy(0, row.top - top)
        }
        row.requestFocus()
        return true
    }

    private fun RecyclerView.isOneColumn() = ((layoutManager as? GridLayoutManager)?.spanCount ?: 1) == 1

    /** Moves focus into the list of the visible tab, keeping [position] if given. */
    private fun focusCurrentList(position: Int = -1): Boolean = getCurrentFragment()?.focusContent(position) == true

    /**
     * An empty tab (no calls, no favorites) has nothing to focus: the pager holds the focus, without a frame, so ← / →
     * still switch the tabs and ↑ goes to the top bar. On the top bar the arrows would only move between its buttons.
     */
    private fun holdFocusInEmptyTab() {
        binding.viewPager.isFocusable = true
        binding.viewPager.defaultFocusHighlightEnabled = false
        binding.viewPager.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        binding.viewPager.requestFocus()
    }

    /** Back to normal once a row or the top bar has the focus again. */
    private fun releaseEmptyTabFocus() {
        if (binding.viewPager.isFocusable && !switchingTabs && !focusListOnStart) {
            binding.viewPager.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            binding.viewPager.isFocusable = false
        }
    }

    private fun focusTopBar() = moveFocusOutOfList {
        if (isSearchOpen) {
            binding.mainSearchInput.requestFocus()
        } else {
            binding.mainLetters.requestFocus()
        }
    }

    /**
     * The neighbouring tabs stay laid out next to the visible one, so up/down could move the focus into their lists,
     * where it can't be seen; only the visible tab takes the focus.
     */
    private fun updateTabFocusability() {
        val current = getCurrentFragment()
        getAllFragments().forEach {
            it?.descendantFocusability = if (it == current) ViewGroup.FOCUS_AFTER_DESCENDANTS else ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }

    private fun switchTab(delta: Int): Boolean {
        val target = binding.viewPager.currentItem + delta
        val count = binding.viewPager.adapter?.count ?: 0
        if (target !in 0 until count) {
            return true
        }

        // always the first row when coming to a tab: the list goes to the top while still hidden, so it shows up
        // there right away instead of jumping up from where it was left. Meanwhile the pager itself holds the focus
        // (no frame): the old tab's row is gone, and Android would put it on "Ab" for a moment
        val fragment = getAllFragments().getOrNull(target)
        val list = fragment?.getListView()
        switchingTabs = true
        lastListIdentity = null
        // the old tab's row loses the focus: with the top bar out of reach for a moment it can't land on "Ab"
        toolbarButtons.forEach { it.isFocusable = false }
        // the pager takes the focus itself, not one of its rows
        binding.viewPager.isFocusable = true
        binding.viewPager.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        binding.viewPager.requestFocus()
        list?.scrollToPosition(0)
        binding.viewPager.setCurrentItem(target, false)

        fun done() {
            toolbarButtons.forEach { it.isFocusable = true }
            binding.viewPager.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            binding.viewPager.isFocusable = false
                lastListIdentity = null
            switchingTabs = false
        }

        val navigation = focusNavigation
        binding.root.post {
            if (navigation != focusNavigation || binding.viewPager.currentItem != target) {
                if (switchingTabs && binding.viewPager.currentItem == target) done()
                return@post
            }
            val first = fragment?.firstItemPosition() ?: 0
            val row = list?.findViewHolderForAdapterPosition(first)?.itemView
            when {
                row != null -> {
                    row.requestFocus()
                    done()
                }
                list != null && list.focusItem(first, onFinished = ::done) -> Unit
                else -> {
                    done()
                    if (fragment?.focusContent(first) != true) holdFocusInEmptyTab()
                }
            }
        }
        return true
    }

    private fun View.isInside(parent: View): Boolean {
        var current: View? = this
        while (current != null) {
            if (current == parent) {
                return true
            }
            current = current.parent as? View
        }
        return false
    }

    // ---- keys ----

    private sealed interface RowIdentity {
        data class ContactRow(val rawId: Int, val contactId: Int, val source: String) : RowIdentity
        data class CallRow(val id: Int, val time: Long) : RowIdentity
    }

    private fun RecyclerView.itemAt(position: Int): Any? = when (val adapter = adapter) {
        is ContactsAdapter -> adapter.contacts.getOrNull(position)?.takeIf(adapter::isCurrentContact)
        is RecentCallsAdapter -> adapter.currentList.getOrNull(position) as? RecentCall
        else -> null
    }

    private fun RecyclerView.identityAt(position: Int): RowIdentity? = when (val item = itemAt(position)) {
        is Contact -> RowIdentity.ContactRow(item.rawId, item.contactId, item.source)
        is RecentCall -> RowIdentity.CallRow(item.id, item.startTS)
        else -> null
    }

    private fun RecyclerView.positionOf(identity: RowIdentity?): Int {
        if (identity == null) return RecyclerView.NO_POSITION
        return (0 until (adapter?.itemCount ?: 0)).firstOrNull { identityAt(it) == identity } ?: RecyclerView.NO_POSITION
    }

    override fun focusedActionIdentity(view: View?): Any? {
        val list = getCurrentFragment()?.getListView() ?: return null
        val row = view?.let { list.findContainingItemView(it) } ?: return null
        return list.identityAt(list.getChildAdapterPosition(row))
    }

    private fun focusedRowShortcut(): FocusedRowShortcut<Any> {
        val focus = currentFocus ?: return FocusedRowShortcut.NoRow
        val list = getCurrentFragment()?.getListView()
        val row = list?.findContainingViewHolder(focus)
        if (list == null || row == null) {
            // During a page transition the old page can still own the focused child.
            val inactiveRow = getAllFragments().any { it?.getListView()?.findContainingItemView(focus) != null }
            return if (inactiveRow) FocusedRowShortcut.Unavailable else FocusedRowShortcut.NoRow
        }
        return FocusedRowShortcut.resolve(rowFocused = true, ready = !list.hasPendingAdapterUpdates() &&
            row.bindingAdapter === list.adapter && row.absoluteAdapterPosition != RecyclerView.NO_POSITION) {
            list.itemAt(row.absoluteAdapterPosition)
        }
    }

    private enum class HomeShortcut { MENU, LETTERS, DIALPAD, BACK_TO_CALL }

    private data class HomeShortcutTarget(
        val action: HomeShortcut, val page: Int, val searchSession: Long, val call: Call?
    )

    private fun dispatchHomeShortcut(event: KeyEvent, inEditText: Boolean): Boolean {
        val action = when {
            event.keyCode == KeyEvent.KEYCODE_MENU -> HomeShortcut.MENU
            SoftKeys.isRight(event.keyCode) ->
                if (CallManager.hasActiveCall()) HomeShortcut.BACK_TO_CALL else HomeShortcut.DIALPAD
            event.keyCode == KeyEvent.KEYCODE_STAR && !inEditText -> HomeShortcut.LETTERS
            else -> return false
        }
        val target = HomeShortcutTarget(action, binding.viewPager.currentItem, searchUiGeneration,
            if (action == HomeShortcut.BACK_TO_CALL) CallManager.getPrimaryCall() else null)
        val key = OpeningDigitKey.from(event)
        val active = hasWindowFocus() && !isFinishing && !isDestroyed &&
            (action != HomeShortcut.BACK_TO_CALL || target.call != null)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            homeShortcutPress.arm(key, event.eventTime, target, active, event.isCanceled)
        } else if (event.action == KeyEvent.ACTION_UP &&
            homeShortcutPress.release(key, event.eventTime, android.os.SystemClock.uptimeMillis(),
                target, active, event.isCanceled)
        ) {
            // Open on release so the new window never receives the tail of this key press.
            when (action) {
                HomeShortcut.MENU -> showMoreMenu()
                HomeShortcut.LETTERS -> showLetterDialog()
                HomeShortcut.DIALPAD -> launchDialpad()
                HomeShortcut.BACK_TO_CALL -> startActivity(CallActivity.getStartIntent(this))
            }
        }
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // A held arrow may repeat while the list is just waiting for its next row to lay out.
        // Fresh navigation cancels; repeats don't drop the temporary focus anchor.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (!HistoryViewer.isPresent) {
                HistoryViewer.userIsHere()
                getRecentsFragment()?.acknowledgeShownCalls()
            }
            if (!isOk(event.keyCode)) cancelOkGesture()
            homeShortcutPress.reset()
            if (event.keyCode != KeyEvent.KEYCODE_BACK) backRowRecovery.reset()
            invalidateDeferredFocus()
            if (focusListOnStart) startFocusDone()
        }
        val inEditText = currentFocus is EditText

        if (dispatchHomeShortcut(event, inEditText)) return true

        // a digit anywhere starts dialing with it; the dialer gets the next keys
        if (!inEditText && event.keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val token = DialpadOpeningHandoff.shared.offer(OpeningDigitKey.from(event), event.eventTime)
                launchDialpad(('0' + (event.keyCode - KeyEvent.KEYCODE_0)).toString(), token)
            }
            return true
        }

        if (event.action == KeyEvent.ACTION_DOWN && handleKeyDown(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleKeyDown(event: KeyEvent): Boolean {
        val focused = currentFocus
        val inEditText = focused is EditText
        val fragment = getCurrentFragment()
        val list = fragment?.getListView()
        val inList = focused != null && list != null && list.findContainingItemView(focused) != null
        val inPager = focused != null && focused.isInside(binding.viewPager)
        val inTopBar = focused != null && (focused in toolbarButtons || focused == binding.mainSearchClose || focused == binding.mainSearchInput)

        val onFilterStrip = fragment is RecentsFragment && fragment.isFilterStripFocused()
        val shade = list?.adapter as? RecentCallsAdapter

        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                // the strip above the call history: the previous or next kind of calls
                if (onFilterStrip) {
                    // one kind per press, wrapping round: a held arrow doesn't race through them
                    if (event.repeatCount == 0) {
                        (fragment as RecentsFragment).stepCallFilter(if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)
                    }
                    return true
                }

                if (!inPager) {
                    return false
                }

                val grid = list?.layoutManager as? GridLayoutManager
                if (inList && grid != null && grid.spanCount > 1) {
                    val column = list.focusedAdapterPosition() % grid.spanCount
                    val atEdge = if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) column == 0 else column == grid.spanCount - 1
                    if (!atEdge) {
                        return false
                    }
                }

                // no tabs any more: the contacts list is reached from the menu
                return true
            }

            KeyEvent.KEYCODE_DPAD_UP -> {
                if (inTopBar) {
                    return true
                }

                if (inList && list!!.isOneColumn()) {
                    if (shade?.moveInShade(focused!!, -1) == true) {
                        return true
                    }
                    return stepInList(list, -1)
                }

                if (inList) {
                    val position = list!!.focusedAdapterPosition()
                    val span = (list.layoutManager as? GridLayoutManager)?.spanCount ?: 1
                    if (position < fragment.firstItemPosition() + span) {
                        focusTopBar()
                        return true
                    }
                } else if (inPager) {
                    focusTopBar()
                    return true
                }
                return false
            }

            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (inTopBar) {
                    // the call history: first the strip with the kind of calls, then the list
                    val onStrip = (fragment as? RecentsFragment)?.focusFilterStrip() == true
                    if (!onStrip && !focusCurrentList()) {
                        holdFocusInEmptyTab()
                    }
                    return true
                }

                if (onFilterStrip) {
                    if (list?.isShown == true) {
                        focusCurrentList(fragment!!.firstItemPosition())
                    }
                    return true
                }

                // the empty tab got its first row meanwhile (a call came in)
                if (focused == binding.viewPager) {
                    focusCurrentList(fragment?.firstItemPosition() ?: 0)
                    return true
                }

                if (inList && list!!.isOneColumn()) {
                    if (shade?.moveInShade(focused!!, 1) == true) {
                        return true
                    }
                    return stepInList(list, 1)
                }
                return false
            }

            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> {
                if (focused == binding.mainSearchInput) {
                    hideKeyboardKeepingFocus()
                    if (searchFromHistory) {
                        // typed in the call history: now the matching contacts
                        searchFromHistory = false
                        switchToContacts {
                            val current = getCurrentFragment()
                            current?.onSearchQueryChanged(getCurrentQuery())
                            val history = focusNavigation
                            val request = searchUiGeneration
                            val query = getCurrentQuery()
                            binding.root.post {
                                if (history == focusNavigation && request == searchUiGeneration && isSearchOpen &&
                                    query == getCurrentQuery() && current === getCurrentFragment() && hasWindowFocus()) {
                                    focusCurrentList(0)
                                }
                            }
                        }
                    } else {
                        focusCurrentList(0)
                    }
                    return true
                }
                return false
            }

            // held keys repeat: Search, Call and # act once per press, so a slow screen can't open twice or call twice
            KeyEvent.KEYCODE_SEARCH -> {
                if (event.repeatCount > 0) {
                    return true
                }
                openSearch()
                return true
            }

            KeyEvent.KEYCODE_CALL -> {
                if (event.repeatCount > 0) {
                    return true
                }
                // during a call the green key goes back to the call screen instead of dialing a second call
                if (CallManager.hasActiveCall()) {
                    startActivity(CallActivity.getStartIntent(this))
                    return true
                }
                when (val target = focusedRowShortcut()) {
                    is FocusedRowShortcut.Ready -> when (val item = target.item) {
                        is Contact -> startCallWithConfirmationCheck(item)
                        is RecentCall -> if (!item.isUnknownNumber) startCallWithConfirmationCheck(item.phoneNumber, item.name)
                            else toast(R.string.port_phone_no_action_number)
                        else -> toast(R.string.port_phone_no_action_number)
                    }
                    FocusedRowShortcut.Unavailable -> toast(R.string.port_phone_no_action_number)
                    // nothing picked: the dialer, like the green key on the home screen
                    FocusedRowShortcut.NoRow -> launchDialpad()
                }
                return true
            }

            KeyEvent.KEYCODE_POUND -> {
                if (inEditText) {
                    return false
                }
                if (event.repeatCount > 0) {
                    return true
                }

                when (val target = focusedRowShortcut()) {
                    is FocusedRowShortcut.Ready -> when (val item = target.item) {
                        is Contact -> chooseContactNumber(item, smsOnly = true) { launchSendSMSIntent(it) }
                        is RecentCall -> if (!item.isUnknownNumber) launchSendSMSIntent(item.phoneNumber)
                            else toast(R.string.port_phone_no_action_number)
                        else -> toast(R.string.port_phone_no_action_number)
                    }
                    FocusedRowShortcut.Unavailable -> toast(R.string.port_phone_no_action_number)
                    FocusedRowShortcut.NoRow -> launchDialpad("#")
                }
                return true
            }
        }

        return false
    }

    /** The Messages key: a message to the number the green key would call on this row (same number choice as #). */
    override fun onMessageKey(): Boolean {
        // during a call the green key goes back to the call instead of using the row
        if (CallManager.hasActiveCall()) return false
        when (val target = focusedRowShortcut()) {
            is FocusedRowShortcut.Ready -> when (val item = target.item) {
                is Contact -> chooseContactNumber(item, smsOnly = true) { launchSendSMSIntent(it) }
                is RecentCall -> if (!item.isUnknownNumber) launchSendSMSIntent(item.phoneNumber)
                    else toast(R.string.port_phone_no_action_number)
                else -> toast(R.string.port_phone_no_action_number)
            }
            FocusedRowShortcut.Unavailable -> toast(R.string.port_phone_no_action_number)
            FocusedRowShortcut.NoRow -> return false
        }
        return true
    }

    // ---- menu actions ----

    companion object {
        /** How long the contacts must stay unchanged before the lists are read again. */

        /** The names of the kinds of calls the history can show, in the order of CALL_FILTER_*. */
        val callFilterNames = listOf(
            R.string.port_calls_all, R.string.port_calls_missed, R.string.port_calls_incoming,
            R.string.port_calls_outgoing, R.string.port_calls_contacts
        )
    }

    fun showCallFilterDialog() {
        val fragment = getRecentsFragment() ?: return
        val items = ArrayList(callFilterNames.mapIndexed { index, name -> RadioItem(index, getString(name)) })
        DpadRadioGroupDialog(this, items, fragment.callFilter, R.string.port_show_calls_title) {
            fragment.setCallFilter(it as Int)
        }
    }

    /** The missed call notification opens the call history with only the missed calls. */
    private fun showMissedCallsIfAsked(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_SHOW_MISSED_CALLS, false) != true) {
            return
        }

        intent.removeExtra(EXTRA_SHOW_MISSED_CALLS)
        closeSearch(restoreList = false)
        showCallHistoryTab()
        binding.viewPager.post {
            getRecentsFragment()?.setCallFilter(CALL_FILTER_MISSED)
        }
    }

    private fun changeColumnCount() {
        val items = ArrayList<RadioItem>()
        for (i in 1..CONTACTS_GRID_MAX_COLUMNS_COUNT) {
            items.add(RadioItem(i, resources.getQuantityString(R.plurals.column_counts, i, i)))
        }

        val currentColumnCount = config.contactsGridColumnCount
        DpadRadioGroupDialog(this, ArrayList(items), currentColumnCount) {
            val newColumnCount = it as Int
            if (currentColumnCount != newColumnCount) {
                config.contactsGridColumnCount = newColumnCount
                getFavoritesFragment()?.columnCountChanged()
            }
        }
    }

    private fun changeViewType() {
        ChangeViewTypeDialog(this) {
            getFavoritesFragment()?.refreshItems()
        }
    }

    private fun clearCallHistory() {
        val confirmationText = "${getString(R.string.clear_history_confirmation)}\n\n${getString(R.string.cannot_be_undone)}"
        ConfirmationDialog(this, confirmationText) {
            RecentsHelper(this).removeAllRecentCalls(this) { result ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    when (ClearHistoryFeedback.from(result.permissionDenied, result.failed, result.deleted)) {
                        ClearHistoryFeedback.ACCESS_REQUIRED -> toast(R.string.phone_history_delete_denied)
                        ClearHistoryFeedback.UNVERIFIED -> toast(R.string.phone_history_clear_unverified)
                        ClearHistoryFeedback.PARTIAL -> toast(R.string.phone_history_clear_partial)
                        ClearHistoryFeedback.VERIFIED -> Unit
                    }
                    getRecentsFragment()?.refreshItems(invalidate = true)
                }
            }
        }
    }

    @SuppressLint("NewApi")
    private fun checkShortcuts() {
        val appIconColor = config.appIconColor
        if (isNougatMR1Plus() && config.lastHandledShortcutColor != appIconColor) {
            val launchDialpad = getLaunchDialpadShortcut(appIconColor)

            try {
                shortcutManager.dynamicShortcuts = listOf(launchDialpad)
                config.lastHandledShortcutColor = appIconColor
            } catch (ignored: Exception) {
            }
        }
    }

    @SuppressLint("NewApi")
    private fun getLaunchDialpadShortcut(appIconColor: Int): ShortcutInfo {
        val newEvent = getString(R.string.dialpad)
        val drawable = resources.getDrawable(R.drawable.shortcut_dialpad)
        (drawable as LayerDrawable).findDrawableByLayerId(R.id.shortcut_dialpad_background).applyColorFilter(appIconColor)
        val bmp = drawable.convertToBitmap()

        val intent = Intent(Intent.ACTION_DIAL).setClass(this, DialEntryActivity::class.java)
        return ShortcutInfo.Builder(this, "launch_dialpad")
            .setShortLabel(newEvent)
            .setLongLabel(newEvent)
            .setIcon(Icon.createWithBitmap(bmp))
            .setIntent(intent)
            .build()
    }

    // ---- tabs ----

    private fun setupTabColors() {
        val activeView = binding.mainTabsHolder.getTabAt(binding.viewPager.currentItem)?.customView
        updateBottomTabItemColors(activeView, true, getTabDrawableIds(true)[binding.viewPager.currentItem])

        getInactiveTabIndexes(binding.viewPager.currentItem).forEach { index ->
            val inactiveView = binding.mainTabsHolder.getTabAt(index)?.customView
            updateBottomTabItemColors(inactiveView, false, getTabDrawableIds(false)[index])
        }

        binding.mainTabsHolder.setBackgroundColor(shomerLook().bar)
    }

    private fun getInactiveTabIndexes(activeIndex: Int) = (0 until binding.mainTabsHolder.tabCount).filter { it != activeIndex }

    private fun getTabDrawableIds(selected: Boolean): List<Int> = visibleTabs(config.showTabs).map {
        when (it) {
            TAB_CONTACTS -> if (selected) R.drawable.ic_person_vector else R.drawable.ic_person_outline_vector
            TAB_FAVORITES -> if (selected) R.drawable.ic_star_vector else R.drawable.ic_star_outline_vector
            else -> if (selected) R.drawable.ic_clock_filled_vector else R.drawable.ic_clock_vector
        }
    }

    private fun setupTabs() {
        binding.viewPager.adapter = null
        // a horizontal scroll view makes itself focusable whatever the layout says
        binding.mainTabsHolder.isFocusable = false
        binding.mainTabsHolder.isFocusableInTouchMode = false
        binding.mainTabsHolder.removeAllTabs()
        visibleTabs(config.showTabs).forEach { tab ->
            binding.mainTabsHolder.newTab().setCustomView(R.layout.bottom_tablayout_item).apply tab@{
                val icon = customView?.findViewById<ImageView>(R.id.tab_item_icon)
                val label = customView?.findViewById<TextView>(R.id.tab_item_label)
                icon?.setImageDrawable(getTabIcon(tab))
                label?.text = getTabLabel(tab)
                AutofitHelper.create(label)
                // Contacts and Favorites remain reached from Menu, as before.
                label?.beGone()
                icon?.contentDescription = getTabLabel(tab)
                val iconSize = resources.getDimensionPixelSize(R.dimen.dpad_tab_icon_size)
                icon?.layoutParams = icon?.layoutParams?.apply {
                    width = iconSize
                    height = iconSize
                }
                (customView?.findViewById<View>(R.id.tab_item_holder)?.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin = 0
                binding.mainTabsHolder.addTab(this@tab)
                // tabs switch with left/right, they are never a D-pad stop themselves
                view.isFocusable = false
                view.isFocusableInTouchMode = false
            }
        }

        binding.mainTabsHolder.onTabSelectionChanged(
            tabUnselectedAction = {
                updateBottomTabItemColors(it.customView, false, getTabDrawableIds(false)[it.position])
            },
            tabSelectedAction = {
                binding.viewPager.currentItem = it.position
                if (getCurrentFragment() !is RecentsFragment) {
                    searchFromHistory = false
                }
                if (isSearchOpen && !searchFromHistory) {
                    getCurrentFragment()?.onSearchQueryChanged(getCurrentQuery())
                }
                updateBottomTabItemColors(it.customView, true, getTabDrawableIds(true)[it.position])

            }
        )

        // only the call history is a tab, so the tab bar never shows
        binding.mainTabsHolder.beGone()
        storedShowTabs = config.showTabs
        storedStartNameWithSurname = config.startNameWithSurname
        storedFontSize = config.fontSize
    }

    private fun getTabIcon(tab: Int): Drawable {
        val drawableId = when (tab) {
            TAB_CONTACTS -> R.drawable.ic_person_vector
            TAB_FAVORITES -> R.drawable.ic_star_vector
            else -> R.drawable.ic_clock_vector
        }

        return resources.getColoredDrawableWithColor(drawableId, getProperTextColor())
    }

    private fun getTabLabelId(tab: Int): Int = when (tab) {
        TAB_CONTACTS -> R.string.contacts_tab
        TAB_FAVORITES -> R.string.favorites_tab
        else -> R.string.call_history_tab
    }

    private fun getTabLabel(tab: Int): String = getString(getTabLabelId(tab))

    private fun refreshItems() {
        if (isDestroyed || isFinishing) {
            return
        }

        binding.apply {
            if (viewPager.adapter == null) {
                viewPager.offscreenPageLimit = 2
                viewPager.adapter = ViewPagerAdapter(this@MainActivity)
                viewPager.currentItem = getDefaultTab()
                mainTabsHolder.getTabAt(viewPager.currentItem)?.select()
                viewPager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
                    override fun onPageSelected(position: Int) {
                        backRowRecovery.reset()
                        homeShortcutPress.reset()
                        val tab = visibleTabs(config.showTabs).getOrNull(position) ?: return
                        binding.mainTitle.text = getString(if (tab == TAB_CALL_HISTORY) R.string.app_launcher_name else getTabLabelId(tab))
                        invalidateDeferredFocus()
                        mainTabsHolder.getTabAt(position)?.select()
                        getAllFragments().forEach { it?.finishActMode() }
                        updateTabFocusability()
                        if (tab == TAB_CALL_HISTORY) viewPager.post { getRecentsFragment()?.acknowledgeShownCalls() }
                    }
                })
                viewPager.onGlobalLayout {
                    refreshFragments()
                    updateTabFocusability()
                }
            } else {
                refreshFragments()
            }
        }
    }

    /** Puts the call history tab back in front, with the focus on its first row, unless a search is open. */
    private fun showCallHistoryTab() {
        if (isSearchOpen || binding.viewPager.adapter == null) {
            return
        }

        val target = getDefaultTab()
        if (binding.viewPager.currentItem != target) {
            binding.viewPager.currentItem = target
            binding.mainTabsHolder.getTabAt(target)?.select()
            focusListOnStart = true
            focusListAtStart()
        }
    }

    /** A new launch intent while the app is open (e.g. the missed call notification) lands on the call history too. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        PhoneTaskScreens.primaryEntered(this, retireKeypads = canReorderDialpad(this))
        setIntent(intent)
        HistoryViewer.userIsHere()
        if (intent.getBooleanExtra(EXTRA_OPEN_CALL_HISTORY, false)) {
            intent.removeExtra(EXTRA_OPEN_CALL_HISTORY)
            closeSearch(restoreList = false)
        }
        showCallHistoryTab()
        showMissedCallsIfAsked(intent)
    }

    /** The app always starts on the call history (the missed call notification opens it too). */
    private fun getDefaultTab(): Int = visibleTabs(config.showTabs).indexOf(TAB_CALL_HISTORY).coerceAtLeast(0)

    private fun launchDialpad(number: String = "", openingHoldToken: String? = null) {
        Intent(applicationContext, DialpadActivity::class.java).apply {
            if (canReorderDialpad(this@MainActivity)) addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            if (number.isNotEmpty()) {
                action = Intent.ACTION_DIAL
                data = Uri.fromParts("tel", number, null)
            }
            if (openingHoldToken != null) putExtra(DialpadOpeningHandoff.EXTRA_TOKEN, openingHoldToken)
            startActivity(this)
        }
    }

    /** The call history first (the app starts on it), the contacts only once it's shown, so they don't slow it down. */
    fun refreshFragments() {
        // The independent consumers join one shared contact flight. Neither Contacts
        // nor keypad warm-up waits for archive I/O before starting.
        getRecentsFragment()?.refreshItems { focusListAtStart() }
        cacheContacts()
        getContactsFragment()?.refreshItems()
        if (getCurrentFragment() is FavoritesFragment) getFavoritesFragment()?.refreshItems()
        if (getRecentsFragment() == null) focusListAtStart()
    }

    /** At startup the first call (or contact) is focused, ready for the Call key. */
    /** At startup the first call is focused (ready for the Call key) as soon as the list has one. */
    private fun focusListAtStart(attemptsLeft: Int = 60) {
        if (!focusListOnStart) {
            return
        }

        val navigation = focusNavigation
        binding.root.postDelayed({
            if (!focusListOnStart || isSearchOpen || isFinishing || isDestroyed ||
                navigation != focusNavigation) {
                return@postDelayed
            }

            val fragment = getCurrentFragment()
            val list = fragment?.getListView()
            // only a row that is really laid out counts, the top bar comes back once it has the focus
            val row = if (list != null && list.isShown) list.findViewHolderForAdapterPosition(fragment.firstItemPosition())?.itemView else null
            if (row != null) {
                row.requestFocus()
                startFocusDone()
            } else if (attemptsLeft > 0) {
                focusListAtStart(attemptsLeft - 1)
            } else {
                startFocusDone()
                if (fragment?.focusContent() != true) {
                    holdFocusInEmptyTab()
                }
            }
        }, 50)
    }

    private fun startFocusDone() {
        focusListOnStart = false
        toolbarButtons.forEach { it.isFocusable = true }
        binding.viewPager.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        binding.viewPager.isFocusable = false
    }

    private fun getAllFragments(): List<MyViewPagerFragment<*>?> = visibleTabs(config.showTabs).map {
        when (it) {
            TAB_CONTACTS -> getContactsFragment()
            TAB_FAVORITES -> getFavoritesFragment()
            else -> getRecentsFragment()
        }
    }

    private fun getCurrentFragment(): MyViewPagerFragment<*>? = getAllFragments().getOrNull(binding.viewPager.currentItem)

    private fun getContactsFragment(): ContactsFragment? = findViewById(R.id.contacts_fragment)

    private fun getFavoritesFragment(): FavoritesFragment? = findViewById(R.id.favorites_fragment)

    internal fun isShowing(fragment: MyViewPagerFragment<*>) =
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && getCurrentFragment() === fragment

    private fun getRecentsFragment(): RecentsFragment? = findViewById(R.id.recents_fragment)

    private fun launchSettings() {
        hideKeyboardKeepingFocus()
        startActivity(Intent(applicationContext, SettingsActivity::class.java))
    }

    private fun showSortingDialog(showCustomSorting: Boolean) {
        ChangeSortingDialog(this, showCustomSorting) {
            getFavoritesFragment()?.refreshItems {
                if (isSearchOpen) {
                    getCurrentFragment()?.onSearchQueryChanged(getCurrentQuery())
                }
            }

            getContactsFragment()?.refreshItems {
                if (isSearchOpen) {
                    getCurrentFragment()?.onSearchQueryChanged(getCurrentQuery())
                }
            }
        }
    }

    private fun showFilterDialog() {
        FilterContactSourcesDialog(this) {
            listOf(getFavoritesFragment(), getContactsFragment(), getRecentsFragment()).forEach { fragment ->
                fragment?.refreshItems {
                    if (isSearchOpen) {
                        getCurrentFragment()?.onSearchQueryChanged(getCurrentQuery())
                    }
                }
            }
        }
    }

    fun cacheContacts() {
        val request = ++contactsCacheGeneration
        PhoneContactsIndex.load(this, this) { snapshot ->
            if (request == contactsCacheGeneration && !isFinishing && !isDestroyed) {
                callersSnapshot = snapshot
                getRecentsFragment()?.contactsLoaded(snapshot)
            }
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun refreshCallLog(event: Events.RefreshCallLog) {
        RecentsCache.invalidateCalls()
    }
}
