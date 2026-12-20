package com.shomer.phone.helpers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportLookupOwnerTest {
    @Test fun onlyTheCurrentVisibleWindowCanConsumeOnce() {
        val lookup = ImportLookupOwner<Any>()
        val first = Any()
        val second = Any()
        assertNull(lookup.replace(first))
        assertSame(first, lookup.replace(second))
        assertFalse(lookup.consume(first, visible = true, active = true))
        lookup.dismiss(first)
        assertTrue(lookup.consume(second, visible = true, active = true))
        assertFalse(lookup.consume(second, visible = true, active = true))
    }

    @Test fun backOrLifecycleExitPreventsLateFileList() {
        val lookup = ImportLookupOwner<Any>()
        val window = Any()
        lookup.replace(window)
        lookup.dismiss(window)
        assertFalse(lookup.consume(window, visible = true, active = true))
        lookup.replace(window)
        assertSame(window, lookup.cancel())
        assertFalse(lookup.consume(window, visible = true, active = true))
    }

    @Test fun workReturningToHiddenOrInactiveWindowIsDiscarded() {
        val lookup = ImportLookupOwner<Any>()
        val window = Any()
        lookup.replace(window)
        assertFalse(lookup.consume(window, visible = false, active = true))
        lookup.replace(window)
        assertFalse(lookup.consume(window, visible = true, active = false))
        assertFalse(lookup.consume(window, visible = true, active = true))
    }
}
