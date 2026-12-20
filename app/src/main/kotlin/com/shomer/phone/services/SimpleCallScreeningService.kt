package com.shomer.phone.services

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.telecom.CallScreeningService
import org.fossify.commons.extensions.baseConfig
import com.shomer.phone.extensions.getShomerContactsCursor
import com.shomer.phone.extensions.hasShomerContacts
import org.fossify.commons.extensions.isNumberBlocked
import org.fossify.commons.helpers.ContactLookupResult
import org.fossify.commons.helpers.SimpleContactsHelper
import com.shomer.phone.extensions.isEmergencyNumberHere
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SimpleCallScreeningService : CallScreeningService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lookup = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
        ArrayBlockingQueue(2), ThreadPoolExecutor.AbortPolicy())

    override fun onScreenCall(callDetails: Call.Details) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            callDetails.callDirection != Call.Details.DIRECTION_INCOMING) return

        val completed = AtomicBoolean(false)
        val allowOnTimeout = Runnable {
            if (completed.compareAndSet(false, true)) reply(callDetails, false)
        }
        // Android owns a five-second budget. A blocked provider can never leave
        // the user waiting for our Contacts query to complete.
        mainHandler.postDelayed(allowOnTimeout, 3000)
        val submitted = runCatching {
            lookup.execute {
                val blocked = runCatching {
                    val number = callDetails.handle?.takeIf { it.scheme == "tel" }?.schemeSpecificPart
                    when {
                        number.isNullOrBlank() || isEmergencyNumberHere(number) -> false
                        isNumberBlocked(number) -> true
                        !baseConfig.blockUnknownNumbers -> false
                        checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED -> false
                        else -> getShomerContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true).use { cursor ->
                            // Failed companion reads must not silently treat private contacts as unknown.
                            (cursor != null || !hasShomerContacts()) &&
                                SimpleContactsHelper(this).existsSync(number, cursor) == ContactLookupResult.NotFound
                        }
                    }
                }.getOrDefault(false)
                mainHandler.post {
                    if (completed.compareAndSet(false, true)) {
                        mainHandler.removeCallbacks(allowOnTimeout)
                        reply(callDetails, blocked)
                    }
                }
            }
        }.isSuccess
        if (!submitted) {
            mainHandler.removeCallbacks(allowOnTimeout)
            allowOnTimeout.run()
        }
    }

    private fun reply(callDetails: Call.Details, blocked: Boolean) {
        val response = CallResponse.Builder()
            .setDisallowCall(blocked).setRejectCall(blocked)
            .setSkipCallLog(blocked).setSkipNotification(blocked).build()
        runCatching { respondToCall(callDetails, response) }
    }

    override fun onDestroy() {
        lookup.shutdownNow()
        super.onDestroy()
    }
}
