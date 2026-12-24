package com.shomer.phone.helpers

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.shomer.phone.models.SpeedDial

/** Decode strictly and preserve unrelated rows when editing or clearing a specific slot. */
internal object SpeedDialCodec {
    private const val MAX_RAW = 96 * 1024
    private const val MAX_ROWS = 240
    private val allowedSlots = MIN_SPEED_DIAL_CODE..MAX_SPEED_DIAL_CODE
    data class State(val values: ArrayList<SpeedDial>, val needsReview: Boolean)

    private fun stored(raw: String): JsonArray? = if (raw.isBlank()) JsonArray() else runCatching {
        require(raw.length <= MAX_RAW)
        JsonParser.parseString(raw).asJsonArray.also { require(it.size() <= MAX_ROWS) }
    }.getOrNull()

    private fun id(item: JsonObject): Int? = item.get("id")?.takeIf {
        it.isJsonPrimitive && it.asJsonPrimitive.isNumber
    }?.asString?.toIntOrNull()?.takeIf { it in allowedSlots }

    fun number(value: String?): String? {
        val parsed = OutgoingDialPolicy.parse(value) ?: return null
        if (parsed.network.any { it == '*' || it == '#' }) return null
        return parsed.dial
    }

    /**
     * Written by name, never through Gson's reflection: the release build renames the class's fields, so reflection
     * wrote "a" for "id" there and every save was refused as unreadable (0.1.4 and older).
     */
    private fun encodeRow(value: SpeedDial) = JsonObject().apply {
        addProperty("id", value.id)
        addProperty("number", value.number)
        addProperty("displayName", value.displayName)
        value.type?.let { addProperty("type", it) }
        value.label?.let { addProperty("label", it) }
    }

    private fun decodeRow(item: JsonObject, id: Int): SpeedDial? {
        fun field(key: String, max: Int): String? =
            item.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                ?.asString?.takeIf { it.length <= max && it.none(Char::isISOControl) }
        val raw = field("number", 512) ?: return null
        if (raw.isBlank()) return SpeedDial(id, "", "")
        val dial = number(raw) ?: return null
        val display = field("displayName", 256).orEmpty()
        val type = item.get("type")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asString?.toIntOrNull()?.takeIf { it >= 0 }
        return SpeedDial(id, dial, display, type, field("label", 128))
    }

    fun decode(raw: String): State {
        val slots = stored(raw)
        val values = linkedMapOf<Int, SpeedDial>()
        val seen = hashSetOf<Int>()
        var issue = slots == null
        slots?.forEach { value ->
            val item = value.takeIf { it.isJsonObject }?.asJsonObject
            val key = item?.let(::id)
            val parsed = if (item == null || key == null) null else decodeRow(item, key)
            if (key == null) issue = true
            else if (!seen.add(key)) {
                issue = true
                values.remove(key)
            } else if (parsed == null) issue = true
            else values[key] = parsed
        }
        return State(allowedSlots.mapTo(ArrayList()) { values[it] ?: SpeedDial(it, "", "") }, issue)
    }

    fun update(raw: String, changes: List<SpeedDial>): String? {
        if (changes.isEmpty() || changes.distinctBy { it.id }.size != changes.size) return null
        val original = stored(raw) ?: return null
        val replacementRows = changes.associate { change ->
            val obj = encodeRow(change)
            val key = id(obj) ?: return null
            val validated = decodeRow(obj, key) ?: return null
            key to validated
        }
        val next = JsonArray()
        original.forEach { item ->
            val key = item.takeIf { it.isJsonObject }?.asJsonObject?.let(::id)
            if (key == null || !replacementRows.containsKey(key)) next.add(item)
        }
        replacementRows.values.filter { it.number.isNotBlank() }.forEach { next.add(encodeRow(it)) }
        return next.toString().takeIf { it.length <= MAX_RAW && next.size() <= MAX_ROWS }
    }
}
