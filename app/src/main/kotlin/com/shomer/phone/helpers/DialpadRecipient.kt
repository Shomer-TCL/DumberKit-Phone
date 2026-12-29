package com.shomer.phone.helpers

/** Value snapshot of what a suggestion can open or dial; numeric IDs can overlap across providers. */
internal data class DialpadRecipient(
    val privateProvider: Boolean,
    val source: String?,
    val rawId: Int,
    val contactId: Int,
    val name: String,
    val numbers: List<Number>
) {
    data class Number(val value: String, val normalized: String?, val type: Int, val label: String?)
}

/** A full promotion preserves public action authority only if every public
 * recipient (including exact ordered phone choices and labels) is unchanged. */
internal fun publicPromotionMatches(provisional: List<DialpadRecipient>, fullPublic: List<DialpadRecipient>): Boolean =
    provisional == fullPublic
