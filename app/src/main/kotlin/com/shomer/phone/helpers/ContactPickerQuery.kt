package com.shomer.phone.helpers

/** A search inside the already visible Speed Dial contact list; never selects a number. */
internal class ContactPickerQuery(text: String) {
    private val query = foldWhitespace(text)
    private val digits = OutgoingDialPolicy.parse(query)
        ?.takeIf { it.postDial.isEmpty() }?.network?.phoneDigits()

    fun matches(displayName: String, nickname: String, storedNumbers: Sequence<String>): Boolean {
        if (query.isEmpty()) return true
        if (foldWhitespace(displayName).contains(query, ignoreCase = true) ||
            foldWhitespace(nickname).contains(query, ignoreCase = true)) return true

        val digitQuery = digits ?: return false
        return storedNumbers.any { value ->
            // Match only dialable network digits, not a pause/wait extension or a service code.
            OutgoingDialPolicy.parse(value)?.network?.phoneDigits()?.contains(digitQuery) == true
        }
    }

    companion object {
        private val whitespace = Regex("\\s+")
        private fun foldWhitespace(value: String) = value.trim().replace(whitespace, " ")
        private fun String.phoneDigits(): String? =
            removePrefix("+").takeIf { it.isNotEmpty() && it.all { digit -> digit in '0'..'9' } }
    }
}
