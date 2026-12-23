package com.shomer.phone.helpers

import org.fossify.commons.models.contacts.Contact
import java.util.Locale

/** Finds who a call is from by its number. [key] puts one number written in different ways under one key. */
internal class CallerNames(contacts: List<Contact>, private val key: (String) -> String?) {
    private val owners = HashMap<String, ArrayList<Contact>>()

    init {
        contacts.forEach { contact ->
            contact.phoneNumbers.mapNotNullTo(HashSet()) { key(it.value) }.forEach {
                owners.getOrPut(it) { ArrayList(1) }.add(contact)
            }
        }
    }

    private fun people(number: String): List<Contact> =
        key(number)?.let(owners::get).orEmpty().distinctBy {
            it.getNameToDisplay().trim().replace(SPACES, " ").lowercase(Locale.ROOT)
        }

    /** The contact with this number; copies of one contact (a repeated import) count as one, two people as none. */
    fun contact(number: String): Contact? = people(number).singleOrNull()

    /** The name to show for this number: every name when different people share it, null when nobody has it. */
    fun name(number: String): String? =
        people(number).takeIf { it.isNotEmpty() }?.joinToString(" / ", limit = 2, truncated = "...") { it.getNameToDisplay().trim() }

    /** This contact's own entry for the number. */
    fun entry(contact: Contact, number: String) = key(number)?.let { wanted -> contact.phoneNumbers.firstOrNull { key(it.value) == wanted } }

    private companion object {
        val SPACES = "\\s+".toRegex()
    }
}
