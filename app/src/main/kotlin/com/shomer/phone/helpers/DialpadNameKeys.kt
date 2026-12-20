package com.shomer.phone.helpers

import java.text.Normalizer
import java.util.Locale

internal object DialpadNameKeys {
    private val groups = mapOf(
        '2' to "abcדהו",
        '3' to "defאבג",
        '4' to "ghiמםנן",
        '5' to "jklיכךל",
        '6' to "mnoזחט",
        '7' to "pqrsרשת",
        '8' to "tuvצץק",
        '9' to "wxyzסעפף"
    )
    // Standard Russian phone mapping used by the original Dialpad. Keep
    // Hebrew and Yiddish independent of the currently selected app language.
    private val russian = listOf("абвг", "дежё", "зийк", "лмно", "рсту", "фхцч", "шщъы", "ьэюя")
        .flatMapIndexed { index, chars -> chars.map { it to '2' + index } }.toMap()
    private val letters = groups.flatMap { (digit, chars) -> chars.map { it to digit } }.toMap() + russian

    fun digits(value: String): String = buildString {
        val expanded = value.lowercase(Locale.ROOT).replace('ё', '\uE000').replace('й', '\uE001').replace("װ", "וו").replace("ױ", "וי").replace("ײ", "יי")
        for (char in Normalizer.normalize(expanded, Normalizer.Form.NFKD).lowercase(Locale.ROOT)) {
            val digit = Character.digit(char, 10)
            if (digit >= 0) append('0' + digit)
            else when (char) {
                '\uE000' -> append('3')
                '\uE001' -> append('4')
                else -> letters[char]?.let { append(it) }
            }
        }
    }
}
