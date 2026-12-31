package com.shomer.phone.activities

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics as Diag
import com.shomer.phone.helpers.PortFiles
import com.shomer.phone.helpers.VoicemailMwiObserver
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.helpers.ensureBackgroundThread
import com.shomer.phone.R

/** Local redacted diagnostic screen; the monitor exists only during explicit foreground use. */
class VoicemailDiagnosticsActivity : SimpleActivity() {
    override val leftSoftkeyIsMenu = false
    private lateinit var scroll: ScrollView
    private lateinit var report: TextView
    private lateinit var actionLabel: TextView
    private lateinit var observer: VoicemailMwiObserver
    private val handler = Handler(Looper.getMainLooper())
    private var resumed = false
    private var exporting = false
    private val refreshLoop = object : Runnable {
        override fun run() {
            if (!resumed) return
            refresh()
            handler.postDelayed(this, 2000)
        }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bg = getProperBackgroundColor()
        val fg = getProperTextColor()
        val primary = getProperPrimaryColor()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            isFocusableInTouchMode = true
            defaultFocusHighlightEnabled = false
        }
        fun text(value: String, size: Float, color: Int) = TextView(this).apply {
            this.text = value
            textSize = size
            setTextColor(color)
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
        }
        val header = text(getString(R.string.port_voicemail_diagnostics), 16f, fg).apply {
            setPadding(dp(8), 0, dp(8), 0)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        root.addView(header, LinearLayout.LayoutParams(-1, dp(32)))
        actionLabel = text("OK: Start monitor", 13f, primary).apply {
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        root.addView(actionLabel, LinearLayout.LayoutParams(-1, dp(25)))
        report = text("", 13f, fg).apply {
            setPadding(dp(8), dp(5), dp(8), dp(8))
            setLineSpacing(dp(3).toFloat(), 1f)
            gravity = Gravity.TOP
        }
        scroll = ScrollView(this).apply {
            isFocusable = false
            defaultFocusHighlightEnabled = false
            isFillViewport = true
            addView(report, ScrollView.LayoutParams(-1, -2))
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val footer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val export = text("Export", 14f, primary).apply { setPadding(dp(8), 0, 0, 0) }
        val back = text("Back", 14f, primary).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, 0, dp(8), 0)
        }
        footer.addView(export, LinearLayout.LayoutParams(0, dp(32), 1f))
        footer.addView(back, LinearLayout.LayoutParams(0, dp(32), 1f))
        root.addView(footer, LinearLayout.LayoutParams(-1, dp(32)))
        setContentView(root)
        root.requestFocus()
        observer = VoicemailMwiObserver(this) { if (resumed) refresh() }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        handler.removeCallbacks(refreshLoop)
        handler.post(refreshLoop)
    }
    override fun onPause() {
        resumed = false
        handler.removeCallbacks(refreshLoop)
        if (::observer.isInitialized) observer.stop()
        super.onPause()
    }
    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::observer.isInitialized) observer.stop()
        super.onDestroy()
    }
    private fun reportText(): String =
        "Phone 0.1.19 voicemail diagnostics\nNo personal identifiers or message content.\n\n" +
            observer.report() + "\n" + Diag.summary(this) + "\n" + Diag.evidence(this)

    private fun refresh() {
        if (!::observer.isInitialized) return
        val label = if (observer.isActive) "OK: Stop monitor" else "OK: Start monitor"
        if (actionLabel.text.toString() != label) actionLabel.text = label
        val updated = reportText()
        if (report.text.toString() != updated) report.text = updated
    }

    private fun exportReport() {
        if (exporting) return
        exporting = true
        val snapshot = reportText().toByteArray(Charsets.UTF_8)
        ensureBackgroundThread {
            val output = runCatching {
                PortFiles.writeSafely(this, PortFiles.LOCATION_DOWNLOAD,
                    "Phone-voicemail-diagnostics-0.1.19.txt", "text/plain") { it.write(snapshot) }
            }
            runOnUiThread {
                exporting = false
                if (!isFinishing && !isDestroyed) Toast.makeText(this,
                    output.fold({ "Saved Download/" + it.name }, { "Could not export diagnostics" }),
                    Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> { if (down) scroll.smoothScrollBy(0, -dp(58)); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) scroll.smoothScrollBy(0, dp(58)); return true }
            KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) scroll.smoothScrollBy(0, -scroll.height.coerceAtLeast(dp(58))); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) scroll.smoothScrollBy(0, scroll.height.coerceAtLeast(dp(58))); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (event.action == KeyEvent.ACTION_UP && resumed && !event.isCanceled) {
                    if (observer.isActive) observer.stop() else observer.start()
                    refresh()
                }
                return true
            }
            KeyEvent.KEYCODE_SOFT_LEFT -> { if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) exportReport(); return true }
            KeyEvent.KEYCODE_SOFT_RIGHT, KeyEvent.KEYCODE_BACK -> { if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) finish(); return true }
        }
        return super.dispatchKeyEvent(event)
    }
}
