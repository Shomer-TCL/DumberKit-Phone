package com.shomer.phone.helpers

import android.app.Activity
import android.app.Presentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.shomer.phone.R
import com.shomer.phone.extensions.config
import java.lang.ref.WeakReference

/**
 * Shows who is calling on the small outside screen of a flip phone, while the call rings and while it goes on,
 * and only while the flip is closed: with the flip open the outside screen stays as the phone has it.
 * Caller data may go only to a proven built-in cover display. A secondary display could instead be a car,
 * external monitor or virtual screen. See docs/flip2-cover-display.md for the stock firmware evidence.
 * The renderer stays unavailable without a verified physical target; granting overlay access doesn't identify one.
 *
 * Open or closed: the TCL flips (4058G) broadcast CLAMSHELL_DOWN (closed) and CLAMSHELL_UP (opened), and the call
 * service passes on what its FlipWatcher sees ([onFlip]). Until one of them has said something during this call,
 * the inner display stands in for it: off = closed (the flip turns it off), on = open.
 */
object OuterCallScreen {
    private const val ACTION_CLAMSHELL_DOWN = "android.intent.action.CLAMSHELL_DOWN"
    private const val ACTION_CLAMSHELL_UP = "android.intent.action.CLAMSHELL_UP"
    private const val CLAMSHELL_CHECK_MS = 500L

    // This build has no trusted runtime proof for a stock 4058G cover display.
    // Keep this unset until a specific firmware and physical identity have been verified.
    // Never replace it with a name, dimensions, FLAG_PRESENTATION, a logical ID, or a user preference.
    private val verifiedStockCover: ((Display) -> Boolean)? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var overlayView: WeakReference<View>? = null
    private var overlayManager: WindowManager? = null
    private var presentation: WeakReference<Presentation>? = null

    /** What is to be shown while the flip is closed; null when there's no call to show. */
    private class Wanted(val context: WeakReference<Context>, val name: String, val number: String, val ongoing: Boolean)

    private var wanted: Wanted? = null

    /** The flip as last reported during this call (true = closed); null: nothing reported yet. */
    private var reportedClosed: Boolean? = null
    private var appContext: Context? = null
    private var clamshellRegistered = false
    private var displayListenerRegistered = false

