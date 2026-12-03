package com.shomer.phone.dpad

import android.graphics.Rect
import android.view.FocusFinder
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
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
    private var pressed = false
    private var held = false

    fun handle(event: KeyEvent, focused: View?): Boolean {
        if (!isOk(event.keyCode)) {
            return false
        }

        val handles = focused != null && focused !is EditText && focused.isEnabled && (focused.isClickable || focused.isLongClickable)
        if (!handles) {
            if (event.action == KeyEvent.ACTION_UP) {
                pressed = false
                held = false
            }
            return false
        }

        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    pressed = true
                    held = false
                } else if (pressed && !held) {
                    held = true
                    focused!!.performLongClick()
                }
                return true
            }

            KeyEvent.ACTION_UP -> {
                val click = pressed && !held && !event.isCanceled
                pressed = false
                held = false
                if (click) {
                    focused!!.performClick()
                }
                return true
            }
        }
        return false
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
    if (next != null && gapTo(next, up) <= step) {
        next.requestFocus(direction)
        return true
    }

    val before = scrollY
    scrollBy(0, if (up) -step else step)
    if (scrollY == before) {
        return false
    }

    if (focused != null && (gapTo(focused, true) >= 0 || gapTo(focused, false) >= 0)) {
        // ScrollView and NestedScrollView only hand the focus to a child that is on screen, else keep it themselves
        requestFocus(direction)
    }
    return true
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
