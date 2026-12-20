package com.shomer.phone.helpers

import android.app.Activity
import android.app.Dialog
import android.view.MotionEvent
import android.view.Window
import com.shomer.phone.extensions.config
import java.util.WeakHashMap

/**
 * Touch preference for Phone windows the app itself owns. Do not reflect over
 * WindowManager internals or alter unowned popups/permission screens.
 */
private val registeredWindows = WeakHashMap<Window, Unit>()

private class KeypadWindowCallback(
    private val wrapped: Window.Callback, private val owner: Activity
) : Window.Callback by wrapped {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        !owner.config.dpadTouchEnabled || wrapped.dispatchTouchEvent(event)
}

private fun register(window: Window, owner: Activity) {
    synchronized(registeredWindows) { registeredWindows[window] = Unit }
    val old = window.callback ?: return
    if (old !is KeypadWindowCallback) window.callback = KeypadWindowCallback(old, owner)
}

fun Activity.ignoreTouches() = register(window, this)
fun Activity.applyTouchInputSetting() = register(window, this)

internal fun Dialog.applyOwnedKeypadWindow(owner: Activity) {
    val dialogWindow = window ?: return
    register(dialogWindow, owner)
    if (!owner.config.dpadTouchEnabled) setCanceledOnTouchOutside(false)
    val decor = dialogWindow.decorView
    SoftKeys.leftKeyCloses(decor)
    decor.post { if (decor.isAttachedToWindow) prepareWindowForKeys(decor) }
}

fun appWindowHasFocus(): Boolean = synchronized(registeredWindows) {
    registeredWindows.keys.any { it.decorView.hasWindowFocus() }
}
