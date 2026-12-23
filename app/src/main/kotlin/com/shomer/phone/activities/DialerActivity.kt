package com.shomer.phone.activities

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import androidx.appcompat.app.AlertDialog
import com.shomer.phone.R
import com.shomer.phone.dialogs.SelectSIMDialog
import com.shomer.phone.extensions.config
import com.shomer.phone.extensions.getAvailableSIMCardLabels
import com.shomer.phone.extensions.isEmergencyNumberHere
import com.shomer.phone.extensions.isOwnDefaultDialer
import com.shomer.phone.extensions.parseTelPrefill
import com.shomer.phone.helpers.OutgoingCallRequest
import com.shomer.phone.helpers.OutgoingDialPolicy
import org.fossify.commons.extensions.getBlockedNumbers
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.isNumberBlocked
import org.fossify.commons.extensions.telecomManager
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.PERMISSION_CALL_PHONE
import org.fossify.commons.helpers.PERMISSION_READ_PHONE_STATE
import java.util.Locale

/** App-internal activity. An external ACTION_DIAL never reaches this transport. */
class DialerActivity : SimpleActivity() {
    private var submitted = false
    private var stopped = false
    private var selection: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            // Never replay an interrupted/stale placement or an already submitted request.
            finish()
            return
        }
        val number = parseTelPrefill(intent.data) ?: return fail(R.string.port_invalid_dial_number)
        if (intent.action != ACTION_PLACE_PRIVATE) { finish(); return }
        val token = intent.getStringExtra(OutgoingCallRequest.EXTRA_TOKEN)
        val request = token?.let { OutgoingCallRequest.claim(it, number.dial) } ?: run { finish(); return }
        window.decorView.post {
            if (current()) begin(number, request)
        }
    }

    override fun onStop() {
        stopped = true
        selection?.dismiss()
        if (!submitted) finish()
        super.onStop()
    }

    private fun current() = !submitted && !stopped && !isFinishing && !isDestroyed

    private fun begin(number: OutgoingDialPolicy.Number, request: OutgoingCallRequest.Request) {
        val emergency = isEmergencyNumberHere(number.network)
        if (!isOwnDefaultDialer()) {
            if (!emergency && request.mode != OutgoingDialPolicy.Mode.AUTOMATIC)
                return fail(R.string.port_call_choose_requires_default)
            return showInSystemDialer(number, emergency)
        }
        handlePermission(PERMISSION_CALL_PHONE) callPermission@{ canCall ->
            if (!current()) return@callPermission
            if (!canCall) {
                if (emergency) showInSystemDialer(number, true)
                else fail(R.string.port_call_permission_needed)
                return@callPermission
            }
            if (emergency) {
                submit(number, request, handle = null, emergency = true)
            } else {
                choose(number, request)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun choose(number: OutgoingDialPolicy.Number, request: OutgoingCallRequest.Request) {
        handlePermission(PERMISSION_READ_PHONE_STATE) readPermission@{ allowed ->
            if (!current()) return@readPermission
            if (!allowed) {
                fail(R.string.port_call_sim_permission_needed)
                return@readPermission
            }
            try {
                val choices = getAvailableSIMCardLabels()
                val handles = choices.map { it.handle }
                val remembered = config.getCustomSIM(number.network)
                val appDefault = config.defaultCallSIM
                val system = telecomManager.getDefaultOutgoingPhoneAccount(PhoneAccount.SCHEME_TEL)
                val result = OutgoingDialPolicy.resolve(handles, request.mode, request.handle,
                    remembered, appDefault, system, config.askSIMEveryCall)
                when (result.action) {
                    OutgoingDialPolicy.Action.NONE -> fail(R.string.port_call_no_account)
                    OutgoingDialPolicy.Action.STALE -> fail(R.string.port_call_selected_account_changed)
                    OutgoingDialPolicy.Action.USE -> submit(number, request, checkNotNull(result.selected), false)
                    OutgoingDialPolicy.Action.SELECT -> {
                        selection = SelectSIMDialog(this, choices, number.dial, onCancel = { finish() }) { handle, remember ->
                            if (current()) submit(number, request, handle, emergency = false, remember = remember)
                        }.dialog
                    }
                }
            } catch (_: RuntimeException) {
                fail(R.string.port_call_request_failed)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun submit(number: OutgoingDialPolicy.Number, request: OutgoingCallRequest.Request,
        handle: PhoneAccountHandle?, emergency: Boolean, remember: Boolean = false
    ) {
        if (!current()) return
        if (!hasPermission(PERMISSION_CALL_PHONE) || !isOwnDefaultDialer()) {
            if (emergency) showInSystemDialer(number, true) else fail(R.string.port_call_permission_needed)
            return
        }
        if (!emergency && (handle == null || getAvailableSIMCardLabels().none { it.handle == handle }))
            return fail(R.string.port_call_selected_account_changed)
        val finalNumber = if (emergency) number.network else assistedNumber(number, checkNotNull(handle))
        try {
            if (!emergency) {
                val blocked = getBlockedNumbers()
                if (isNumberBlocked(number.network, blocked) ||
                    isNumberBlocked(finalNumber.substringBefore(',').substringBefore(';'), blocked)) {
                    fail(R.string.calling_blocked_number)
                    return
                }
                // The settings can change while the provider is checking block rules.
                if (!current() || !isOwnDefaultDialer() || !hasPermission(PERMISSION_CALL_PHONE) ||
                    getAvailableSIMCardLabels().none { it.handle == handle }) {
                    fail(R.string.port_call_selected_account_changed)
                    return
                }
            }
            submitted = true
            val settings = Bundle().apply {
                if (handle != null) putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
                putInt(TelecomManager.EXTRA_START_CALL_WITH_VIDEO_STATE, VideoProfile.STATE_AUDIO_ONLY)
            }
            telecomManager.placeCall(Uri.fromParts(PhoneAccount.SCHEME_TEL, finalNumber, null), settings)
        } catch (_: RuntimeException) {
            fail(R.string.port_call_request_failed)
            return
        }
        if (remember && handle != null) runCatching { config.saveCustomSIM(number.network, handle) }
        if (finalNumber != number.dial && !emergency)
            toast(getString(R.string.port_assisted_dialing_used, finalNumber))
        runCatching { request.onSubmitted?.invoke() }
        // Bring the call screen up from here, while this app is in front: the call service's own start (when
        // Telecom hands it the call) can be refused or lost, and then the dial pad stayed on screen during the call.
        runCatching { startActivity(CallActivity.getPlacedCallIntent(this)) }
        finish()
    }

    /** Only the selected account's subscription may supply a country. No global fallback. */
    private fun assistedNumber(number: OutgoingDialPolicy.Number, handle: PhoneAccountHandle): String {
        if (!config.assistedDialing || number.network.length < 7 || number.network.startsWith("00") ||
            number.network.any { it !in '0'..'9' }) return number.dial
        return runCatching {
            val line = getSystemService(TelephonyManager::class.java)?.createForPhoneAccountHandle(handle)
                ?: return@runCatching number.dial
            val home = line.simCountryIso.orEmpty().uppercase(Locale.ROOT)
            val visited = line.networkCountryIso.orEmpty().uppercase(Locale.ROOT)
            if (home.length != 2 || visited.length != 2 || home == visited) return@runCatching number.dial
            val formatted = PhoneNumberUtils.formatNumberToE164(number.network, home)
                ?: return@runCatching number.dial
            val parsed = OutgoingDialPolicy.parse(formatted) ?: return@runCatching number.dial
            if (isEmergencyNumberHere(parsed.network)) number.dial else parsed.network + number.postDial
        }.getOrDefault(number.dial)
    }

    private fun showInSystemDialer(number: OutgoingDialPolicy.Number, emergency: Boolean) {
        try {
            val data = Uri.fromParts(PhoneAccount.SCHEME_TEL, if (emergency) number.network else number.dial, null)
            val action = Intent(Intent.ACTION_DIAL, data)
            val system = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                telecomManager.systemDialerPackage?.takeIf { it.isNotBlank() && it != packageName }
            } else {
                packageManager.queryIntentActivities(action, PackageManager.MATCH_SYSTEM_ONLY or PackageManager.MATCH_DEFAULT_ONLY)
                    .mapNotNull { it.activityInfo?.packageName?.takeIf { name -> name != packageName } }
                    .distinct().singleOrNull()
            } ?: return fail(R.string.port_call_no_system_dialer)
            // A separate system app receives only a passive prefill. A new user action is needed there.
            startActivity(action.setPackage(system))
            finish()
        } catch (_: RuntimeException) {
            fail(R.string.port_call_no_system_dialer)
        }
    }

    private fun fail(label: Int) {
        if (!isFinishing && !isDestroyed) toast(label)
        finish()
    }

    companion object {
        internal const val ACTION_PLACE_PRIVATE = "com.shomer.phone.action.PLACE_PRIVATE"
    }
}
