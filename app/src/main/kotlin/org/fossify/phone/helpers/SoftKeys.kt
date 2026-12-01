package org.fossify.phone.helpers

import android.app.Activity
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.fossify.phone.R

/**
 * The two keys under the screen of TCL flips (and other keypad phones) send SOFT_LEFT and SOFT_RIGHT, while this app
 * opens its menus on MENU. On every screen that opts in, the left one is read as MENU before the screen's own key
 * handling runs; the right one stays SOFT_RIGHT for the screen to give its own meaning. The label bar
 * ([R.layout.port_softkey_bar]) shows what both do.
 */
object SoftKeys {
    fun isLeft(keyCode: Int) = keyCode == KeyEvent.KEYCODE_SOFT_LEFT

    fun isRight(keyCode: Int) = keyCode == KeyEvent.KEYCODE_SOFT_RIGHT

    /** The left softkey turned into MENU; any other key as it came. */
    fun leftAsMenu(event: KeyEvent): KeyEvent {
        if (!isLeft(event.keyCode)) {
            return event
        }
        return KeyEvent(
            event.downTime, event.eventTime, event.action, KeyEvent.KEYCODE_MENU, event.repeatCount, event.metaState,
            event.deviceId, event.scanCode, event.flags, event.source
        )
    }

    /** From now on the activity sees the left softkey as MENU. */
    fun leftKeyOpensMenu(activity: Activity) {
        val current = activity.window?.callback ?: return
        if (current is LeftAsMenu) {
            return
        }
        activity.window.callback = LeftAsMenu(current)
    }

    private class LeftAsMenu(private val inner: Window.Callback) : Window.Callback by inner {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean = inner.dispatchKeyEvent(leftAsMenu(event))
    }

    /**
     * In a popup menu or dialog of the app, the left softkey closes it, like Back: the same key that opened the menu
     * closes it again. Only when the window doesn't use the key itself (a dialog of ours with its own softkeys keeps
     * them). Acts on key up, so the release doesn't reach the screen below and open its menu again.
     */
    fun leftKeyCloses(root: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return
        }
        root.addOnUnhandledKeyEventListener { view, event ->
            if (!isLeft(event.keyCode)) {
                return@addOnUnhandledKeyEventListener false
            }
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                // the window's own Back handling closes it (a popup dismisses, a dialog cancels)
                val now = SystemClock.uptimeMillis()
                view.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0))
                view.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0))
            }
            true
        }
    }

    /** Puts the two labels on a bar; 0 leaves that side empty. */
    fun setLabels(bar: View, left: Int, right: Int) {
        bar.findViewById<TextView>(R.id.softkey_left)?.apply { if (left == 0) text = "" else setText(left) }
        bar.findViewById<TextView>(R.id.softkey_right)?.apply { if (right == 0) text = "" else setText(right) }
    }

    /** The bar steps aside while an on-screen keyboard is open, so it never sits on top of what is typed. */
    fun hideUnderKeyboard(bar: View) {
        ViewCompat.setOnApplyWindowInsetsListener(bar) { view, insets ->
            val keyboardOpen = insets.isVisible(WindowInsetsCompat.Type.ime())
            view.visibility = if (keyboardOpen) View.GONE else View.VISIBLE
            insets
        }
    }
}
