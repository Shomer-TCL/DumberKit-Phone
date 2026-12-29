package com.shomer.phone.helpers

import com.shomer.phone.helpers.NativeFlipOpenAnswer.Result
import org.junit.Assert.*
import org.junit.Test

class NativeFlipOpenAnswerTest {
    @Test fun onlyDocumentedTclFlip2IdentitiesAreEligible() {
        assertTrue(NativeFlipOpenAnswer.supports("TCL", "T408DL", "Gflip6_TF"))
        assertTrue(NativeFlipOpenAnswer.supports("TCL", "4058G", "Gflip6_NA_OM"))
        assertTrue(NativeFlipOpenAnswer.supports("tcl", "unknown", "Gflip6_TF"))
        assertFalse(NativeFlipOpenAnswer.supports("Google", "4058G", "Gflip6_TF"))
        assertFalse(NativeFlipOpenAnswer.supports("TCL", "Tablet", "unrelated"))
    }

    @Test fun nativeDefaultOnIsChangedToOffAndOnlyReenabledOnExplicitOn() {
        var native = 1 // stock Telecom getInt(..., 1)
        val writes = mutableListOf<Int>()
        fun sync(enabled: Boolean) = NativeFlipOpenAnswer.reconcile(true, enabled, { native }, { true }) {
            native = it; writes.add(it); true
        }
        assertEquals(Result.UPDATED, sync(false))
        assertEquals(0, native)
        assertEquals(Result.MATCHED, sync(false))
        assertEquals(Result.UPDATED, sync(true))
        assertEquals(1, native)
        assertEquals(Result.MATCHED, sync(true))
        assertEquals(listOf(0, 1), writes)
    }

    @Test fun unsupportedDeviceDoesNotReadOrWriteSystemSettings() {
        assertEquals(Result.NOT_APPLICABLE, NativeFlipOpenAnswer.reconcile(false, false,
            { error("read on unrelated device") }, { error("permission on unrelated device") }, { error("write on unrelated device") }))
    }

    @Test fun missingPermissionDoesNotPretendOffWasEnforced() {
        assertEquals(Result.FAILED, NativeFlipOpenAnswer.reconcile(true, false, { 1 }, { false }, { error("denied write") }))
        // If native already matches, write permission is unnecessary.
        assertEquals(Result.MATCHED, NativeFlipOpenAnswer.reconcile(true, false, { 0 }, { error("needless permission") }, { error("needless write") }))
    }

    @Test fun ignoredWriteOrReadBackMismatchOrVendorExceptionFailsHonestly() {
        assertEquals(Result.FAILED, NativeFlipOpenAnswer.reconcile(true, false, { 1 }, { true }, { false }))
        assertEquals(Result.FAILED, NativeFlipOpenAnswer.reconcile(true, false, { 1 }, { true }, { true }))
        assertEquals(Result.FAILED, NativeFlipOpenAnswer.reconcile(true, false, { throw SecurityException() }, { true }, { true }))
        assertEquals(Result.FAILED, NativeFlipOpenAnswer.reconcile(true, false, { 1 }, { true }, { throw SecurityException() }))
    }
}
