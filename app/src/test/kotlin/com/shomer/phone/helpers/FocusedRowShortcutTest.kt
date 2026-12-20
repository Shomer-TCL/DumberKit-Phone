package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class FocusedRowShortcutTest {
    @Test fun genuinelyUnfocusedShortcutMayOpenDialpad() {
        assertSame(FocusedRowShortcut.NoRow,
            FocusedRowShortcut.resolve<String>(rowFocused = false, ready = false) { error("no row") })
    }

    @Test fun pendingListUpdateNeverReadsReplacementOrFallsBackToDialpad() {
        assertSame(FocusedRowShortcut.Unavailable,
            FocusedRowShortcut.resolve<String>(rowFocused = true, ready = false) { error("replacement row") })
    }

    @Test fun stableCurrentCallOrContactIsUsedAndAHeaderIsNotAFallback() {
        assertEquals(FocusedRowShortcut.Ready("current contact"),
            FocusedRowShortcut.resolve(rowFocused = true, ready = true) { "current contact" })
        assertSame(FocusedRowShortcut.Unavailable,
            FocusedRowShortcut.resolve<String>(rowFocused = true, ready = true) { null })
    }
}
