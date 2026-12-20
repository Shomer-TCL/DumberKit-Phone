package com.shomer.phone.helpers

/** One bound popup contact. Numeric IDs and value equality are not provider or bind ownership. */
internal class ContactPopupRecipient<T : Any>(private val boundContact: T) {
    fun isCurrent(rows: Iterable<T>): Boolean = rows.any { it === boundContact }
}
