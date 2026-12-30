package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DialpadLookupTest {
    private fun phone(value: String) = DialpadLookup.Phone(value, value.filter { it.isDigit() || it == '+' },
        value.filter { it.isDigit() || it == '+' })
    private fun row(id: Int, name: String, vararg phones: String) =
        DialpadLookup.Row(id, listOf(DialpadNameKeys.digits(name)), phones.map(::phone))

    @Test fun fiveThousandRowsMatchReleasedScanOnRapidEditsAndMultilingualAliases() {
        val rows = (0 until 5_000).map { row(it, "Fixture $it", "+1 (202) 555-${it.toString().padStart(4, '0')}") } +
            listOf(row(5_001, "דוד װײס", "202-555-0101"), row(5_002, "Иван", "2025550102"),
                row(5_003, "Wyze", "+12025550103"), row(5_004, "Wyze", "2025550123"))
        // A deliberately non-monotone comparison: a later query may become fuzzy-equivalent
        // even though the shorter literal search never matched that contact.
        val fuzzy: (String, String) -> Boolean = { n, q -> n == q || (q == "9993" && n == "2025550102") }
        val index = DialpadLookup(rows, fuzzy)
        var previous: DialpadLookup.Result<Int>? = null
        for (query in listOf("2", "20", "202", "2025", "20255", "202", "", "9", "99", "999", "9993",
            "999", "+1", "+120", "5550101", "0123", "3", "36", "4", "49", "٠١٠٠", "*#01#")) {
            val digits = query.filter(Char::isDigit)
            val exactDigits = query.filter { it.isDigit() || it == '+' }
            val brute = if (digits.isEmpty()) emptyList() else rows.mapNotNull { item ->
                val number = item.phones.any { fuzzy(it.normalized, query) || query in it.original ||
                    query in it.normalized || query in it.normalizedOriginal }
                if (number || item.names.any { query in it }) item.target to number else null
            }.sortedBy { !it.second }.map { it.first }
            val exact = if (digits.isEmpty() || exactDigits.length < 3) null else rows.firstOrNull { item ->
                item.phones.any { it.normalized.endsWith(exactDigits) && it.normalized.length - digits.length <= 4 }
            }?.target
            val actual = index.search(query, previous)
            assertEquals(query, brute, actual.matches)
            assertEquals(query, exact, actual.exact)
            previous = actual
        }
    }

    @Test fun fuzzyComparisonIsNotNarrowedAndNumbersRankBeforeNames() {
        val rows = listOf(row(1, "Wyze", "101"), row(2,"Name", "202"), row(3, "Other", "9993"))
        val index = DialpadLookup(rows) { number, query -> number == "202" && query == "9993" }
        val short = index.search("999")
        assertTrue(2 !in short.matches)
        assertEquals(listOf(2, 3, 1), index.search("9993", short).matches)
    }

    @Test fun duplicatesFuzzyCompareOncePerDistinctStoredNumber() {
        val rows = (0 until 1_000).map { row(it, "Name", "123456") }
        var compared = 0
        val index = DialpadLookup(rows) { _, _ -> compared++; false }
        assertTrue(index.search("9").matches.isEmpty())
        assertEquals(1, compared)
    }
    @Test fun exactWarmSearchReusesResultAndClearsTypedQueryCacheOnStop() {
        val rows = (0 until 5_000).map { row(it, "Fixture $it", "202555" + it.toString().padStart(4, '0')) }
        var compared = 0
        val coldStart = System.nanoTime()
        val index = DialpadLookup(rows) { n, q -> compared++; n == q }
        val cold = index.search("2025554321")
        val coldElapsed = System.nanoTime() - coldStart
        val beforeWarm = compared
        val warmStart = System.nanoTime()
        assertEquals(cold.matches, index.search("2025554321").matches)
        val warmElapsed = System.nanoTime() - warmStart
        assertEquals(beforeWarm, compared)
        println("Synthetic 5000-row search (host, not handset): cold=$coldElapsed ns; warm=$warmElapsed ns; warm fuzzy comparisons=0")
        index.clearQueryCache()
        index.search("2025554321")
        assertTrue(compared > beforeWarm)
    }
}
