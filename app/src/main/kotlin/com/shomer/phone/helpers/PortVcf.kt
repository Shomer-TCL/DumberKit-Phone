package com.shomer.phone.helpers

import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.Context
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import java.io.InputStream
import java.io.OutputStream

/**
 * A small vCard 3.0 writer and reader for the phone's contacts: names, phone numbers and email addresses.
 * Other fields (photos, addresses, birthdays) are left out on export and skipped on import.
 */
object PortVcf {
    private const val MAX_CARDS = 10_000
    private const val MAX_BYTES = 6 * 1024 * 1024
    private const val MAX_LINE = 8_192
    private const val MAX_VALUES = 64

    class Card(
        var formatted: String = "",
        var given: String = "",
        var family: String = "",
        val phones: ArrayList<Pair<Int, String>> = ArrayList(),
        val emails: ArrayList<String> = ArrayList()
    )

    /** Writes every contact on the phone; returns how many were written. */
    fun export(context: Context, out: OutputStream): Int {
        val cards = LinkedHashMap<Long, Card>()
        val projection = arrayOf(
            ContactsContract.Data.CONTACT_ID, ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1,
            ContactsContract.Data.DATA2, ContactsContract.Data.DATA3
        )
        val selection = ContactsContract.Data.MIMETYPE + " IN (?,?,?)"
        val args = arrayOf(StructuredName.CONTENT_ITEM_TYPE, Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE)
        context.contentResolver.query(ContactsContract.Data.CONTENT_URI, projection, selection, args, null)?.use { c ->
            while (c.moveToNext()) {
                val card = cards.getOrPut(c.getLong(0)) {
                    if (cards.size >= MAX_CARDS) throw PortFiles.FileTooLarge()
                    Card()
                }
                val data1 = c.getString(2).orEmpty()
                if (data1.length > MAX_LINE) throw PortFiles.FileTooLarge()
                if (card.phones.size + card.emails.size >= MAX_VALUES) throw PortFiles.FileTooLarge()
                when (c.getString(1)) {
                    StructuredName.CONTENT_ITEM_TYPE -> {
                        card.formatted = data1
                        card.given = c.getString(3) ?: ""
                        card.family = c.getString(4) ?: ""
                    }

                    Phone.CONTENT_ITEM_TYPE -> if (data1.isNotBlank()) card.phones += c.getInt(3) to data1
                    Email.CONTENT_ITEM_TYPE -> if (data1.isNotBlank()) card.emails += data1
                }
            }
        }

        val text = StringBuilder()
        var count = 0
        for (card in cards.values) {
            if (card.formatted.isBlank() && card.phones.isEmpty() && card.emails.isEmpty()) continue
            val name = card.formatted.ifBlank { card.phones.firstOrNull()?.second ?: card.emails.first() }
            text.clear()
            text.append("BEGIN:VCARD\r\nVERSION:3.0\r\n")
            text.append("FN:").append(escape(name)).append("\r\n")
            text.append("N:").append(escape(card.family)).append(';').append(escape(card.given)).append(";;;\r\n")
            card.phones.forEach { (type, number) ->
                text.append("TEL;TYPE=").append(typeName(type)).append(':').append(escape(number)).append("\r\n")
            }
            card.emails.forEach { text.append("EMAIL:").append(escape(it)).append("\r\n") }
            text.append("END:VCARD\r\n")
            out.write(text.toString().toByteArray(Charsets.UTF_8))
            count++
        }
        return count
    }

