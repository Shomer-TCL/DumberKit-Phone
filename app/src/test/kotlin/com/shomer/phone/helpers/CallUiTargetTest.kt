package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class CallUiTargetTest {
    @Test fun previousCallLookupCannotOverwriteNewHoldLabel() {
        val holder = CallUiTarget<Any>()
        val first = Any()
        val second = Any()
        assertTrue(holder.update(first))
        val firstRequest = holder.generation
        assertFalse(holder.update(first))
        assertTrue(holder.update(second))
        assertFalse(holder.matches(firstRequest, first, second))
        assertTrue(holder.matches(holder.generation, second, second))
    }

    @Test fun oldLookupCannotWriteEvenIfSameCallReturnsToHold() {
        val holder = CallUiTarget<Any>()
        val call = Any()
        holder.update(call)
        val old = holder.generation
        holder.update(null)
        assertFalse(holder.matches(old, call, null))
        holder.update(call)
        assertFalse(holder.matches(old, call, call))
        assertFalse(holder.matches(holder.generation, call, Any()))
        assertTrue(holder.matches(holder.generation, call, call))
    }
}
