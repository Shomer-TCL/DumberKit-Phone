package com.shomer.phone.dpad

import android.graphics.Rect
import android.view.FocusFinder
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.widget.EditText
import kotlin.math.roundToInt

/*
 * Key handling shared by the screens for the TCL Flip 2 (keys only, no touch, no Menu key).
 * The left softkey already arrives as MENU (helpers/SoftKeys); number keys are not used here on purpose.
 */

/** Centre, Enter and keypad Enter are all the phone's OK key. */
fun isOk(keyCode: Int) = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER ||
    keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

/**
 * OK on the focused view of a screen: a short press clicks when the key is released; a held press runs the view's
 * long-click once, on the first key repeat, and its release then does nothing. Text fields and views that can't be
 * clicked keep the platform's handling. A release whose press was never seen here (e.g. the press closed a popup)
 * never clicks.
 */
class OkHold {
    private data class Press(
        val view: View, val identity: Any?, val keyCode: Int, val inputDevice: Int,
        val scanCode: Int, val source: Int, val downTime: Long, var held: Boolean = false
    )
    private var press: Press? = null

    fun reset() { press = null }

    fun handle(event: KeyEvent, focused: View?, identity: Any? = null): Boolean {
        if (!isOk(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) reset()
            return false
        }
        val target = focused?.takeIf {
            it !is EditText && it.isAttachedToWindow && it.isShown && it.isEnabled &&
                it.hasWindowFocus() && (it.isClickable || it.isLongClickable)
        }
        val current = press
        fun same(): Boolean = current != null && target === current.view && identity == current.identity &&
            event.keyCode == current.keyCode && event.deviceId == current.inputDevice &&
            event.scanCode == current.scanCode && event.source == current.source && event.downTime == current.downTime &&
            !event.isCanceled

        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    press = target?.takeUnless { event.isCanceled }?.let {
                        Press(it, identity, event.keyCode, event.deviceId, event.scanCode, event.source, event.downTime)
                    }
                } else if (!same()) {
                    reset()
                } else if (current != null && !current.held &&
                    event.eventTime - current.downTime >= ViewConfiguration.getLongPressTimeout()
                ) {
                    current.held = true
                    target?.performLongClick()
                }
                current != null || target != null
            }
            KeyEvent.ACTION_UP -> {
                reset()
                if (same() && current?.held == false) target?.performClick()
                current != null || target != null
            }
            else -> false
        }
    }
}

private const val PAGE_STEP_DP = 60

/**
 * Up/Down on a reading page (a ScrollView or NestedScrollView). The next focusable view that way takes the focus if it
 * is on screen or within one step of it; otherwise the page scrolls one fixed step (the scroll views clamp at top and
 * bottom). When the focused view has scrolled out of sight, the focus goes to a view on screen, or to the page
 * itself, so OK never acts on something that can't be seen. Returns false for other keys, when the focus is elsewhere and when nothing moved.
 */
fun ViewGroup.pageStep(event: KeyEvent): Boolean {
    val up = event.keyCode == KeyEvent.KEYCODE_DPAD_UP
    // only while the focus is on this page (a top bar above it keeps its own arrows)
    if (event.action != KeyEvent.ACTION_DOWN || (!up && event.keyCode != KeyEvent.KEYCODE_DPAD_DOWN) || !hasFocus()) {
        return false
    }

    val step = (PAGE_STEP_DP * resources.displayMetrics.density).roundToInt()
    val direction = if (up) View.FOCUS_UP else View.FOCUS_DOWN
    val focused = findFocus()?.takeIf { it !== this }
    val next = FocusFinder.getInstance().findNextFocus(this, focused, direction)?.takeIf { it !== this }
    return stepPageWithFocusFallback(
        requestNearbyFocus = { next != null && gapTo(next, up) <= step && next.requestFocus(direction) },
        scrollOneStep = {
            val before = scrollY
            scrollBy(0, if (up) -step else step)
            scrollY != before
        },
        recoverOffscreenFocus = {
            if (focused != null && (gapTo(focused, true) >= 0 || gapTo(focused, false) >= 0)) {
                // ScrollView and NestedScrollView hand focus to an on-screen child or keep it themselves.
                requestFocus(direction)
            }
        }
    )
}

/** How far [view] lies beyond the visible part of this page, above it ([above]) or below it; <= 0 when it reaches in. */
private fun ViewGroup.gapTo(view: View, above: Boolean): Int {
    val rect = Rect()
    view.getDrawingRect(rect)
    offsetDescendantRectToMyCoords(view, rect)
    val visibleTop = scrollY + paddingTop
    val visibleBottom = scrollY + height - paddingBottom
    return if (above) visibleTop - rect.bottom else rect.top - visibleBottom
}
