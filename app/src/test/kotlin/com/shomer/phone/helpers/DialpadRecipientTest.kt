package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class DialpadRecipientTest {
    private val original = DialpadRecipient(
        false, "source", 11, 22, "Contact",
        listOf(DialpadRecipient.Number("5550100", "5550100", 1, "Home"))
    )

    @Test fun sameNumericIdsInAnotherProviderOrAccountAreDifferentRecipients() {
        assertNotEquals(original, original.copy(privateProvider = true))
        assertNotEquals(original, original.copy(source = "other account"))
    }

    @Test fun editingTheSameRowInvalidatesThePriorRecipient() {
        assertNotEquals(original, original.copy(numbers = listOf(original.numbers.single().copy(value = "5550101"))))
        assertNotEquals(original, original.copy(numbers = listOf(original.numbers.single().copy(normalized = "5550101"))))
        assertNotEquals(original, original.copy(name = "Different Contact"))
    }

    @Test fun pickerChoicesAreBoundWithTheirLabelsAndOrder() {
        val second = original.numbers.single().copy(value = "5550200", normalized = "5550200")
        val list = original.numbers + second
        assertNotEquals(original.copy(numbers = list), original.copy(numbers = list.reversed()))
        assertNotEquals(original, original.copy(numbers = listOf(original.numbers.single().copy(label = "Work"))))
    }

    @Test fun equivalentSnapshotCanStillBeRecognizedByDeferredAction() {
        assertEquals(original, original.copy(numbers = original.numbers.map { it.copy() }))
    }
}
