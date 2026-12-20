package com.shomer.phone.activities

import com.shomer.phone.dpad.pageStep
import android.view.KeyEvent
import org.fossify.commons.helpers.APP_ICON_IDS
import org.fossify.commons.helpers.APP_LAUNCHER_NAME

import com.shomer.phone.extensions.hasProximitySensor

import org.fossify.commons.extensions.beGone

import com.shomer.phone.helpers.dpadCompactTopBar
import com.shomer.phone.helpers.applyTouchInputSetting
import com.shomer.phone.receivers.ScreenOffAdminReceiver
import com.shomer.phone.extensions.requestScreenOffAdmin
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.os.Build
import android.provider.Settings
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.helpers.isSPlus

import com.shomer.phone.helpers.applyDpadFocusHighlight

import android.view.ViewGroup

import android.view.View

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import kotlinx.serialization.json.Json
import org.fossify.commons.dialogs.ChangeDateTimeFormatDialog
import com.shomer.phone.dialogs.DpadRadioGroupDialog
import com.shomer.phone.dialogs.BlockedNumbersDialog
import com.shomer.phone.dialogs.RecordingsDialog
import com.shomer.phone.dialogs.VoicemailDialog
import com.shomer.phone.helpers.*
import org.fossify.commons.helpers.PERMISSION_RECORD_AUDIO
import org.fossify.commons.helpers.PERMISSION_READ_CALL_LOG
import org.fossify.commons.helpers.PERMISSION_READ_CONTACTS
import org.fossify.commons.helpers.PERMISSION_WRITE_CONTACTS
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.getCurrentFormattedDateTime
import org.fossify.commons.extensions.getFontSizeText
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.FONT_SIZE_EXTRA_LARGE
import org.fossify.commons.helpers.FONT_SIZE_LARGE
import org.fossify.commons.helpers.FONT_SIZE_MEDIUM
import org.fossify.commons.helpers.FONT_SIZE_SMALL
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.commons.helpers.ON_CLICK_CALL_CONTACT
import org.fossify.commons.helpers.ON_CLICK_VIEW_CONTACT
import org.fossify.commons.helpers.TAB_CALL_HISTORY
import org.fossify.commons.helpers.TAB_CONTACTS
import org.fossify.commons.helpers.TAB_FAVORITES
import org.fossify.commons.helpers.TAB_LAST_USED
import org.fossify.commons.helpers.isNougatPlus
import org.fossify.commons.helpers.isQPlus
import org.fossify.commons.helpers.isTiramisuPlus
import org.fossify.commons.models.RadioItem
import com.shomer.phone.R
import com.shomer.phone.databinding.ActivitySettingsBinding
import com.shomer.phone.dialogs.ExportCallHistoryDialog
import com.shomer.phone.dialogs.ManageVisibleTabsDialog
import com.shomer.phone.extensions.canLaunchAccountsConfiguration
import com.shomer.phone.extensions.config
import com.shomer.phone.extensions.getAvailableSIMCardLabels
import com.shomer.phone.extensions.launchAccountsConfiguration
import com.shomer.phone.extensions.isOwnDefaultDialer
import com.shomer.phone.extensions.openSettingsSafely
import com.shomer.phone.helpers.RecentsHelper
import com.shomer.phone.models.RecentCall
import java.util.Locale
import kotlin.system.exitProcess

class SettingsActivity : SimpleActivity() {
    companion object {
        private const val CALL_HISTORY_FILE_TYPE = "application/json"
        private const val CONTACTS_FILE_TYPE = "text/x-vcard"
    }

    private val binding by viewBinding(ActivitySettingsBinding::inflate)
    private val importLookup = ImportLookupOwner<AlertDialog>()
    override val okClicksOnRelease = true

