package com.shomer.phone.extensions

import android.content.SharedPreferences
import android.telecom.PhoneAccountHandle
import com.shomer.phone.models.PhoneAccountHandleModel

fun SharedPreferences.Editor.putPhoneAccountHandle(
    key: String,
    parcelable: PhoneAccountHandle
): SharedPreferences.Editor {
    val componentName = parcelable.componentName
    return putString(key, PhoneAccountHandleModel(componentName.packageName, componentName.className, parcelable.id).toJson())
}

fun SharedPreferences.getPhoneAccountHandleModel(key: String, default: PhoneAccountHandleModel?): PhoneAccountHandleModel? =
    PhoneAccountHandleModel.fromJson(getString(key, null)) ?: default
