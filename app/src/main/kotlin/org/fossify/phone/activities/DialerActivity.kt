package org.fossify.phone.activities

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import android.widget.Toast
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.REQUEST_CODE_SET_DEFAULT_DIALER
import org.fossify.phone.R
import org.fossify.phone.extensions.config
import org.fossify.phone.extensions.isOwnDefaultDialer
import org.fossify.phone.extensions.getHandleToUse
import org.fossify.phone.extensions.isEmergencyNumberHere

class DialerActivity : SimpleActivity() {
    private var callNumber: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (intent.action == Intent.ACTION_CALL && intent.data != null) {
            callNumber = intent.data

            // make sure Simple Dialer is the default Phone app before initiating an outgoing call
            if (!isOwnDefaultDialer()) {
                if (!askToBeDefaultDialer()) {
                    // no "default phone app" screen to wait for: hand the number to the system instead of hanging here
                    callWithSystemDialer()
                }
            } else {
                initOutgoingCall()
            }
        } else {
            toast(R.string.unknown_error_occurred)
            finish()
        }
    }

    private fun callWithSystemDialer() {
        try {
            startActivity(Intent(Intent.ACTION_DIAL, callNumber))
        } catch (ignored: Exception) {
            toast(R.string.unknown_error_occurred)
        }
        finish()
    }

    @SuppressLint("MissingPermission")
    private fun initOutgoingCall() {
        try {
            // emergency numbers always go through: no block, no SIM question, the number exactly as dialled
            if (isEmergencyNumberHere(callNumber?.schemeSpecificPart)) {
                Bundle().apply {
                    putBoolean(TelecomManager.EXTRA_START_CALL_WITH_VIDEO_STATE, false)
                    telecomManager.placeCall(callNumber, this)
                }
                finish()
                return
            }

            if (isNumberBlocked(callNumber.toString().replace("tel:", ""), getBlockedNumbers())) {
                toast(R.string.calling_blocked_number)
                finish()
                return
            }

            applyAssistedDialing()
            getHandleToUse(intent, callNumber.toString()) { handle ->
                if (handle != null) {
                    Bundle().apply {
                        putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
                        putBoolean(TelecomManager.EXTRA_START_CALL_WITH_VIDEO_STATE, false)
                        putBoolean(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, false)
                        telecomManager.placeCall(callNumber, this)
                    }
                }
                finish()
            }
        } catch (e: Exception) {
            showErrorToast(e)
            finish()
        }
    }

    /** Abroad (the network's country isn't the SIM's), a number without a country code gets the SIM country's code. */
    private fun applyAssistedDialing() {
        if (!config.assistedDialing) {
            return
        }

        try {
            val number = callNumber?.schemeSpecificPart ?: return
            val telephony = getSystemService(TELEPHONY_SERVICE) as TelephonyManager
            val home = telephony.simCountryIso.orEmpty().uppercase()
            val network = telephony.networkCountryIso.orEmpty().uppercase()
            if (home.isEmpty() || network.isEmpty() || home == network) {
                return
            }

            val digits = PhoneNumberUtils.stripSeparators(number)
            if (digits.isEmpty() || digits.startsWith("+") || digits.startsWith("00") || digits.startsWith("*") || digits.startsWith("#")) {
                return
            }
            @Suppress("DEPRECATION")
            if (PhoneNumberUtils.isEmergencyNumber(digits)) {
                return
            }

            val international = PhoneNumberUtils.formatNumberToE164(digits, home) ?: return
            callNumber = Uri.fromParts("tel", international, null)
            toast(getString(R.string.port_assisted_dialing_used, international))
        } catch (ignored: Exception) {
            // anything odd: the number goes as it was dialled
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, resultData: Intent?) {
        super.onActivityResult(requestCode, resultCode, resultData)
        if (requestCode == REQUEST_CODE_SET_DEFAULT_DIALER) {
            if (!isOwnDefaultDialer()) {
                try {
                    hideKeyboard()
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                        startActivity(this)
                    }
                    toast(R.string.default_phone_app_prompt, Toast.LENGTH_LONG)
                } catch (ignored: Exception) {
                }
                finish()
            } else {
                initOutgoingCall()
            }
        }
    }
}
