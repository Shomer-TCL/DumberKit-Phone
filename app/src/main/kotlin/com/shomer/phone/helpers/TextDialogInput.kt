package com.shomer.phone.helpers

/** Null means stay in the editor; an empty string is a valid result only for optional fields. */
internal fun textDialogSubmitValue(text: String, allowEmpty: Boolean): String? =
    text.trim().takeIf { allowEmpty || it.isNotEmpty() }

/** One terminal action per editor; successful submission dismisses the same window as Cancel. */
internal class TextDialogCompletion {
    private var finished = false

    fun submit(): Boolean = finish()
    fun discard(): Boolean = finish()

    private fun finish(): Boolean {
        if (finished) return false
        finished = true
        return true
    }
}
