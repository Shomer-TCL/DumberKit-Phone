package com.shomer.phone.helpers

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.PhoneLookup
import android.telecom.Call
import android.telecom.TelecomManager
import com.shomer.phone.R
import com.shomer.phone.extensions.config
import com.shomer.phone.extensions.isConference
import com.shomer.phone.models.CallContact
import org.fossify.commons.extensions.formatPhoneNumber
import android.Manifest
import android.content.pm.PackageManager
import com.shomer.phone.extensions.getShomerContactsCursor
import org.fossify.commons.helpers.SMT_PRIVATE
import java.util.WeakHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal data class CallerKey(val conference: Boolean, val presentation: Int, val displayName: String, val scheme: String, val address: String)

internal fun callerKey(call: Call?): CallerKey {
    val details = call?.details
    val presentation = details?.handlePresentation ?: TelecomManager.PRESENTATION_UNKNOWN
    val handle = details?.handle?.takeIf { presentation == TelecomManager.PRESENTATION_ALLOWED }
    val name = details?.callerDisplayName.orEmpty().takeIf {
        presentation == TelecomManager.PRESENTATION_ALLOWED &&
            details?.callerDisplayNamePresentation == TelecomManager.PRESENTATION_ALLOWED
    }.orEmpty()
    return CallerKey(call.isConference(), presentation, name.safeCallerLabel(), handle?.scheme.orEmpty(),
        handle?.schemeSpecificPart.orEmpty().safeCallerLabel())
}

private fun String.safeCallerLabel(): String = filterNot { it.isISOControl() ||
    Character.getType(it) == Character.FORMAT.toInt() }.take(160)

internal fun getCallerPlaceholder(context: Context, call: Call?): CallContact = placeholder(context, callerKey(call))

private fun placeholder(context: Context, key: CallerKey): CallContact {
    if (key.conference) return CallContact(context.getString(R.string.conference), "", "", "")
    val number = if (key.scheme == "tel" && key.address.isNotBlank() && context.config.formatPhoneNumbers)
        runCatching { key.address.formatPhoneNumber() }.getOrDefault(key.address)
        else key.address
    val name = key.displayName.ifBlank { number }.ifBlank { context.getString(R.string.unknown_caller) }
    return CallContact(name, "", number, "")
}

private object Lookup {
    val main = Handler(Looper.getMainLooper())
    // Limit both threads and queued work; a slow contacts provider never delays showing an incoming call.
    val executor = ThreadPoolExecutor(1, 1, 15L, TimeUnit.SECONDS, ArrayBlockingQueue(4)).apply {
        allowCoreThreadTimeOut(true)
    }
    data class Entry(val key: CallerKey, val privateAllowed: Boolean, var completed: CallContact? = null,
                     val callbacks: MutableList<(CallContact) -> Unit> = mutableListOf())
    val calls = WeakHashMap<Call, Entry>() // Main-thread only; per-call, not a persistent identity cache.
}

internal fun getCallerDisplay(context: Context, call: Call): CallContact {
    val key = callerKey(call)
    return Lookup.calls[call]?.takeIf { it.key == key && it.privateAllowed == privateSourceAllowed(context) }
        ?.completed?.copy() ?: placeholder(context, key)
}

fun getCallContact(context: Context, call: Call?, callback: (CallContact) -> Unit) {
    val ctx = context.applicationContext
    if (Looper.myLooper() != Looper.getMainLooper()) {
        Lookup.main.post { getCallContact(ctx, call, callback) }
        return
    }
    val key = callerKey(call)
    val fallback = placeholder(ctx, key)
    if (call == null || key.conference || key.address.isBlank() ||
        key.presentation != TelecomManager.PRESENTATION_ALLOWED || key.scheme !in setOf("tel", "sip")) {
        callback(fallback)
        return
    }
    val privateAllowed = privateSourceAllowed(ctx)
    val existing = Lookup.calls[call]?.takeIf { it.key == key && it.privateAllowed == privateAllowed }
    if (existing != null) {
        val cached = existing.completed
        if (cached != null) callback(cached.copy())
        else if (existing.callbacks.size < 4) existing.callbacks.add(callback)
        else callback(fallback)
        return
    }
    val entry = Lookup.Entry(key, privateAllowed, callbacks = mutableListOf(callback))
    Lookup.calls[call] = entry
    val cancellation = CancellationSignal()
    val timeout = Runnable {
        cancellation.cancel()
        if (Lookup.calls[call] === entry && entry.completed == null)
            publish(entry, placeholder(ctx, callerKey(call)))
    }
    try {
        Lookup.executor.execute {
            val contact = lookup(ctx, key, fallback, cancellation)
                ?: if (privateAllowed && key.scheme == "tel") privateContact(ctx, key, fallback, cancellation) ?: fallback
                else fallback
            Lookup.main.post {
                Lookup.main.removeCallbacks(timeout)
                if (Lookup.calls[call] === entry && entry.completed == null) {
                    val currentKey = callerKey(call)
                    publish(entry, if (currentKey == key && privateAllowed == privateSourceAllowed(ctx))
                        contact else placeholder(ctx, currentKey))
                }
            }
        }
        Lookup.main.postDelayed(timeout, 2_500L)
    } catch (_: java.util.concurrent.RejectedExecutionException) {
        publish(entry, fallback)
    }
}

