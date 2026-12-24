package com.shomer.phone.models

import android.content.ComponentName
import android.telecom.PhoneAccountHandle
import com.google.gson.JsonObject
import com.google.gson.JsonParser

data class PhoneAccountHandleModel(
    val packageName: String,
    val className: String,
    val id: String
) {
    fun toPhoneAccountHandle(): PhoneAccountHandle {
        return PhoneAccountHandle(
            ComponentName(packageName, className), id
        )
    }

    /** By name, not by reflection: the release build renames the fields. */
    fun toJson(): String = JsonObject().apply {
        addProperty("packageName", packageName)
        addProperty("className", className)
        addProperty("id", id)
    }.toString()

    companion object {
        /** Null for anything that is not a whole saved account. */
        fun fromJson(json: String?): PhoneAccountHandleModel? = runCatching {
            val item = JsonParser.parseString(json!!).asJsonObject
            PhoneAccountHandleModel(item.get("packageName").asString, item.get("className").asString, item.get("id").asString)
        }.getOrNull()
    }
}
