package com.shomer.phone.helpers

/** Keep the stored number verbatim; only omit a redundant or blank presentation line. */
internal fun speedDialDisplaySummary(name: String, typeLabel: String?, number: String): String {
    val usableName = name.takeIf { it.isNotBlank() && it != number }
    val heading = listOfNotNull(usableName, typeLabel?.takeIf { it.isNotBlank() }).joinToString(" - ")
    return if (heading.isEmpty()) number else "$heading\n$number"
}
