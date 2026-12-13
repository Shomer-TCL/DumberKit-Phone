package com.shomer.phone.extensions

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import org.fossify.commons.R
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.dialogs.CallConfirmationDialog
import org.fossify.commons.dialogs.PermissionRequiredDialog
import org.fossify.commons.extensions.canUseFullScreenIntent
import org.fossify.commons.extensions.getPhoneNumberTypeText
import org.fossify.commons.extensions.launchActivityIntent
import org.fossify.commons.extensions.openFullScreenIntentSettings
import org.fossify.commons.extensions.openNotificationSettings
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.extensions.telecomManager
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.PERMISSION_CALL_PHONE
import org.fossify.commons.helpers.PERMISSION_READ_PHONE_STATE
import org.fossify.commons.models.contacts.Contact
import com.shomer.phone.BuildConfig
import com.shomer.phone.activities.DialerActivity
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.R as PhoneR
import com.shomer.phone.helpers.OutgoingCallRequest
import com.shomer.phone.helpers.OutgoingDialPolicy
import com.shomer.phone.dialogs.DpadRadioGroupDialog
import org.fossify.commons.models.RadioItem
import androidx.appcompat.app.AlertDialog

internal fun parseTelPrefill(uri: Uri?): OutgoingDialPolicy.Number? {
    if (uri == null || !uri.scheme.equals(PhoneAccount.SCHEME_TEL, ignoreCase = true) ||
        !uri.isOpaque || uri.encodedFragment != null) return null
    return OutgoingDialPolicy.parse(uri.schemeSpecificPart)
}

fun SimpleActivity.startCallIntent(
    recipient: String,
    forceSimSelector: Boolean = false,
    onCallIntentLaunched: (() -> Unit)? = null
) {
    launchOwnCallRequest(recipient,
        if (forceSimSelector) OutgoingDialPolicy.Mode.CHOOSE else OutgoingDialPolicy.Mode.AUTOMATIC,
        onSubmitted = onCallIntentLaunched)
}

fun SimpleActivity.startCallWithConfirmationCheck(
    recipient: String,
    name: String,
    forceSimSelector: Boolean = false,
    onCallIntentLaunched: (() -> Unit)? = null
) {
    val resolved = OutgoingDialPolicy.parse(recipient)
        ?: return toast(PhoneR.string.port_invalid_dial_number)
    if (config.showCallConfirmation && !isEmergencyNumberHere(resolved.network)) {
        val display = if (name.isBlank() || name == recipient) resolved.dial
            else getString(PhoneR.string.port_call_confirm_display, name, resolved.dial)
        CallConfirmationDialog(this, display) {
            startCallIntent(resolved.dial, forceSimSelector, onCallIntentLaunched)
        }
    } else {
        startCallIntent(resolved.dial, forceSimSelector, onCallIntentLaunched)
    }
}

fun SimpleActivity.startCallWithConfirmationCheck(contact: Contact, onCallIntentLaunched: (() -> Unit)? = null) {
    val name = contact.getNameToDisplay()
    chooseContactDialNumber(contact) { startCallWithConfirmationCheck(it, name, onCallIntentLaunched = onCallIntentLaunched) }
}

internal fun BaseSimpleActivity.chooseContactDialNumber(contact: Contact, selected: (String) -> Unit) {
    val choices = contact.phoneNumbers.mapNotNull { phone ->
        val value = OutgoingDialPolicy.parse(phone.value)?.dial
            ?: OutgoingDialPolicy.parse(phone.normalizedNumber)?.dial ?: return@mapNotNull null
        val type = getPhoneNumberTypeText(phone.type, phone.label)
        val display = phone.value.ifBlank { value }
        (if (type.isBlank()) display else "$display ($type)") to value
    }.distinctBy { it.second }
    when (choices.size) {
        0 -> toast(PhoneR.string.port_invalid_dial_number)
        1 -> selected(choices.single().second)
        else -> DpadRadioGroupDialog(this,
            ArrayList(choices.mapIndexed { index, (title, number) -> RadioItem(index, title, number) }),
            titleId = PhoneR.string.port_dialpad_choose_number
        ) { if (!isFinishing && !isDestroyed) selected(it as String) }
    }
}

fun BaseSimpleActivity.callContactWithSim(recipient: String, useMainSIM: Boolean) =
    callContactWithSimWithConfirmationCheck(recipient, recipient, useMainSIM)

