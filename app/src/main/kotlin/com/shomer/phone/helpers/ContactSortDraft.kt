package com.shomer.phone.helpers

/** The manual Favorites order is independent from the stored alphabetical/date order. */
internal class ContactSortDraft(
    savedRegularSort: Int,
    private val customFlag: Int,
    private val descendingFlag: Int,
    private val allowCustom: Boolean,
    savedCustom: Boolean,
) {
    val selectedField = if (allowCustom && savedCustom) customFlag
        else savedRegularSort and (customFlag or descendingFlag).inv()
    val descending = savedRegularSort and descendingFlag != 0

    /** Null fields are untouched preferences. Contacts must not clear the Favorites manual-order setting. */
    data class Selection(val regularSort: Int?, val customFavorites: Boolean?)

    fun select(field: Int, descending: Boolean): Selection {
        if (field == customFlag) return Selection(null, if (allowCustom) true else null)
        val order = if (descending) descendingFlag else 0
        return Selection(field or order, if (allowCustom) false else null)
    }
}
