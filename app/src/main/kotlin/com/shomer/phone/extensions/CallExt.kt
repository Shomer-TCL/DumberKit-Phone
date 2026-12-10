package com.shomer.phone.extensions

import android.annotation.SuppressLint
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
import org.fossify.commons.extensions.initiateCall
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
import com.shomer.phone.dialogs.SelectSIMDialog

fun SimpleActivity.startCallIntent(
    recipient: String,
    forceSimSelector: Boolean = false,
    onCallIntentLaunched: (() -> Unit)? = null
) {
    // an emergency number goes straight out: no SIM question
    if (isOwnDefaultDialer() && !isEmergencyNumberHere(recipient)) {
        getHandleToUse(
            intent = null,
            phoneNumber = recipient,
            forceSimSelector = forceSimSelector
        ) { handle ->
            launchOwnCallIntent(recipient, handle, onCallIntentLaunched)
        }
    } else {
        launchOwnCallIntent(recipient, null, onCallIntentLaunched)
    }
}

fun SimpleActivity.startCallWithConfirmationCheck(
    recipient: String,
    name: String,
    forceSimSelector: Boolean = false,
    onCallIntentLaunched: (() -> Unit)? = null
) {
    // an emergency number is never held up by "Confirm before calling"
    if (config.showCallConfirmation && !isEmergencyNumberHere(recipient)) {
        CallConfirmationDialog(this, name) {
            startCallIntent(recipient, forceSimSelector, onCallIntentLaunched)
        }
    } else {
        startCallIntent(recipient, forceSimSelector, onCallIntentLaunched)
    }
}

fun SimpleActivity.startCallWithConfirmationCheck(contact: Contact, onCallIntentLaunched: (() -> Unit)? = null) {
    if (config.showCallConfirmation) {
        CallConfirmationDialog(
            activity = this,
            callee = contact.getNameToDisplay()
        ) {
            initiateCall(contact) { launchOwnCallIntent(it, onCallIntentLaunched = onCallIntentLaunched) }
        }
    } else {
        initiateCall(contact) { launchOwnCallIntent(it, onCallIntentLaunched = onCallIntentLaunched) }
    }
}

fun BaseSimpleActivity.callContactWithSim(
    recipient: String,
    useMainSIM: Boolean
) {
    handlePermission(PERMISSION_READ_PHONE_STATE) {
        val wantedSimIndex = if (useMainSIM) 0 else 1
        val handle = getAvailableSIMCardLabels()
            .sortedBy { it.id }
            .getOrNull(wantedSimIndex)?.handle
        launchOwnCallIntent(recipient, handle)
    }
}

fun BaseSimpleActivity.callContactWithSimWithConfirmationCheck(
    recipient: String,
    name: String,
    useMainSIM: Boolean
) {
    if (config.showCallConfirmation) {
        CallConfirmationDialog(this, name) {
            callContactWithSim(recipient, useMainSIM)
        }
    } else {
        callContactWithSim(recipient, useMainSIM)
    }
}

// used at devices with multiple SIM cards
@SuppressLint("MissingPermission")
fun SimpleActivity.getHandleToUse(
    intent: Intent?,
    phoneNumber: String,
    forceSimSelector: Boolean = false,
    callback: (handle: PhoneAccountHandle?) -> Unit
) {
    handlePermission(PERMISSION_READ_PHONE_STATE) {
        if (it) {
            val defaultHandle =
                telecomManager.getDefaultOutgoingPhoneAccount(PhoneAccount.SCHEME_TEL)
            when {
                forceSimSelector -> showSelectSimDialog(phoneNumber, callback)
                intent?.hasExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE) == true -> {
                    callback(intent.getParcelableExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE)!!)
                }

                config.getCustomSIM(phoneNumber) != null -> {
                    callback(config.getCustomSIM(phoneNumber))
                }

                config.askSIMEveryCall -> showSelectSimDialog(phoneNumber, callback)

                config.defaultCallSIM != null && getAvailableSIMCardLabels().any { it.handle == config.defaultCallSIM } -> {
                    callback(config.defaultCallSIM)
                }

                defaultHandle != null -> callback(defaultHandle)
                else -> showSelectSimDialog(phoneNumber, callback)
            }
        }
    }
}

fun SimpleActivity.showSelectSimDialog(
    phoneNumber: String,
    callback: (handle: PhoneAccountHandle?) -> Unit
) = SelectSIMDialog(
    activity = this,
    phoneNumber = phoneNumber,
    onDismiss = {
        if (this is DialerActivity) {
            finish()
        }
    }
) { handle ->
    callback(handle)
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

/**
 * Commons' launchCallIntent() sends the call to com.shomer.phone's DialerActivity when this is the default phone app,
 * which doesn't exist under this app's own id; the same with this app's DialerActivity.
 */
fun BaseSimpleActivity.launchOwnCallIntent(
    recipient: String,
    handle: PhoneAccountHandle? = null,
    onCallIntentLaunched: (() -> Unit)? = null
) {
    handlePermission(PERMISSION_CALL_PHONE) { granted ->
        Intent(if (granted) Intent.ACTION_CALL else Intent.ACTION_DIAL).apply {
            data = Uri.fromParts("tel", recipient, null)
            if (handle != null) {
                putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
            }

            if (isOwnDefaultDialer()) {
                setClass(this@launchOwnCallIntent, DialerActivity::class.java)
            }
            if (onCallIntentLaunched == null) {
                launchActivityIntent(this)
            } else {
                try {
                    startActivity(addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    if (granted) onCallIntentLaunched()
                } catch (_: ActivityNotFoundException) {
                    toast(R.string.no_app_found)
                } catch (e: Exception) {
                    showErrorToast(e)
                }
            }
        }
    }
}
