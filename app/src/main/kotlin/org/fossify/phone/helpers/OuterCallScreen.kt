package org.fossify.phone.helpers

import android.app.Activity
import android.app.Presentation
import android.content.Context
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
import org.fossify.phone.R
import org.fossify.phone.extensions.config

/**
 * Shows who is calling on the small outside screen of a flip phone, while the call rings.
 * It works only where the phone hands that screen to Android as a second display; many flips drive it on their own,
 * and then nothing is shown here. With "display over other apps" allowed it is drawn as an overlay (works even
 * before the call screen opens); otherwise as a Presentation of the call screen.
 */
object OuterCallScreen {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var overlayView: View? = null
    private var overlayManager: WindowManager? = null
    private var presentation: Presentation? = null

    fun outerDisplay(context: Context): Display? {
        return try {
            val manager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return null
            manager.displays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && it.state != Display.STATE_UNKNOWN }
        } catch (e: Exception) {
            null
        }
    }

    fun hasOuterDisplay(context: Context) = outerDisplay(context) != null

    fun show(context: Context, name: String, number: String) {
        mainHandler.post {
            try {
                if (!context.config.outerScreenCaller) {
                    return@post
                }
                val display = outerDisplay(context) ?: return@post
                hideNow()
                if (Settings.canDrawOverlays(context)) {
                    showOverlay(context, display, name, number)
                } else if (context is Activity && !context.isFinishing) {
                    val dialog = Presentation(context, display)
                    dialog.setContentView(buildView(dialog.context, name, number))
                    dialog.show()
                    presentation = dialog
                }
            } catch (e: Exception) {
                hideNow()
            }
        }
    }

    fun hide() {
        mainHandler.post { hideNow() }
    }

    private fun showOverlay(context: Context, display: Display, name: String, number: String) {
        val displayContext = context.createDisplayContext(display)
        val manager = displayContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            PixelFormat.OPAQUE
        )
        val view = buildView(displayContext, name, number)
        manager.addView(view, params)
        overlayView = view
        overlayManager = manager
    }

    private fun buildView(context: Context, name: String, number: String): View {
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
            addView(line(context.getString(R.string.port_outer_incoming), 14f))
            addView(line(name.ifEmpty { number.ifEmpty { context.getString(R.string.unknown_caller) } }, 22f))
            if (number.isNotEmpty() && number != name) {
                addView(line(number, 16f))
            }
        }
    }

    private fun hideNow() {
        try {
            overlayView?.let { overlayManager?.removeViewImmediate(it) }
        } catch (ignored: Exception) {
        }
        overlayView = null
        overlayManager = null
        try {
            presentation?.dismiss()
        } catch (ignored: Exception) {
        }
        presentation = null
    }
}
