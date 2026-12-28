package com.shomer.phone.extensions

import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import com.shomer.phone.BuildConfig

private val companionPackage = if (BuildConfig.DEBUG) "com.shomer.contacts.debug" else "com.shomer.contacts"
private val companionAuthority = "$companionPackage.contactsprovider"

/** Exact installed variant that both owns the companion authority and trusts this signer. */
internal fun Context.verifiedShomerContactsPackage(): String? = runCatching {
    val provider = packageManager.resolveContentProvider(companionAuthority, 0) ?: return null
    companionPackage.takeIf {
        provider.packageName == it && provider.enabled && provider.exported &&
            packageManager.checkSignatures(packageName, it) == PackageManager.SIGNATURE_MATCH
    }
}.getOrNull()

internal fun Context.hasShomerContacts(): Boolean =
    packageManager.resolveContentProvider(companionAuthority, 0)?.packageName == companionPackage

/** Use the matching Shomer variant, never a generic authority or a differently signed provider. */
internal fun Context.getShomerContactsCursor(favoritesOnly: Boolean, withPhoneNumbersOnly: Boolean): Cursor? =
    runCatching {
        if (verifiedShomerContactsPackage() == null) return null
        contentResolver.query(Uri.parse("content://$companionAuthority/contacts"), null, null,
            arrayOf(if (favoritesOnly) "1" else "0", if (withPhoneNumbersOnly) "1" else "0"), null)
    }.getOrNull()

internal fun Context.shomerContactsUri(): Uri = Uri.parse("content://$companionAuthority/contacts")

/** Empty is an intentional opt-out/no rows, absence is safe, denied/error are not successful reads. */
internal enum class PrivateContactsStatus { READY, ABSENT, DENIED, ERROR }

internal data class PrivateContactsRead(
    val contacts: List<org.fossify.commons.models.contacts.Contact>,
    val status: PrivateContactsStatus,
) {
    val readable get() = status == PrivateContactsStatus.READY || status == PrivateContactsStatus.ABSENT
}

internal fun Context.readShomerPrivateContacts(favoritesOnly: Boolean = false): PrivateContactsRead {
    val empty = PrivateContactsRead(emptyList(), PrivateContactsStatus.ERROR)
    val denied = PrivateContactsRead(emptyList(), PrivateContactsStatus.DENIED)
    if (checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return denied
    val provider = runCatching { packageManager.resolveContentProvider(companionAuthority, 0) }.getOrElse { return empty }
        ?: return PrivateContactsRead(emptyList(), PrivateContactsStatus.ABSENT)
    if (provider.packageName != companionPackage || verifiedShomerContactsPackage() == null) return denied
    // The exact companion provider enforces caller UID + signature + explicit share opt-in.
    // Commons' getContacts() cannot be used: it rejects the actual com.shomer.phone package.
    return runCatching {
        val cursor = getShomerContactsCursor(favoritesOnly = favoritesOnly, withPhoneNumbersOnly = true) ?: return empty
        cursor.use {
            val result = ArrayList<org.fossify.commons.models.contacts.Contact>()
            val raw = it.getColumnIndexOrThrow("raw_id")
            val aggregate = it.getColumnIndexOrThrow("contact_id")
            val name = it.getColumnIndexOrThrow("name")
            val phones = it.getColumnIndexOrThrow("phone_numbers")
            while (it.moveToNext()) {
                check(result.size < 20_000)
                val label = it.getString(name).orEmpty()
                check(label.length <= 16_384)
                val json = it.getString(phones).orEmpty()
                check(json.length <= 65_536)
                val values = org.json.JSONArray(json)
                check(values.length() <= 256)
                val numbers = ArrayList<org.fossify.commons.models.PhoneNumber>(values.length())
                for (i in 0 until values.length()) {
                    val value = values.getJSONObject(i)
                    numbers.add(org.fossify.commons.models.PhoneNumber(
                        value.getString("value"), value.getInt("type"), value.getString("label"),
                        value.getString("normalizedNumber"), value.optBoolean("isPrimary", false)))
                }
                // No photo URI from a companion is loaded into the Phone process. Provider identity
                // is carried separately, not guessed from overlapping Android/contact IDs.
                result.add(org.fossify.commons.models.contacts.Contact(
                    id = it.getInt(raw), contactId = it.getInt(aggregate),
                    firstName = label, phoneNumbers = numbers, starred = if (favoritesOnly) 1 else 0, source = org.fossify.commons.helpers.SMT_PRIVATE))
            }
            PrivateContactsRead(result, PrivateContactsStatus.READY)
        }
    }.getOrDefault(empty)
}

/** Value proof for a private contact detail route; numeric IDs alone are never authority. */
internal data class PrivateContactOwner(
    val rawId: Int, val aggregateId: Int, val name: String, val numbers: List<Number>,
) {
    data class Number(val value: String, val normalized: String, val type: Int, val label: String, val primary: Boolean)
    fun uniqueIn(rows: List<PrivateContactOwner>): Boolean = rows.count { it == this } == 1 &&
        rows.count { it.rawId == rawId } == 1
}

internal fun org.fossify.commons.models.contacts.Contact.privateOwner() =
    PrivateContactOwner(rawId, contactId, getNameToDisplay(), phoneNumbers.map {
        PrivateContactOwner.Number(it.value, it.normalizedNumber, it.type, it.label, it.isPrimary)
    })