    // up/down: the next row if it's near, else the page scrolls a fixed step
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (binding.settingsNestedScrollview.pageStep(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        setupOptionsMenu()
        refreshMenuItems()

        binding.apply {
            // a margin, not padding: Android's scroll views ignore their padding when they scroll to the focused row, the
            // last rows ended up under the navigation bar
            setupEdgeToEdge(moveBottomSystem = listOf(settingsNestedScrollview))
            setupMaterialScrollListener(binding.settingsNestedScrollview, binding.settingsAppbar)
        }
    }

    override fun onPause() {
        importLookup.cancel()?.dismiss()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        setupTopAppBar(binding.settingsAppbar, NavigationIcon.Arrow)

        setupPhoneReadiness()
        setupCustomizeColors()
        setupUseEnglish()
        setupLanguage()
        setupManageBlockedNumbers()
        setupManageSpeedDial()
        setupQuickReplies()
        setupCallSIM()
        setupAssistedDialing()
        setupAnswerWith()
        setupFlip()
        setupRecording()
        setupVoicemail()
        setupChangeDateTimeFormat()
        setupFontSize()
        setupManageShownTabs()
        setupDefaultTab()
        setupOnContactClick()
        setupDialPadOpen()
        setupGroupSubsequentCalls()
        setupStartNameWithSurname()
        setupTouchInput()
        setupScreenOff()
        setupFormatPhoneNumbers()
        setupDialpadVibrations()
        setupDialpadNumbers()
        setupDialpadBeeps()
        setupShowCallConfirmation()
        setupDisableProximitySensor()
        setupDisableSwipeToAnswer()
        setupAlwaysShowFullscreen()
        setupCallsExport()
        setupCallsImport()
        setupContactsExport()
        setupContactsImport()
        setupForKeys()
        updateTextColors(binding.settingsHolder)

        binding.apply {
            arrayOf(
                settingsPhoneReadinessLabel,
                settingsColorCustomizationSectionLabel,
                settingsGeneralSettingsLabel,
                settingsStartupLabel,
                settingsCallsLabel,
                settingsDialpadSectionLabel,
                settingsMigrationSectionLabel
            ).forEach {
                it.setTextColor(getProperPrimaryColor())
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        updateMenuItemColors(menu)
        return super.onCreateOptionsMenu(menu)
    }

    private fun setupOptionsMenu() {
        binding.settingsToolbar.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                R.id.calling_accounts -> launchAccountsConfiguration()
                else -> return@setOnMenuItemClickListener false
            }
            return@setOnMenuItemClickListener true
        }
    }

    private fun refreshMenuItems() {
        binding.settingsToolbar.menu.apply {
            findItem(R.id.calling_accounts).isVisible = canLaunchAccountsConfiguration()
        }
    }

    private fun setupPhoneReadiness(): ActivitySettingsBinding = binding.apply {
        val activity = this@SettingsActivity
        val packageUri = Uri.fromParts("package", packageName, null)
        val notificationManager = getSystemService(NotificationManager::class.java)
        // Channels are created on demand. An absent channel has not been switched off.
        val blockedChannel = listOf("simple_dialer_call_high_priority", "simple_dialer_call").firstOrNull {
            notificationManager?.getNotificationChannel(it)?.importance == NotificationManager.IMPORTANCE_NONE
        }
        val notificationsAllowed = notificationManager?.areNotificationsEnabled() == true
        val fullScreenAllowed = Build.VERSION.SDK_INT < 34 || notificationManager?.canUseFullScreenIntent() == true

        settingsDefaultDialerAccess.setText(if (activity.isOwnDefaultDialer()) R.string.port_readiness_default_set else R.string.port_readiness_default_not_set)
        settingsDefaultDialerAccessHolder.setOnClickListener {
            if (!activity.isOwnDefaultDialer()) {
                askToBeDefaultDialer()
            } else {
                openSettingsSafely { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
            }
        }

        settingsNotificationAccess.setText(when {
            !notificationsAllowed -> R.string.port_readiness_notifications_off
            blockedChannel != null -> R.string.port_readiness_channel_off
            !fullScreenAllowed -> R.string.port_readiness_fullscreen_off
            else -> R.string.port_readiness_notifications_ready
        })
        settingsNotificationAccessHolder.setOnClickListener {
            val intent = when {
                notificationsAllowed && blockedChannel != null -> Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, blockedChannel)
                notificationsAllowed && Build.VERSION.SDK_INT >= 34 && !fullScreenAllowed ->
                    Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, packageUri)
                else -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            }.putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            openSettingsSafely { startActivity(intent) }
        }

        fun bindPermission(label: android.widget.TextView, row: View, permission: Int, blockedLabel: Int) {
            val enabled = hasPermission(permission)
            label.setText(if (enabled) R.string.port_readiness_permission_allowed else blockedLabel)
            row.setOnClickListener {
                if (enabled) {
                    openSettingsSafely { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)) }
                } else {
                    handlePermission(permission) { granted ->
                        if (granted) setupPhoneReadiness()
                        else openSettingsSafely { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)) }
                    }
                }
            }
        }

        bindPermission(settingsContactsAccess, settingsContactsAccessHolder, PERMISSION_READ_CONTACTS, R.string.port_readiness_contacts_denied)
        bindPermission(settingsHistoryAccess, settingsHistoryAccessHolder, PERMISSION_READ_CALL_LOG, R.string.port_readiness_history_denied)

        settingsOverlayAccessHolder.beVisibleIf(OuterCallScreen.hasOuterDisplay(activity))
        settingsOverlayAccess.setText(if (Settings.canDrawOverlays(activity)) R.string.port_readiness_permission_allowed else R.string.port_readiness_overlay_off)
        settingsOverlayAccessHolder.setOnClickListener {
            openSettingsSafely { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri)) }
        }
    }

    private fun setupCustomizeColors() {
        binding.settingsColorCustomizationHolder.setOnClickListener {
            openColorCustomization()
        }
    }

    private fun setupUseEnglish() {
        binding.apply {
            settingsUseEnglishHolder.beVisibleIf((config.wasUseEnglishToggled || Locale.getDefault().language != "en") && !isTiramisuPlus())
            settingsUseEnglish.isChecked = config.useEnglish
            settingsUseEnglishHolder.setOnClickListener {
                settingsUseEnglish.toggle()
                config.useEnglish = settingsUseEnglish.isChecked
                exitProcess(0)
            }
        }
    }

    private fun setupLanguage() {
        binding.apply {
            settingsLanguage.text = Locale.getDefault().displayLanguage
            settingsLanguageHolder.beVisibleIf(isTiramisuPlus())
            settingsLanguageHolder.setOnClickListener {
                launchChangeAppLanguageIntent()
            }
        }
    }

    private fun setupManageBlockedNumbers() {
        binding.apply {
            settingsManageBlockedNumbersLabel.setText(R.string.manage_blocked_numbers)
            settingsManageBlockedNumbersHolder.beVisibleIf(isNougatPlus())
            settingsManageBlockedNumbersHolder.setOnClickListener {
                BlockedNumbersDialog(this@SettingsActivity)
            }
        }
    }

    private fun setupManageSpeedDial() {
        binding.settingsManageSpeedDialHolder.setOnClickListener {
            Intent(this, ManageSpeedDialActivity::class.java).apply {
                startActivity(this)
            }
        }
    }

    private fun setupQuickReplies() {
        binding.settingsQuickRepliesHolder.setOnClickListener {
            com.shomer.phone.dialogs.EditQuickRepliesDialog(this)
        }
    }

    private fun setupChangeDateTimeFormat() {
        binding.settingsChangeDateTimeFormatHolder.setOnClickListener {
            ChangeDateTimeFormatDialog(this) {}
        }
    }

    private fun setupAssistedDialing() {
        binding.apply {
            settingsAssistedDialing.isChecked = config.assistedDialing
            settingsAssistedDialingHolder.setOnClickListener {
                settingsAssistedDialing.toggle()
                config.assistedDialing = settingsAssistedDialing.isChecked
            }
        }
    }

    private fun setupAnswerWith() {
        val items = arrayListOf(
            RadioItem(ANSWER_WITH_TALK, getString(R.string.port_answer_with_talk)),
            RadioItem(ANSWER_WITH_ANY_KEY, getString(R.string.port_answer_with_any))
        )
        binding.settingsAnswerWith.text = items.first { it.id == config.answerWith }.title
        binding.settingsAnswerWithHolder.setOnClickListener {
            DpadRadioGroupDialog(this@SettingsActivity, items, config.answerWith, R.string.port_answer_with) {
                config.answerWith = it as Int
                setupAnswerWith()
            }
        }
    }

    private fun setupFlip(): ActivitySettingsBinding = binding.apply {
        settingsFlipOpenAnswer.isChecked = config.flipOpenAnswer
        settingsFlipOpenAnswerHolder.setOnClickListener {
            settingsFlipOpenAnswer.toggle()
            config.flipOpenAnswer = settingsFlipOpenAnswer.isChecked
        }

        val items = arrayListOf(
            RadioItem(FLIP_CLOSE_END_OFF, getString(R.string.port_flip_close_end_off)),
            RadioItem(FLIP_CLOSE_END_ALWAYS, getString(R.string.port_flip_close_end_always)),
            RadioItem(FLIP_CLOSE_END_NOT_SPEAKER, getString(R.string.port_flip_close_end_not_speaker))
        )
        settingsFlipCloseEnd.text = items.firstOrNull { it.id == config.flipCloseEnd }?.title
        settingsFlipCloseEndHolder.setOnClickListener {
            DpadRadioGroupDialog(this@SettingsActivity, items, config.flipCloseEnd, R.string.port_flip_close_end) {
                config.flipCloseEnd = it as Int
                setupFlip()
            }
        }

        settingsFlipStatus.text = FlipWatcher.describe(this@SettingsActivity)
        settingsFlipStatusHolder.setOnClickListener {
            toast(FlipWatcher.describe(this@SettingsActivity))
        }

        settingsOuterScreenCaller.isChecked = config.outerScreenCaller
        settingsOuterScreenCaller.setText(R.string.phone_cover_caller_signal)
        settingsOuterScreenCallerHolder.setOnClickListener {
            settingsOuterScreenCaller.toggle()
            config.outerScreenCaller = settingsOuterScreenCaller.isChecked
        }
    }

    private fun setupRecording(): ActivitySettingsBinding = binding.apply {
        val recordingAvailable = CallRecorder.canRecordCalls(this@SettingsActivity)
        settingsShowRecordButtonHolder.beVisibleIf(recordingAvailable)
        settingsRecordEveryCallHolder.beVisibleIf(recordingAvailable)
        settingsShowRecordButton.isChecked = config.showRecordButton
        settingsShowRecordButtonHolder.setOnClickListener {
            if (!CallRecorder.canRecordCalls(this@SettingsActivity)) return@setOnClickListener
            settingsShowRecordButton.toggle()
            config.showRecordButton = settingsShowRecordButton.isChecked
        }

        settingsRecordEveryCall.isChecked = config.recordEveryCall
        settingsRecordEveryCallHolder.setOnClickListener {
            if (!CallRecorder.canRecordCalls(this@SettingsActivity)) return@setOnClickListener
            if (!settingsRecordEveryCall.isChecked) {
                // asked for here, while the screen is up: during a ringing call there is no good moment to ask
                handlePermission(PERMISSION_RECORD_AUDIO) { granted ->
                    if (granted && CallRecorder.canRecordCalls(this@SettingsActivity)) {
                        settingsRecordEveryCall.isChecked = true
                        config.recordEveryCall = true
                    } else {
                        toast(R.string.port_record_no_permission)
                    }
                }
            } else {
                settingsRecordEveryCall.isChecked = false
                config.recordEveryCall = false
            }
        }

        settingsRecordings.text = CallRecorder.describeRecordings(this@SettingsActivity)
        settingsRecordingsHolder.setOnClickListener {
            RecordingsDialog(this@SettingsActivity, onDone = { setupRecording() })
        }
    }

    private fun setupVoicemail(): ActivitySettingsBinding = binding.apply {
        settingsVoicemail.text = VisualVoicemail.describe(this@SettingsActivity)
        settingsVoicemailHolder.setOnClickListener {
            VoicemailDialog(this@SettingsActivity) { setupVoicemail() }
        }
    }

    private fun setupCallSIM() {
        val sims = getAvailableSIMCardLabels()
        binding.settingsCallSimHolder.beVisibleIf(sims.size > 1)
        if (sims.size <= 1) {
            return
        }

        val phoneDefault = 0
        val ask = -1
        val current = when {
            config.askSIMEveryCall -> ask
            else -> sims.firstOrNull { it.handle == config.defaultCallSIM }?.id ?: phoneDefault
        }
        val items = arrayListOf(RadioItem(phoneDefault, getString(R.string.port_call_sim_phone_default)), RadioItem(ask, getString(R.string.port_call_sim_ask)))
        sims.forEach { items.add(RadioItem(it.id, "${it.id} - ${it.label}")) }
        binding.settingsCallSim.text = items.first { it.id == current }.title

        binding.settingsCallSimHolder.setOnClickListener {
            DpadRadioGroupDialog(this@SettingsActivity, items, current) { picked ->
                config.askSIMEveryCall = picked == ask
                config.defaultCallSIM = sims.firstOrNull { it.id == picked }?.handle
                setupCallSIM()
            }
        }
    }

    private fun setupFontSize() {
        binding.settingsFontSize.text = getFontSizeText()
        binding.settingsFontSizeHolder.setOnClickListener {
            val items = arrayListOf(
                RadioItem(FONT_SIZE_SMALL, getString(R.string.small)),
                RadioItem(FONT_SIZE_MEDIUM, getString(R.string.medium)),
                RadioItem(FONT_SIZE_LARGE, getString(R.string.large)),
                RadioItem(FONT_SIZE_EXTRA_LARGE, getString(R.string.extra_large))
            )

            DpadRadioGroupDialog(this@SettingsActivity, items, config.fontSize) {
                config.fontSize = it as Int
                binding.settingsFontSize.text = getFontSizeText()
            }
        }
    }

    private fun setupManageShownTabs() {
        // DumberKit: no tabs to choose, only the call history
        binding.settingsManageTabsHolder.beGone()
        binding.settingsManageTabsHolder.setOnClickListener {
            ManageVisibleTabsDialog(this)
        }
    }

    private fun setupDefaultTab() {
        binding.settingsDefaultTabHolder.beGone()
        binding.settingsDefaultTab.text = getDefaultTabText()
        binding.settingsDefaultTabHolder.setOnClickListener {
            val items = arrayListOf(
                RadioItem(TAB_CONTACTS, getString(R.string.contacts_tab)),
                RadioItem(TAB_FAVORITES, getString(R.string.favorites_tab)),
                RadioItem(TAB_CALL_HISTORY, getString(R.string.call_history_tab)),
                RadioItem(TAB_LAST_USED, getString(R.string.last_used_tab))
            )

            DpadRadioGroupDialog(this@SettingsActivity, items, config.defaultTab) {
                config.defaultTab = it as Int
                binding.settingsDefaultTab.text = getDefaultTabText()
            }
        }
    }

    private fun getDefaultTabText() = getString(
        when (baseConfig.defaultTab) {
            TAB_CONTACTS -> R.string.contacts_tab
            TAB_FAVORITES -> R.string.favorites_tab
            TAB_CALL_HISTORY -> R.string.call_history_tab
            else -> R.string.last_used_tab
        }
    )

    private fun setupOnContactClick() {
        binding.settingsOnContactClick.text = getOnContactClickText()
        binding.settingsOnContactClickHolder.setOnClickListener {
            val items = arrayListOf(
                RadioItem(ON_CLICK_CALL_CONTACT, getString(org.fossify.commons.R.string.call_contact)),
                RadioItem(ON_CLICK_VIEW_CONTACT, getString(org.fossify.commons.R.string.view_contact))
            )

            DpadRadioGroupDialog(this@SettingsActivity, items, config.onContactClick) {
                config.onContactClick = it as Int
                binding.settingsOnContactClick.text = getOnContactClickText()
            }
        }
    }

    private fun getOnContactClickText() = getString(
        when (config.onContactClick) {
            ON_CLICK_CALL_CONTACT -> org.fossify.commons.R.string.call_contact
            else -> org.fossify.commons.R.string.view_contact
        }
    )

    private fun setupDialPadOpen() {
        binding.apply {
            settingsOpenDialpadAtLaunch.isChecked = config.openDialPadAtLaunch
            settingsOpenDialpadAtLaunchHolder.setOnClickListener {
                settingsOpenDialpadAtLaunch.toggle()
                config.openDialPadAtLaunch = settingsOpenDialpadAtLaunch.isChecked
            }
        }
    }

    private fun setupGroupSubsequentCalls() {
        binding.apply {
            settingsGroupSubsequentCalls.isChecked = config.groupSubsequentCalls
            settingsGroupSubsequentCallsHolder.setOnClickListener {
                settingsGroupSubsequentCalls.toggle()
                config.groupSubsequentCalls = settingsGroupSubsequentCalls.isChecked
            }
        }
    }

    /** The display off during calls needs Android's device admin (only "lock the screen"); off removes it again. */
    private fun setupScreenOff() {
        binding.apply {
            // only phones without a proximity sensor need it, the sensor turns the display off at the ear by itself
            settingsScreenOffHolder.beVisibleIf(!hasProximitySensor())
            settingsScreenOff.isChecked = ScreenOffAdminReceiver.isActive(this@SettingsActivity)
            settingsScreenOffHolder.setOnClickListener {
                if (ScreenOffAdminReceiver.isActive(this@SettingsActivity)) {
                    (getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager).removeActiveAdmin(ScreenOffAdminReceiver.component(this@SettingsActivity))
                    settingsScreenOff.isChecked = false
                } else {
                    try {
                        requestScreenOffAdmin()
                    } catch (_: ActivityNotFoundException) {
                        toast(org.fossify.commons.R.string.no_app_found)
                    } catch (e: SecurityException) {
                        showErrorToast(e)
                    }
                }
            }
        }
    }

    /** Keys only by default; touch can be allowed (e.g. on phones with a bigger touchscreen). */
    private fun setupTouchInput() {
        binding.apply {
            settingsTouchInput.isChecked = config.dpadTouchEnabled
            settingsTouchInputHolder.setOnClickListener {
                settingsTouchInput.toggle()
                config.dpadTouchEnabled = settingsTouchInput.isChecked
                applyTouchInputSetting()
            }
        }
    }

    private fun setupStartNameWithSurname() {
        binding.apply {
            settingsStartNameWithSurname.isChecked = config.startNameWithSurname
            settingsStartNameWithSurnameHolder.setOnClickListener {
                settingsStartNameWithSurname.toggle()
                config.startNameWithSurname = settingsStartNameWithSurname.isChecked
            }
        }
    }

    private fun setupFormatPhoneNumbers() {
        binding.settingsFormatPhoneNumbers.isChecked = config.formatPhoneNumbers
        binding.settingsFormatPhoneNumbersHolder.setOnClickListener {
            binding.settingsFormatPhoneNumbers.toggle()
            config.formatPhoneNumbers = binding.settingsFormatPhoneNumbers.isChecked
        }
    }

    private fun setupDialpadVibrations() {
        binding.apply {
            settingsDialpadVibration.isChecked = config.dialpadVibration
            settingsDialpadVibrationHolder.setOnClickListener {
                settingsDialpadVibration.toggle()
                config.dialpadVibration = settingsDialpadVibration.isChecked
            }
        }
    }

    private fun setupDialpadNumbers() {
        binding.apply {
            settingsHideDialpadNumbers.isChecked = config.hideDialpadNumbers
            settingsHideDialpadNumbersHolder.setOnClickListener {
                settingsHideDialpadNumbers.toggle()
                config.hideDialpadNumbers = settingsHideDialpadNumbers.isChecked
            }
        }
    }

    private fun setupDialpadBeeps() {
        binding.apply {
            settingsDialpadBeeps.isChecked = config.dialpadBeeps
            settingsDialpadBeepsHolder.setOnClickListener {
                settingsDialpadBeeps.toggle()
                config.dialpadBeeps = settingsDialpadBeeps.isChecked
            }
        }
    }

    private fun setupShowCallConfirmation() {
        binding.apply {
            settingsShowCallConfirmation.isChecked = config.showCallConfirmation
            settingsShowCallConfirmationHolder.setOnClickListener {
                settingsShowCallConfirmation.toggle()
                config.showCallConfirmation = settingsShowCallConfirmation.isChecked
            }
        }
    }

    private fun setupDisableProximitySensor() {
        binding.apply {
            settingsDisableProximitySensor.isChecked = config.disableProximitySensor
            settingsDisableProximitySensorHolder.setOnClickListener {
                settingsDisableProximitySensor.toggle()
                config.disableProximitySensor = settingsDisableProximitySensor.isChecked
            }
        }
    }

    private fun setupDisableSwipeToAnswer() {
        binding.apply {
            settingsDisableSwipeToAnswer.isChecked = config.disableSwipeToAnswer
            settingsDisableSwipeToAnswerHolder.setOnClickListener {
                settingsDisableSwipeToAnswer.toggle()
                config.disableSwipeToAnswer = settingsDisableSwipeToAnswer.isChecked
            }
        }
    }

    private fun setupAlwaysShowFullscreen() {
        binding.apply {
            settingsAlwaysShowFullscreen.isChecked = config.alwaysShowFullscreen
            settingsAlwaysShowFullscreenHolder.setOnClickListener {
                settingsAlwaysShowFullscreen.toggle()
                config.alwaysShowFullscreen = settingsAlwaysShowFullscreen.isChecked
            }
        }
    }

    /** Asks where, with Download chosen already; keys only, Back cancels. */
    private fun chooseLocation(callback: (location: Int) -> Unit) {
        val items = arrayListOf(PortFiles.LOCATION_DOWNLOAD, PortFiles.LOCATION_DOCUMENTS, PortFiles.LOCATION_APP_FOLDER)
            .mapTo(ArrayList()) { RadioItem(it, getString(PortFiles.locationNameRes(it))) }
        DpadRadioGroupDialog(this, items, PortFiles.LOCATION_DOWNLOAD, R.string.port_choose_location) {
            callback(it as Int)
        }
    }

    /** Lists the [extension] files in a chosen place, newest first, and hands back the one picked. */
    private fun chooseFile(extension: String, callback: (PortFiles.Found) -> Unit) {
        chooseLocation { location ->
            if (!isImportPickerActive()) return@chooseLocation
            val loading = getAlertDialogBuilder()
                .setTitle(R.string.port_choose_file)
                .setMessage(org.fossify.commons.R.string.loading)
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            importLookup.replace(loading)?.dismiss()
            loading.applyOwnedKeypadWindow(this)
            loading.setOnDismissListener { importLookup.dismiss(loading) }
            ensureBackgroundThread {
                val found = runCatching { PortFiles.list(this, location, extension) }.getOrNull()
                runOnUiThread {
                    val canShow = importLookup.consume(loading, loading.isShowing, isImportPickerActive())
                    if (loading.isShowing) loading.dismiss()
                    if (!canShow) return@runOnUiThread
                    if (found == null) {
                        toast(org.fossify.commons.R.string.unknown_error_occurred)
                    } else if (found.isEmpty()) {
                        toast(getString(R.string.port_no_files_found, ".$extension", getString(PortFiles.locationNameRes(location))))
                    } else {
                        val items = found.mapIndexedTo(ArrayList()) { index, file -> RadioItem(index, file.name) }
                        DpadRadioGroupDialog(this, items, 0, R.string.port_choose_file) { picked ->
                            if (isImportPickerActive()) (picked as? Int)?.let { found.getOrNull(it) }?.let(callback)
                        }
                    }
                }
            }
        }
    }

    private fun isImportPickerActive() = !isFinishing && !isDestroyed &&
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    private fun setupCallsExport() {
        binding.settingsExportCallsHolder.setOnClickListener {
            ExportCallHistoryDialog(this) { filename ->
                chooseLocation { location ->
                    toast(R.string.exporting)
                    RecentsHelper(this).getHistoryForExport { result ->
                        result.onSuccess { recents -> exportCallHistory(recents, location, PortFiles.fileName(filename, "json")) }
                        result.onFailure { error -> runOnUiThread {
                            if (error is PortFiles.FileTooLarge) toast(R.string.phone_history_export_too_many)
                            else toast(R.string.phone_history_export_unavailable)
                        } }
                    }
                }
            }
        }
    }

    private fun setupCallsImport() {
        binding.settingsImportCallsHolder.setOnClickListener {
            chooseFile("json") { file ->
                toast(R.string.importing)
                importCallHistory(file)
            }
        }
    }

    private fun setupContactsExport() {
        binding.settingsExportContactsHolder.setOnClickListener {
            handlePermission(PERMISSION_READ_CONTACTS) { granted ->
                if (!granted) return@handlePermission
                chooseLocation { location ->
                    val name = PortFiles.fileName("contacts_" + getCurrentFormattedDateTime(), "vcf")
                    val where = PortFiles.shownPath(this, location, name)
                    toast(R.string.exporting)
                    ensureBackgroundThread {
                        val result = runCatching {
                            PortFiles.writeSafely(this, location, name, CONTACTS_FILE_TYPE) { output ->
                                PortVcf.export(this, output).also { if (it == 0) throw NoExportEntries() }
                            }
                        }
                        runOnUiThread {
                            result.onSuccess { written ->
                                toast(getString(R.string.port_contacts_exported, written.result,
                                    PortFiles.shownPath(this, location, written.name)))
                            }.onFailure { error ->
                                when (error) {
                                    is NoExportEntries -> toast(R.string.no_entries_for_exporting)
                                    is PortFiles.FileTooLarge -> toast(R.string.phone_backup_too_large)
                                    else -> toast(getString(R.string.port_save_failed, where))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun setupContactsImport() {
        binding.settingsImportContactsHolder.setOnClickListener {
            handlePermission(PERMISSION_READ_CONTACTS) { readAllowed ->
                if (!readAllowed || isFinishing || isDestroyed) return@handlePermission
                importContactsWithWritePermission()
            }
        }
    }

    private fun importContactsWithWritePermission() {
        handlePermission(PERMISSION_WRITE_CONTACTS) { granted ->
            if (!granted || isFinishing || isDestroyed) return@handlePermission
            chooseFile("vcf") { file ->
                toast(R.string.importing)
                ensureBackgroundThread {
                    val result = runCatching {
                        val input = checkNotNull(PortFiles.openForRead(this, file))
                        PortVcf.import(this, PortVcf.parse(input))
                    }
                    runOnUiThread {
                        result.onSuccess { imported ->
                            if (imported.added + imported.duplicates + imported.failed == 0) {
                                toast(R.string.no_entries_for_importing)
                            } else {
                                toast(getString(R.string.phone_contacts_review_import_result,
                                    imported.added, imported.duplicates, imported.failed))
                            }
                        }.onFailure { error ->
                            toast(if (error is PortFiles.FileTooLarge) R.string.phone_backup_too_large
                                else R.string.invalid_file_format)
                        }
                    }
                }
            }
        }
    }

    private class NoExportEntries : Exception()

    private fun importCallHistory(file: PortFiles.Found) {
        ensureBackgroundThread {
            val parsed = runCatching {
                val input = checkNotNull(PortFiles.openForRead(this, file))
                val json = PortFiles.readBoundedText(input, 8 * 1024 * 1024)
                Json.decodeFromString<List<RecentCall>>(json).also {
                    if (it.size > RecentsHelper.MAX_IMPORT_CALLS) throw PortFiles.FileTooLarge()
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                parsed.onSuccess { objects ->
                    if (objects.isEmpty()) {
                        toast(R.string.no_entries_for_importing)
                    } else {
                        RecentsHelper(this).restoreRecentCalls(this, objects) { result ->
                            runOnUiThread {
                                if (result.permissionDenied) toast(R.string.phone_history_export_unavailable)
                                else toast(getString(R.string.phone_history_import_result,
                                    result.inserted, result.duplicates, result.skipped, result.failed))
                            }
                        }
                    }
                }.onFailure { error ->
                    toast(if (error is PortFiles.FileTooLarge) R.string.phone_backup_too_large
                        else R.string.invalid_file_format)
                }
            }
        }
    }

    private fun exportCallHistory(recents: List<RecentCall>, location: Int, name: String) {
        if (recents.isEmpty()) {
            runOnUiThread { toast(R.string.no_entries_for_exporting) }
            return
        }
        ensureBackgroundThread {
            val written = runCatching {
                PortFiles.writeSafely(this, location, name, CALL_HISTORY_FILE_TYPE) { output ->
                    val json = Json.encodeToString(recents).toByteArray(Charsets.UTF_8)
                    if (json.size > 8 * 1024 * 1024) throw PortFiles.FileTooLarge()
                    output.write(json)
                }
            }
            runOnUiThread {
                written.onSuccess {
                    toast(getString(R.string.port_saved_to, PortFiles.shownPath(this, location, it.name)))
                }.onFailure { error ->
                    if (error is PortFiles.FileTooLarge) toast(R.string.phone_backup_too_large)
                    else toast(getString(R.string.port_save_failed, PortFiles.shownPath(this, location, name)))
                }
            }
        }
    }

    /**
     * Keypad phones: a compact top bar, the focus frame on every row, and no rows for things
     * this app does its own way (it always starts on the call history, there's no on-screen dialpad and no swiping).
     */
    private fun setupForKeys() = binding.apply {
        dpadCompactTopBar(settingsAppbar, settingsNestedScrollview)
        settingsToolbar.menu.clear()

        listOf(
            settingsDefaultTabHolder, settingsOpenDialpadAtLaunchHolder, settingsDisableSwipeToAnswerHolder,
            settingsHideDialpadNumbersHolder, settingsPurchaseThankYouHolder
        ).forEach { it.beGone() }

        fun prepare(view: View) {
            if (view.isClickable && view.id != View.NO_ID && resources.getResourceEntryName(view.id).endsWith("_holder")) {
                view.isFocusable = true
                if (view.getTag(R.id.dpad_focus_prepared) != true) {
                    view.applyDpadFocusHighlight()
                }
                return
            }
            if (view is ViewGroup) {
                (0 until view.childCount).forEach { prepare(view.getChildAt(it)) }
            }
        }
        prepare(settingsHolder)

        // the scroll view itself never shows Android's grey focus box over the whole screen
        settingsNestedScrollview.defaultFocusHighlightEnabled = false
        // after the layout, like in DumberKit Contacts: the first row has the focus when the settings open
        settingsHolder.post {
            val focused = currentFocus
            if (focused == null || focused == settingsNestedScrollview || !focused.isShown) {
                settingsDefaultDialerAccessHolder.requestFocusFromTouch()
            }
        }
    }

    /**
     * Like Commons' startCustomizationActivity, which stops opening for apps with another package name than its own
     * (after 100 runs it only shows a "fake version" note).
     */
    private fun openColorCustomization() {
        Intent(applicationContext, org.fossify.commons.activities.CustomizationActivity::class.java).apply {
            putExtra(APP_ICON_IDS, getAppIconIDs())
            putExtra(APP_LAUNCHER_NAME, getAppLauncherName())
            startActivity(this)
        }
    }
}
