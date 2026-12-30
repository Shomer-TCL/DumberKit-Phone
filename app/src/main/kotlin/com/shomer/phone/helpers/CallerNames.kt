package com.shomer.phone.helpers

import org.fossify.commons.models.contacts.Contact
import java.util.Locale

/** Finds who a call is from by its number. [key] puts one number written in different ways under one key. */
internal class CallerNames(contacts: List<Contact>, private val key: (String) -> String?) {
    private val owners: Map<String, List<Contact>>
    private val contactNumbers = java.util.IdentityHashMap<Contact, Map<String, org.fossify.commons.models.PhoneNumber>>()
    private val names = java.util.IdentityHashMap<Contact, String>()

    init {
        val byNumber = HashMap<String, LinkedHashMap<String, Contact>>()
        val normalized = HashMap<String, String?>()
        fun normalize(value: String): String? =
            if (normalized.containsKey(value)) normalized[value] else key(value).also { normalized[value] = it }
        contacts.forEach { contact ->
            val label = contact.getNameToDisplay().trim()
            names[contact] = label
            val identity = label.replace(SPACES, " ").lowercase(Locale.ROOT)
            val entries = LinkedHashMap<String, org.fossify.commons.models.PhoneNumber>()
            contact.phoneNumbers.forEach { phone -> normalize(phone.value)?.let { entries.putIfAbsent(it, phone) } }
            contactNumbers[contact] = entries
            entries.keys.forEach { number -> byNumber.getOrPut(number) { LinkedHashMap() }.putIfAbsent(identity, contact) }
        }
        owners = byNumber.mapValues { it.value.values.toList() }
    }

    private fun peopleForKey(wanted: String?): List<Contact> = wanted?.let(owners::get).orEmpty()

    private fun nameOf(people: List<Contact>): String? =
        people.takeIf { it.isNotEmpty() }?.joinToString(" / ", limit = 2, truncated = "...") { names[it].orEmpty() }

    /** Exact visible owners whose names can contribute to the rendered label. */
    internal fun labelOwners(number: String): List<Contact> = peopleForKey(key(number))

    /** The contact with this number; copies of one contact (a repeated import) count as one, two people as none. */
    fun contact(number: String): Contact? = peopleForKey(key(number)).singleOrNull()

    /** The name to show for this number: every name when different people share it, null when nobody has it. */
    fun name(number: String): String? = nameOf(peopleForKey(key(number)))

    /** This contact's own entry for the number. */
    fun entry(contact: Contact, number: String) = entryForKey(contact, key(number))

    private fun entryForKey(contact: Contact, wanted: String?) =
        wanted?.let { normalized -> contactNumbers[contact]?.get(normalized) ?: contact.phoneNumbers.firstOrNull { key(it.value) == normalized } }

    /** Complete history-row enrichment from one normalized number and one owner lookup. */
    fun match(number: String): Match {
        val wanted = key(number)
        val people = peopleForKey(wanted)
        val contact = people.singleOrNull()
        return Match(nameOf(people), contact, contact?.let { entryForKey(it, wanted) })
    }

    data class Match(val name: String?, val contact: Contact?, val entry: org.fossify.commons.models.PhoneNumber?)

    private companion object {
        val SPACES = "\\s+".toRegex()
    }
}
