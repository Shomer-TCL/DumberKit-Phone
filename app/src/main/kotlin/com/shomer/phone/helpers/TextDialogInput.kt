package com.shomer.phone.helpers

/** Null means stay in the editor; an empty string is a valid result only for optional fields. */
internal fun textDialogSubmitValue(text: String, allowEmpty: Boolean): String? =
    text.trim().takeIf { allowEmpty || it.isNotEmpty() }
