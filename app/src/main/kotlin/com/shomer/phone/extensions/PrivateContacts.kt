package com.shomer.phone.extensions

import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import com.shomer.phone.BuildConfig

private val companionPackage = if (BuildConfig.DEBUG) "com.shomer.contacts.debug" else "com.shomer.contacts"
private val companionAuthority = "$companionPackage.contactsprovider"

internal fun Context.hasShomerContacts(): Boolean =
    packageManager.resolveContentProvider(companionAuthority, 0)?.packageName == companionPackage

/** Use the matching Shomer variant, never a generic authority or a differently signed provider. */
internal fun Context.getShomerContactsCursor(favoritesOnly: Boolean, withPhoneNumbersOnly: Boolean): Cursor? =
    runCatching {
        val provider = packageManager.resolveContentProvider(companionAuthority, 0) ?: return null
        if (provider.packageName != companionPackage ||
            packageManager.checkSignatures(packageName, provider.packageName) != PackageManager.SIGNATURE_MATCH) return null
        contentResolver.query(Uri.parse("content://$companionAuthority/contacts"), null, null,
            arrayOf(if (favoritesOnly) "1" else "0", if (withPhoneNumbersOnly) "1" else "0"), null)
    }.getOrNull()
