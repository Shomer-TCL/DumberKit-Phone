package com.shomer.phone.helpers

import com.shomer.phone.helpers.SpeedDialInteraction.ContactsState
import org.junit.Assert.*
import org.junit.Test

class SpeedDialInteractionTest {
    @Test fun contactFeedbackDistinguishesPermissionEmptyUnavailableAndReady() {
        assertEquals(ContactsState.PERMISSION_NEEDED, SpeedDialInteraction.contactState(false, 1))
        assertEquals(ContactsState.EMPTY, SpeedDialInteraction.contactState(true, 0))
        assertEquals(ContactsState.UNAVAILABLE, SpeedDialInteraction.contactState(true, null))
        assertEquals(ContactsState.READY, SpeedDialInteraction.contactState(true, 1))
    }

    @Test fun lateContactLoadCannotReplaceNewerOrStoppedScreen() {
        val state = SpeedDialInteraction()
        val first = state.beginLoad()
        val next = state.beginLoad()
        assertFalse(state.isCurrentLoad(first))
        assertTrue(state.isCurrentLoad(next))
        state.invalidateLoad()
        assertFalse(state.isCurrentLoad(next))
    }

    @Test fun pickerAndNumberChoiceCannotCommitTwiceOrCommitAfterCancellation() {
        val state = SpeedDialInteraction()
        val first = state.beginEdit(9)
        val number = checkNotNull(state.chooseNumber(first))
        assertFalse(state.complete(first))
        assertTrue(state.complete(number))
        assertFalse(state.complete(number))
        val canceled = state.beginEdit(9)
        state.cancelEdit()
        val next = state.beginEdit(9)
        assertFalse(state.complete(canceled))
        assertTrue(state.complete(next))
    }

    @Test fun parentWindowFocusBetweenPickersDoesNotConsumeTheSlotOrCancelNumberChoice() {
        val state = SpeedDialInteraction()
        val contact = state.beginEdit(9)
        val number = checkNotNull(state.chooseNumber(contact))
        assertFalse(state.complete(contact)) // old picker dismisses after opening number picker
        assertNull(state.takeReturnPosition(listOf(2, 9)))
        assertTrue(state.complete(number))
        assertEquals(1, state.takeReturnPosition(listOf(2, 9)))
    }

    @Test fun savingDefersRestorationUntilRebindWithoutOverridingUserNavigation() {
        val state = SpeedDialInteraction()
        state.rememberSlot(9)
        assertNull(state.takeReturnPosition(listOf(9, 2), ready = false))
        assertEquals(1, state.takeReturnPosition(listOf(2, 9)))
        state.rememberSlot(9)
        assertNull(state.takeReturnPosition(listOf(9), ready = false))
        state.leaveReturnSlot()
        assertNull(state.takeReturnPosition(listOf(9)))
    }

    @Test fun returnsToSameSlotByIdAfterCancelOrAssignment() {
        val state = SpeedDialInteraction()
        state.beginEdit(42)
        state.cancelEdit()
        assertEquals(1, state.takeReturnPosition(listOf(9, 42, 2)))
        assertNull(state.takeReturnPosition(listOf(42)))
        assertTrue(state.complete(state.beginEdit(42)))
        assertNull(state.takeReturnPosition(listOf(9, 2)))
        state.rememberSlot(9)
        state.leaveReturnSlot()
        assertNull(state.takeReturnPosition(listOf(9)))
    }
}