fun BaseSimpleActivity.callContactWithSimWithConfirmationCheck(recipient: String, name: String, useMainSIM: Boolean) {
    val number = OutgoingDialPolicy.parse(recipient)
        ?: return toast(PhoneR.string.port_invalid_dial_number)
    if (isEmergencyNumberHere(number.network)) {
        launchOwnCallRequest(number.dial, OutgoingDialPolicy.Mode.AUTOMATIC)
        return
    }
    if (!isOwnDefaultDialer()) {
        toast(PhoneR.string.port_call_choose_requires_default)
        return
    }
    handlePermission(PERMISSION_READ_PHONE_STATE) { granted ->
        if (!granted || isFinishing || isDestroyed) {
            if (!granted) toast(PhoneR.string.port_call_sim_permission_needed)
            return@handlePermission
        }
        val slot = if (useMainSIM) 0 else 1
        val exact = getAvailableSIMCardLabels().singleOrNull { it.slotIndex == slot }
        if (exact == null) {
            toast(PhoneR.string.port_call_selected_account_changed)
            return@handlePermission
        }
        val place = {
            launchOwnCallRequest(number.dial, OutgoingDialPolicy.Mode.EXACT, exact.handle)
        }
        if (config.showCallConfirmation) {
            val display = if (name.isBlank() || name == recipient) number.dial
                else getString(PhoneR.string.port_call_confirm_display, name, number.dial)
            CallConfirmationDialog(this, display) { place() }
        } else place()
    }
}

/** Separate Telecom-owned chooser, bound to the candidate handles supplied by that exact call. */
internal fun SimpleActivity.showTelecomSimPicker(
    candidates: List<PhoneAccountHandle>, onChosen: (PhoneAccountHandle) -> Unit, onCancel: () -> Unit
): AlertDialog? {
    val choices = getAvailableSIMCardLabels().filter { it.handle in candidates }
    if (choices.isEmpty() || isFinishing || isDestroyed) return null
    var resolved = false
    return AlertDialog.Builder(this).setTitle(PhoneR.string.select_sim)
        .setItems(choices.map { it.label }.toTypedArray()) { _, which ->
            val chosen = choices.getOrNull(which)?.handle ?: return@setItems
            if (!resolved) {
                resolved = true
                if (getAvailableSIMCardLabels().any { it.handle == chosen }) onChosen(chosen) else onCancel()
            }
        }
        .setNegativeButton(android.R.string.cancel, null)
        .setOnDismissListener { if (!resolved) { resolved = true; onCancel() } }
        .show()
}

fun SimpleActivity.handleFullScreenNotificationsPermission(callback: (granted: Boolean) -> Unit) {
    handleNotificationPermission { granted ->
        if (granted) {
            if (canUseFullScreenIntent()) {
                callback(true)
            } else {
                PermissionRequiredDialog(
                    activity = this,
                    textId = R.string.allow_full_screen_notifications_incoming_calls,
                    positiveActionCallback = {
                        @SuppressLint("NewApi")
                        openSettingsSafely { openFullScreenIntentSettings(BuildConfig.APPLICATION_ID) }
                    },
                    negativeActionCallback = {
                        callback(false)
                    }
                )
            }
        } else {
            PermissionRequiredDialog(
                activity = this,
                textId = R.string.allow_notifications_incoming_calls,
                positiveActionCallback = {
                    openSettingsSafely { openNotificationSettings() }
                },
                negativeActionCallback = {
                    callback(false)
                }
            )
        }
    }
}

fun BaseSimpleActivity.launchOwnCallIntent(
    recipient: String, handle: PhoneAccountHandle? = null, onCallIntentLaunched: (() -> Unit)? = null
) = launchOwnCallRequest(recipient, if (handle == null) OutgoingDialPolicy.Mode.AUTOMATIC else OutgoingDialPolicy.Mode.EXACT,
    handle, onCallIntentLaunched)

internal fun BaseSimpleActivity.launchOwnCallRequest(
    recipient: String, mode: OutgoingDialPolicy.Mode, handle: PhoneAccountHandle? = null,
    onSubmitted: (() -> Unit)? = null
) {
    if (isFinishing || isDestroyed) return
    val number = OutgoingDialPolicy.parse(recipient)
        ?: return toast(PhoneR.string.port_invalid_dial_number)
    val request = OutgoingCallRequest.Request(number.dial, mode, handle, onSubmitted)
    val token = OutgoingCallRequest.offer(request)
    try {
        startActivity(Intent(DialerActivity.ACTION_PLACE_PRIVATE, Uri.fromParts(PhoneAccount.SCHEME_TEL, number.dial, null))
            .setClass(this, DialerActivity::class.java).putExtra(OutgoingCallRequest.EXTRA_TOKEN, token))
    } catch (_: Exception) {
        OutgoingCallRequest.cancel(token)
        toast(PhoneR.string.port_call_request_failed)
    }
}
