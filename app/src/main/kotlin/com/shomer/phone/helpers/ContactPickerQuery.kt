package com.shomer.phone.helpers

/** A search inside the already visible Speed Dial contact list; never selects a number. */
internal class ContactPickerQuery(text: String) {
    private val query = foldWhitespace(text)
    private val digits = OutgoingDialPolicy.parse(query)
        ?.takeIf { it.postDial.isEmpty() }?.network?.phoneDigits()

    /** Set for digits alone, as the keypad types them in the list: they then spell a name too (9993 = Wyze). */
    private val nameKeys = query.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        ?.map { '0' + Character.digit(it, 10) }?.joinToString("")

    /** Lower comes first: 0 for a name, 1 for a number only, null for no match. */
    fun rank(entry: ContactPickerEntry): Int? {
        if (query.isEmpty()) return 0
        if (entry.names.any { it.contains(query, ignoreCase = true) }) return 0
        if (nameKeys != null && entry.wordStarts.any { it.startsWith(nameKeys) }) return 0

        val digitQuery = digits ?: return null
        // Match only dialable network digits, not a pause/wait extension or a service code.
        return if (entry.numbers.any { it.contains(digitQuery) }) 1 else null
    }

    fun matches(displayName: String, nickname: String, storedNumbers: Sequence<String>): Boolean =
        rank(ContactPickerEntry(displayName, nickname, storedNumbers.toList())) != null
}

/** What the picker searches of one contact, worked out once and not on every key. */
internal class ContactPickerEntry(displayName: String, nickname: String, storedNumbers: List<String>) {
    val names = listOf(displayName, nickname).map(::foldWhitespace)

    val numbers by lazy(LazyThreadSafetyMode.NONE) {
        storedNumbers.mapNotNull { OutgoingDialPolicy.parse(it)?.network?.phoneDigits() }
    }

    /** The names as keypad digits, from each word's start to the end: "Wyze Imported" gives 999346767833, 46767833. */
    val wordStarts by lazy(LazyThreadSafetyMode.NONE) {
        names.flatMap { name ->
            val words = name.split(wordBreak).map(DialpadNameKeys::digits).filter { it.isNotEmpty() }
            words.indices.map { words.drop(it).joinToString("") }
        }
    }
}

private val whitespace = Regex("\\s+")
private val wordBreak = Regex("[^\\p{L}\\p{M}\\p{N}]+")

private fun foldWhitespace(value: String) = value.trim().replace(whitespace, " ")

private fun String.phoneDigits(): String? =
    removePrefix("+").takeIf { it.isNotEmpty() && it.all { digit -> digit in '0'..'9' } }
