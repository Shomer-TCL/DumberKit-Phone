package com.shomer.phone.helpers

/** A suggestion only. A multi-number contact always requires a separate choice. */
internal object DialpadNumberMatch {
    fun preferredIndex(typed: String, numbers: List<String>): Int {
        // Only phone-like input can hint at a number; don't interpret dial codes as ordinary digits.
        if (typed.any { !it.isDigit() && !it.isWhitespace() && it !in "+-()." }) return -1
        val query = digits(typed)
        if (query.isEmpty()) return -1

        val choices = numbers.map(::digits)
        val exact = choices.indices.filter { choices[it] == query }
        if (exact.isNotEmpty()) return exact.singleOrNull() ?: -1

        return choices.indices.singleOrNull { choices[it].endsWith(query) } ?: -1
    }

    private fun digits(value: String): String = buildString {
        for (char in value) {
            val digit = Character.digit(char, 10)
            if (digit >= 0) append('0' + digit)
        }
    }
}
