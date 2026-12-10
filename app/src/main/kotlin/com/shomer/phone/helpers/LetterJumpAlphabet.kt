package com.shomer.phone.helpers

import java.text.Normalizer

internal object LetterJumpAlphabet {
    const val OTHER = "#"
    private const val HEBREW = "אבגדהוזחטיכלמנסעפצקרשת"

    fun group(existingInitial: String, displayedName: String): String {
        if (existingInitial.length == 1 && existingInitial[0] in 'A'..'Z') return existingInitial
        val shownInitial = Normalizer.normalize(displayedName, Normalizer.Form.NFKD)
            .firstOrNull {
                val type = Character.getType(it)
                !it.isWhitespace() && type != Character.FORMAT.toInt() && type != Character.NON_SPACING_MARK.toInt()
            }
        val candidate = normalizeHebrew(existingInitial.singleOrNull()) ?: normalizeHebrew(shownInitial)
        return candidate?.toString() ?: OTHER
    }

    fun cells(present: Set<String>): List<String> =
        ('A'..'Z').map(Char::toString) +
            HEBREW.map(Char::toString).filter { it in present } +
            listOfNotNull(OTHER.takeIf { it in present })

    private fun normalizeHebrew(c: Char?): Char? = when (c) {
        'ך' -> 'כ'
        'ם' -> 'מ'
        'ן' -> 'נ'
        'ף' -> 'פ'
        'ץ' -> 'צ'
        'װ', 'ױ' -> 'ו'
        'ײ' -> 'י'
        null -> null
        else -> c.takeIf { it in HEBREW }
    }
}
