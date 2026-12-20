package com.shomer.phone.helpers

/** Match complete values on an exact aggregate contact; never infer ownership from a suffix or a shared field. */
internal object VcfIdentity {
    data class Fields(val name: String, val phones: Set<String>, val emails: Set<String>) {
        fun overlaps(other: Fields): Boolean =
            phones.any { it in other.phones } || emails.any { it in other.emails } ||
                (phones.isEmpty() && emails.isEmpty() && other.phones.isEmpty() &&
                    other.emails.isEmpty() && name.isNotBlank() && name == other.name)
        fun covers(other: Fields): Boolean =
            phones.containsAll(other.phones) && emails.containsAll(other.emails)
    }
}
