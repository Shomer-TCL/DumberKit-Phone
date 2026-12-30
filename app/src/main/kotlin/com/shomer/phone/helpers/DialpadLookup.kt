package com.shomer.phone.helpers

/** Literal/name contains matches are monotone on append. Platform fuzzy phone comparison is not. */
internal class DialpadLookup<T>(
    val rows: List<Row<T>>,
    private val fuzzyCompare: (String, String) -> Boolean,
) {
    data class Row<T>(val target: T, val names: List<String>, val phones: List<Phone>)
    data class Phone(val original: String, val normalized: String, val normalizedOriginal: String)
    data class Result<T>(val query: String, val literal: IntArray, val matches: List<T>, val exact: T?)

    private val reusable = object : LinkedHashMap<String, Result<T>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Result<T>>?) = size > 6
    }
    // Each entry must stay small: one query retaining the entire 10k-row phonebook
    // is not useful as a cache. Store the immutable result for backspace/retyping only.
    private var cacheEpoch = 0L
    internal fun clearQueryCache() = synchronized(reusable) { cacheEpoch++; reusable.clear() }

    fun search(query: String, previous: Result<T>? = null, checkActive: () -> Unit = {}): Result<T> {
        checkActive()
        val cacheGeneration = synchronized(reusable) { reusable[query]?.let { return it }; cacheEpoch }

        val digits = query.filter(Char::isDigit)
        if (digits.isEmpty()) return Result(query, intArrayOf(), emptyList(), null)
        // Empty/non-number previous searches deliberately do not narrow.
        val candidates = if (previous != null && previous.query.any(Char::isDigit) &&
            query.startsWith(previous.query)) previous.literal else IntArray(rows.size) { it }
        val literal = ArrayList<Int>()
        val numberMatches = BooleanArray(rows.size)
        val nameMatches = BooleanArray(rows.size)
        for (index in candidates) {
            checkActive()
            val row = rows[index]
            val phone = row.phones.any { query in it.original || query in it.normalized || query in it.normalizedOriginal }
            val name = row.names.any { query in it }
            if (phone || name) literal.add(index)
            numberMatches[index] = phone
            nameMatches[index] = name
        }
        // Commons Contact.doesContainPhoneNumber ORs PhoneNumberUtils.compare with three literal
        // checks. Cache only duplicate fuzzy comparisons in one query; don't drop nonliteral
        // candidates on append (country-code and dialable wildcard comparisons can change).
        val compared = HashMap<String, Boolean>()
        val numbers = ArrayList<T>()
        val names = ArrayList<T>()
        val exactDigits = query.filter { it.isDigit() || it == '+' }
        var exact: T? = null
        for ((index, row) in rows.withIndex()) {
            checkActive()
            if (numberMatches[index] || row.phones.any { compared.getOrPut(it.normalized) {
                    fuzzyCompare(it.normalized, query)
                } }) numbers.add(row.target)
            else if (nameMatches[index]) names.add(row.target)
            if (exact == null && exactDigits.length >= 3 && row.phones.any {
                    it.normalized.endsWith(exactDigits) && it.normalized.length - digits.length <= 4
                }) exact = row.target
        }
        val result = Result(query, literal.toIntArray(), numbers + names, exact)
        checkActive()
        if (result.literal.size + result.matches.size <= 4_000) synchronized(reusable) { if (cacheGeneration == cacheEpoch) reusable[query] = result }
        return result
    }
}
