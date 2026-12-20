package com.shomer.phone.helpers

/** Categorize the existing validator's result without normalizing the name or doing file I/O. */
internal enum class ExportFilenameIssue { EMPTY, INVALID }

internal fun exportFilenameIssue(name: String, isValid: (String) -> Boolean): ExportFilenameIssue? =
    when {
        name.isEmpty() -> ExportFilenameIssue.EMPTY
        !isValid(name) -> ExportFilenameIssue.INVALID
        else -> null
    }