    // The receiver has to be exported (see startWatching), so any app could send these actions. A broadcast only
    // counts once the inner display agrees with it (off = closed); it is checked a moment later, as the flip turns
    // the display off or on around the same time.
    private val clamshellReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val open = when (intent.action) {
                ACTION_CLAMSHELL_DOWN -> false
                ACTION_CLAMSHELL_UP -> true
                else -> return
            }
            val app = context.applicationContext
            mainHandler.postDelayed({
                if (clamshellRegistered && innerDisplayOff(app) == !open) onFlip(open)
            }, CLAMSHELL_CHECK_MS)
        }
    }

    private fun innerDisplayOff(context: Context): Boolean? = try {
        val manager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        manager?.getDisplay(Display.DEFAULT_DISPLAY)?.let { it.state == Display.STATE_OFF }
    } catch (e: Exception) {
        null
    }

    /** Any display topology/state change can invalidate a previously proven target. */
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayChanged(displayId: Int) = refresh()
        override fun onDisplayAdded(displayId: Int) = refresh()
        override fun onDisplayRemoved(displayId: Int) = refresh()
    }

    fun outerDisplay(context: Context): Display? {
        val identity = verifiedStockCover ?: return null
        return try {
            val manager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return null
            CoverDisplayPolicy.select(manager.displays.asIterable()) { display ->
                display.isValid && display.displayId != Display.DEFAULT_DISPLAY &&
                    display.state != Display.STATE_UNKNOWN && identity(display)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun hasOuterDisplay(context: Context) = outerDisplay(context) != null

    /** The call to show ([ongoing]: answered, else ringing); drawn once the flip is closed, and right away if it is. */
    fun show(context: Context, name: String, number: String, ongoing: Boolean = false) {
        mainHandler.post {
            try {
                if (!context.config.outerScreenCaller || outerDisplay(context) == null) {
                    wanted = null
                    hideNow()
                    stopWatching()
                    return@post
                }
                startWatching(context)
                // the call screen's own context is kept: without the overlay permission only it can draw there
                val kept = wanted?.context?.get()
                val drawWith = if (context !is Activity && kept is Activity && !kept.isFinishing) kept else context
                wanted = Wanted(WeakReference(drawWith), name, number, ongoing)
                refresh()
            } catch (e: Exception) {
                hideNow()
            }
        }
    }

    /** Nothing to show for now (the call is dialing, or ending); the flip is still followed while there's a call. */
    fun hide() {
        mainHandler.post {
            wanted = null
            hideNow()
        }
    }

    /** No call any more: nothing shown, and the flip no longer followed. */
    fun end() {
        mainHandler.post {
            wanted = null
            hideNow()
            stopWatching()
        }
    }

    /** The call screen is going away while the call goes on: draw without it (as an overlay, if allowed). */
    fun release(activity: Activity) {
        mainHandler.post {
            val what = wanted ?: return@post
            if (what.context.get() === activity) {
                hideNow()
                wanted = Wanted(WeakReference(activity.applicationContext), what.name, what.number, what.ongoing)
                refresh()
            }
        }
    }

    /** The flip opened or closed, as the call service's FlipWatcher or the phone's own broadcast tells. */
    fun onFlip(open: Boolean) {
        mainHandler.post {
            reportedClosed = !open
            refresh()
        }
    }

    private fun isFlipClosed(context: Context): Boolean {
        reportedClosed?.let { return it }
        return try {
            val manager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val inner = manager?.getDisplay(Display.DEFAULT_DISPLAY) ?: return false
            inner.state == Display.STATE_OFF
        } catch (e: Exception) {
            false
        }
    }

    /** Draws or removes the call on the outside screen, as the flip stands now. */
    private fun refresh() {
        try {
            val what = wanted
            val context = what?.context?.get()
            if (what == null || context == null || !context.config.outerScreenCaller || !isFlipClosed(context)) {
                hideNow()
                return
            }
            val display = outerDisplay(context)
            hideNow()
            if (display == null) return
            if (Settings.canDrawOverlays(context)) {
                showOverlay(context, display, what)
            } else if (context is Activity && !context.isFinishing) {
                val dialog = Presentation(context, display)
                dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                dialog.setContentView(buildView(dialog.context, what))
                dialog.show()
                presentation = WeakReference(dialog)
            }
        } catch (e: Exception) {
            hideNow()
        }
    }

    private fun startWatching(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (!clamshellRegistered) {
            try {
                val filter = IntentFilter().apply {
                    addAction(ACTION_CLAMSHELL_DOWN)
                    addAction(ACTION_CLAMSHELL_UP)
                }
                // sent by the system, which on Android 11 doesn't hold the permission a "not exported" receiver asks for
                ContextCompat.registerReceiver(app, clamshellReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
                clamshellRegistered = true
            } catch (e: Exception) {
            }
        }
        if (!displayListenerRegistered) {
            try {
                (app.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.registerDisplayListener(displayListener, mainHandler)
                displayListenerRegistered = true
            } catch (e: Exception) {
            }
        }
    }

    /** The call is over: forget the flip too, it may move before the next call without anyone telling. */
    private fun stopWatching() {
        val app = appContext
        if (app != null && clamshellRegistered) {
            try {
                app.unregisterReceiver(clamshellReceiver)
            } catch (e: Exception) {
            }
        }
        if (app != null && displayListenerRegistered) {
            try {
                (app.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.unregisterDisplayListener(displayListener)
            } catch (e: Exception) {
            }
        }
        clamshellRegistered = false
        displayListenerRegistered = false
        reportedClosed = null
        appContext = null
    }

    private fun showOverlay(context: Context, display: Display, what: Wanted) {
        val displayContext = context.applicationContext.createDisplayContext(display)
        val manager = displayContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.OPAQUE
        )
        val view = buildView(displayContext, what)
        manager.addView(view, params)
        overlayView = WeakReference(view)
        overlayManager = manager
    }

    private fun buildView(context: Context, what: Wanted): View {
        val name = what.name
        val number = what.number
        fun line(text: String, sizeSp: Float) = TextView(context).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            gravity = Gravity.CENTER
            maxLines = 2
        }

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            addView(line(context.getString(if (what.ongoing) R.string.port_outer_ongoing else R.string.port_outer_incoming), 14f))
            addView(line(name.ifEmpty { number.ifEmpty { context.getString(R.string.unknown_caller) } }, 22f))
            if (number.isNotEmpty() && number != name) {
                addView(line(number, 16f))
            }
        }
    }

    private fun hideNow() {
        try {
            overlayView?.get()?.let { overlayManager?.removeViewImmediate(it) }
        } catch (ignored: Exception) {
        }
        overlayView = null
        overlayManager = null
        try {
            presentation?.get()?.dismiss()
        } catch (ignored: Exception) {
        }
        presentation = null
    }
}