private fun publish(entry: Lookup.Entry, contact: CallContact) {
    entry.completed = contact.copy()
    val callbacks = entry.callbacks.toList()
    entry.callbacks.clear()
    callbacks.forEach { callback -> runCatching { callback(contact.copy()) } }
}

private fun lookup(context: Context, key: CallerKey, fallback: CallContact, signal: CancellationSignal): CallContact? {
    val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(key.address)).buildUpon()
        .apply { if (key.scheme == "sip") appendQueryParameter(PhoneLookup.QUERY_PARAMETER_SIP_ADDRESS, "true") }
        .build()
    return try {
        val columns = arrayOf(PhoneLookup.DISPLAY_NAME, PhoneLookup.PHOTO_THUMBNAIL_URI, PhoneLookup.TYPE, PhoneLookup.LABEL)
        context.contentResolver.query(uri, columns, null, null, null, signal)?.use {
            if (!it.moveToFirst()) return null
            val name = it.getString(0).orEmpty().safeCallerLabel().ifBlank { fallback.name }
            val photo = it.getString(1).orEmpty().takeIf { url ->
                val parsed = Uri.parse(url)
                parsed.scheme == "content" && parsed.authority == "com.android.contacts"
            }.orEmpty()
            val label = if (it.isNull(2)) "" else Phone.getTypeLabel(context.resources, it.getInt(2), it.getString(3))
                .toString().safeCallerLabel()
            CallContact(name, photo, fallback.number, label)
        }
    } catch (_: RuntimeException) {
        null
    }
}

private fun privateSourceAllowed(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
        SMT_PRIVATE !in context.config.ignoredContactSources

/** The same companion cursor used by Contacts. No unbounded materialization, photos, suffix match, or SIP fallback. */
private fun privateContact(context: Context, key: CallerKey, fallback: CallContact, signal: CancellationSignal): CallContact? =
    runCatching {
        if (signal.isCanceled || !privateSourceAllowed(context)) return null
        fun matchKey(value: String?): String? =
            missedDestination(value)?.takeIf { it.count(Char::isDigit) >= 3 }
        val wanted = matchKey(key.address) ?: return null
        context.getShomerContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)?.use { cursor ->
            val phonesColumn = cursor.getColumnIndexOrThrow("phone_numbers")
            val namesColumn = cursor.getColumnIndexOrThrow("name")
            var result: CallContact? = null
            var scanned = 0
            while (!signal.isCanceled && cursor.moveToNext()) {
                if (++scanned > 5_000) return null
                val value = cursor.getString(phonesColumn)?.takeIf { it.length <= 16_384 } ?: return null
                val phones = org.json.JSONArray(value)
                if (phones.length() > 64) return null
                val match = (0 until phones.length()).any {
                    val item = phones.optJSONObject(it) ?: return@any false
                    matchKey(item.optString("value")) == wanted || matchKey(item.optString("normalizedNumber")) == wanted
                }
                if (match) {
                    if (result != null) return null
                    val name = cursor.getString(namesColumn).orEmpty().safeCallerLabel().ifBlank { fallback.name }
                    result = CallContact(name, "", fallback.number, "")
                }
            }
            result.takeUnless { signal.isCanceled }
        }
    }.getOrNull()
