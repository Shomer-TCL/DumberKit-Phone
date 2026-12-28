package com.shomer.phone.helpers

import com.shomer.phone.extensions.PrivateContactOwner
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateContactOwnerTest {
    private val owner = PrivateContactOwner(20, 20, "Fixture", listOf(
        PrivateContactOwner.Number("2025550101", "2025550101", 2, "", false)))

    @Test fun onlyExactUniqueRowIsAuthorized() {
        assertTrue(owner.uniqueIn(listOf(owner)))
        assertFalse(owner.uniqueIn(emptyList())) // opt-out
        assertFalse(owner.uniqueIn(listOf(owner.copy(name = "Replacement"))))
        assertFalse(owner.uniqueIn(listOf(owner.copy(numbers = emptyList()))))
        assertFalse(owner.uniqueIn(listOf(owner, owner.copy(name = "Collision"))))
        assertFalse(owner.uniqueIn(listOf(owner, owner.copy(aggregateId = 21))))
        assertFalse(owner.uniqueIn(listOf(owner, owner)))
    }
}