    /** Reads the cards in a .vcf file. */
    fun parse(input: InputStream): List<Card> {
        val raw = PortFiles.readBoundedText(input, MAX_BYTES)
        // Lines that start with a space or tab continue the line before.
        val lines = ArrayList<String>()
        raw.lineSequence().forEach { line ->
            if (line.length > MAX_LINE) throw PortFiles.FileTooLarge()
            if ((line.startsWith(" ") || line.startsWith("\t")) && lines.isNotEmpty()) {
                if (lines.last().length + line.length - 1 > MAX_LINE) throw PortFiles.FileTooLarge()
                lines[lines.size - 1] = lines.last() + line.substring(1)
            } else {
                lines += line
            }
        }

        val cards = ArrayList<Card>()
        var card: Card? = null
        for (line in lines) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val head = line.substring(0, colon)
            val value = line.substring(colon + 1)
            val key = head.substringBefore(';').substringAfterLast('.').uppercase()
            val params = head.uppercase()
            when (key) {
                "BEGIN" -> if (value.trim().equals("VCARD", true)) card = Card()
                "END" -> if (value.trim().equals("VCARD", true)) {
                    card?.let {
                        if (it.formatted.isNotBlank() || it.given.isNotBlank() || it.family.isNotBlank() ||
                            it.phones.isNotEmpty() || it.emails.isNotEmpty()) {
                            if (cards.size >= MAX_CARDS) throw PortFiles.FileTooLarge()
                            cards += it
                        }
                    }
                    card = null
                }

                "FN" -> card?.formatted = unescape(value)
                "N" -> card?.apply {
                    val parts = splitUnescaped(value)
                    family = parts.getOrElse(0) { "" }
                    given = parts.getOrElse(1) { "" }
                }

                "TEL" -> card?.let {
                    val number = unescape(value).removePrefix("tel:").trim()
                    if (it.phones.size + it.emails.size >= MAX_VALUES) throw PortFiles.FileTooLarge()
                    if (number.isNotEmpty()) it.phones += phoneType(params) to number
                }

                "EMAIL" -> card?.let {
                    val email = unescape(value).trim()
                    if (it.phones.size + it.emails.size >= MAX_VALUES) throw PortFiles.FileTooLarge()
                    if (email.isNotEmpty()) it.emails += email
                }
            }
        }
        return cards
    }

    /** Only a unique local raw contact can receive new details from a matching vCard. */
    data class ImportResult(val added: Int, val duplicates: Int, val failed: Int)
    private data class Existing(
        var name: String = "",
        val localRaw: MutableSet<Long> = mutableSetOf(),
        val phones: MutableSet<String> = mutableSetOf(),
        val emails: MutableSet<String> = mutableSetOf()
    ) {
        fun fields() = VcfIdentity.Fields(name, phones, emails)
    }

    fun import(context: Context, cards: List<Card>): ImportResult {
        require(cards.size <= MAX_CARDS)
        val localAccount = if (android.os.Build.VERSION.SDK_INT >= 36) {
            ContactsContract.RawContacts.getLocalAccountName(context) to ContactsContract.RawContacts.getLocalAccountType(context)
        } else null to null
        val (localWhere, localArgs) = CallHistoryPolicy.exactSelector(listOf(
            ContactsContract.RawContacts.ACCOUNT_NAME to localAccount.first,
            ContactsContract.RawContacts.ACCOUNT_TYPE to localAccount.second))
        val notDeletedAndLocal = "${ContactsContract.RawContacts.DELETED} = 0 AND ($localWhere)"
        val existing = LinkedHashMap<Long, Existing>()
        val byPhone = HashMap<String, MutableSet<Long>>()
        val byEmail = HashMap<String, MutableSet<Long>>()
        val byNameOnly = HashMap<String, MutableSet<Long>>()
        fun index(map: MutableMap<String, MutableSet<Long>>, key: String, id: Long) {
            map.getOrPut(key) { mutableSetOf() }.add(id)
        }
        val columns = arrayOf(ContactsContract.Data.CONTACT_ID, ContactsContract.Data.RAW_CONTACT_ID,
            ContactsContract.RawContacts.ACCOUNT_TYPE, ContactsContract.RawContacts.ACCOUNT_NAME,
            ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1)
        val selection = "${ContactsContract.Data.MIMETYPE} IN (?,?,?)"
        val kinds = arrayOf(StructuredName.CONTENT_ITEM_TYPE, Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE)
        checkNotNull(context.contentResolver.query(ContactsContract.Data.CONTENT_URI, columns, selection, kinds, null)).use { c ->
            var rows = 0
            while (c.moveToNext()) {
                if (++rows > 150_000) throw PortFiles.FileTooLarge()
                val id = c.getLong(0)
                val entry = existing.getOrPut(id) { Existing() }
                if (c.getString(2) == localAccount.second && c.getString(3) == localAccount.first) entry.localRaw.add(c.getLong(1))
                val value = c.getString(5).orEmpty()
                when (c.getString(4)) {
                    StructuredName.CONTENT_ITEM_TYPE -> if (entry.name.isBlank()) entry.name = value.trim()
                    Phone.CONTENT_ITEM_TYPE -> phoneKey(value)?.let { entry.phones.add(it); index(byPhone, it, id) }
                    Email.CONTENT_ITEM_TYPE -> emailKey(value)?.let { entry.emails.add(it); index(byEmail, it, id) }
                }
            }
        }
        existing.forEach { (id, entry) ->
            if (entry.phones.isEmpty() && entry.emails.isEmpty() && entry.name.isNotBlank()) index(byNameOnly, entry.name, id)
        }
        var added = 0
        var duplicates = 0
        var failures = 0
        var nextSyntheticContactId = -1L
        for (card in cards) {
            val display = card.formatted.ifBlank { listOf(card.given, card.family).filter { it.isNotBlank() }.joinToString(" ") }.trim()
            val numbers = card.phones.mapNotNull { item -> phoneKey(item.second)?.let { it to item } }.toMap()
            val emails = card.emails.mapNotNull { value -> emailKey(value)?.let { it to value } }.toMap()
            val fields = VcfIdentity.Fields(display, numbers.keys, emails.keys)
            val candidates = buildSet {
                numbers.keys.forEach { addAll(byPhone[it].orEmpty()) }
                emails.keys.forEach { addAll(byEmail[it].orEmpty()) }
                if (numbers.isEmpty() && emails.isEmpty()) addAll(byNameOnly[display].orEmpty())
            }.filter { existing.getValue(it).fields().overlaps(fields) }
            if (candidates.any { existing.getValue(it).fields().covers(fields) }) {
                duplicates++
                continue
            }
            val matchedId = candidates.singleOrNull()
            val known = matchedId?.let(existing::getValue)
            val rawId = known?.localRaw?.singleOrNull()
            // Do not merge fields across ambiguous contacts, across incompatible names, or into a synced account.
            if (candidates.isNotEmpty() && (rawId == null ||
                    (known?.name?.isNotBlank() == true && display.isNotBlank() && display != known.name))) {
                failures++
                continue
            }
            val ops = ArrayList<ContentProviderOperation>()
            fun data(kind: String): ContentProviderOperation.Builder =
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValue(ContactsContract.Data.MIMETYPE, kind)
                    .apply {
                        if (rawId == null) withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        else withValue(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                    }
            if (rawId == null) {
                ops += ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, localAccount.second)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, localAccount.first)
                    .build()
                // An OEM may choose a default account for an insert without an explicit account.
                // Ensure the result really is local in the same atomic batch, before adding data.
                ops += ContentProviderOperation.newAssertQuery(ContactsContract.RawContacts.CONTENT_URI)
                    .withSelection("${ContactsContract.RawContacts._ID} = ? AND ($notDeletedAndLocal)",
                        arrayOf("", *localArgs))
                    .withSelectionBackReference(0, 0)
                    .withExpectedCount(1)
                    .build()
                ops += data(StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(StructuredName.DISPLAY_NAME, display)
                    .withValue(StructuredName.GIVEN_NAME, card.given)
                    .withValue(StructuredName.FAMILY_NAME, card.family)
                    .build()
            } else {
                ops += ContentProviderOperation.newAssertQuery(ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, rawId))
                    .withSelection(notDeletedAndLocal, localArgs)
                    .withExpectedCount(1)
                    .build()
            }
            numbers.filterKeys { known?.phones?.contains(it) != true }.values.forEach { (type, number) ->
                ops += data(Phone.CONTENT_ITEM_TYPE).withValue(Phone.NUMBER, number).withValue(Phone.TYPE, type).build()
            }
            emails.filterKeys { known?.emails?.contains(it) != true }.values.forEach { email ->
                ops += data(Email.CONTENT_ITEM_TYPE).withValue(Email.ADDRESS, email).withValue(Email.TYPE, Email.TYPE_OTHER).build()
            }
            if (ops.isEmpty()) {
                duplicates++
                continue
            }
            try {
                val rows = context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
                check(rows.size == ops.size && rows.withIndex().all { (position, result) ->
                    if (position == (if (rawId != null) 0 else 1)) result.count == 1 else result.uri != null
                })
                val id = matchedId ?: nextSyntheticContactId--
                val entry = known ?: Existing(display).also {
                    it.localRaw.add(ContentUris.parseId(rows.first().uri!!))
                    existing[id] = it
                    if (numbers.isEmpty() && emails.isEmpty() && display.isNotBlank()) index(byNameOnly, display, id)
                }
                added++
                entry.phones += numbers.keys
                entry.emails += emails.keys
                numbers.keys.forEach { index(byPhone, it, id) }
                emails.keys.forEach { index(byEmail, it, id) }
            } catch (_: Exception) {
                failures++
            }
        }
        return ImportResult(added, duplicates, failures)
    }

    /** Match full numbers, not country/area-code suffixes that may belong to someone else. */
    private fun phoneKey(number: String): String? {
        val value = number.trim()
        return value.filter { it == '+' || it.isDigit() || it in ",;*#" }
            .takeIf { it.count(Char::isDigit) >= 3 } ?: value.takeIf(String::isNotBlank)
    }

    private fun emailKey(email: String): String? {
        val value = email.trim()
        val at = value.lastIndexOf('@')
        if (at <= 0 || at == value.lastIndex) return value.takeIf(String::isNotBlank)
        return value.substring(0, at + 1) + value.substring(at + 1).lowercase(java.util.Locale.ROOT)
    }

    private fun typeName(type: Int): String = when (type) {
        Phone.TYPE_HOME -> "HOME"
        Phone.TYPE_WORK -> "WORK"
        Phone.TYPE_MOBILE -> "CELL"
        else -> "VOICE"
    }

    private fun phoneType(params: String): Int = when {
        params.contains("CELL") -> Phone.TYPE_MOBILE
        params.contains("HOME") -> Phone.TYPE_HOME
        params.contains("WORK") -> Phone.TYPE_WORK
        else -> Phone.TYPE_OTHER
    }

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace(",", "\\,").replace(";", "\\;").replace("\r\n", "\\n").replace("\n", "\\n")

    private fun unescape(value: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '\\' && i + 1 < value.length) {
                val next = value[i + 1]
                out.append(if (next == 'n' || next == 'N') '\n' else next)
                i += 2
            } else {
                out.append(ch)
                i++
            }
        }
        return out.toString()
    }

    /** Splits a structured value on ';' that is not escaped, then unescapes each part. */
    private fun splitUnescaped(value: String): List<String> {
        val parts = ArrayList<String>()
        val current = StringBuilder()
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '\\' && i + 1 < value.length) {
                current.append(ch).append(value[i + 1])
                i += 2
                continue
            }
            if (ch == ';') {
                parts += unescape(current.toString())
                current.clear()
            } else {
                current.append(ch)
            }
            i++
        }
        parts += unescape(current.toString())
        return parts
    }
}
