package org.fossify.phone.helpers

import android.content.ContentProviderOperation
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
                val card = cards.getOrPut(c.getLong(0)) { Card() }
                val data1 = c.getString(2) ?: ""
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
            if (card.formatted.isBlank() && card.phones.isEmpty()) continue
            val name = card.formatted.ifBlank { card.phones.first().second }
            text.append("BEGIN:VCARD\r\nVERSION:3.0\r\n")
            text.append("FN:").append(escape(name)).append("\r\n")
            text.append("N:").append(escape(card.family)).append(';').append(escape(card.given)).append(";;;\r\n")
            card.phones.forEach { (type, number) ->
                text.append("TEL;TYPE=").append(typeName(type)).append(':').append(escape(number)).append("\r\n")
            }
            card.emails.forEach { text.append("EMAIL:").append(escape(it)).append("\r\n") }
            text.append("END:VCARD\r\n")
            count++
        }
        out.use { it.write(text.toString().toByteArray(Charsets.UTF_8)) }
        return count
    }

    /** Reads the cards in a .vcf file. */
    fun parse(input: InputStream): List<Card> {
        val raw = input.use { it.bufferedReader(Charsets.UTF_8).readText() }
        // Lines that start with a space or tab continue the line before.
        val lines = ArrayList<String>()
        raw.split("\r\n", "\n").forEach { line ->
            if ((line.startsWith(" ") || line.startsWith("\t")) && lines.isNotEmpty()) {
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
                    card?.let { if (it.formatted.isNotBlank() || it.given.isNotBlank() || it.phones.isNotEmpty()) cards += it }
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
                    if (number.isNotEmpty()) it.phones += phoneType(params) to number
                }

                "EMAIL" -> card?.let {
                    val email = unescape(value).trim()
                    if (email.isNotEmpty()) it.emails += email
                }
            }
        }
        return cards
    }

    /**
     * Adds the cards as phone contacts (no account). A card is skipped when one of its numbers is already saved.
     * Returns how many were added and how many were skipped.
     */
    fun import(context: Context, cards: List<Card>): Pair<Int, Int> {
        val known = HashSet<String>()
        context.contentResolver.query(Phone.CONTENT_URI, arrayOf(Phone.NUMBER), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                key(c.getString(0) ?: "")?.let { known += it }
            }
        }

        var added = 0
        var skipped = 0
        for (card in cards) {
            val keys = card.phones.mapNotNull { key(it.second) }
            if (keys.any { it in known }) {
                skipped++
                continue
            }

            val ops = ArrayList<ContentProviderOperation>()
            ops += ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                .build()

            val display = card.formatted.ifBlank { listOf(card.given, card.family).filter { it.isNotBlank() }.joinToString(" ") }
            ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                .withValue(StructuredName.DISPLAY_NAME, display)
                .withValue(StructuredName.GIVEN_NAME, card.given)
                .withValue(StructuredName.FAMILY_NAME, card.family)
                .build()

            card.phones.forEach { (type, number) ->
                ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                    .withValue(Phone.NUMBER, number)
                    .withValue(Phone.TYPE, type)
                    .build()
            }

            card.emails.forEach { email ->
                ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, Email.CONTENT_ITEM_TYPE)
                    .withValue(Email.ADDRESS, email)
                    .withValue(Email.TYPE, Email.TYPE_OTHER)
                    .build()
            }

            try {
                context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
                added++
                known += keys
            } catch (e: Exception) {
                skipped++
            }
        }
        return added to skipped
    }

    /** The last 9 digits of a number, so "+972 50..." and "050..." match. Null when it has too few digits. */
    private fun key(number: String): String? {
        val digits = number.filter { it.isDigit() }
        return if (digits.length < 5) null else digits.takeLast(9)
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
