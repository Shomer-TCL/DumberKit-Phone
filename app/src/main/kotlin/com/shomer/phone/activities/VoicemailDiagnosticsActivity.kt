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
import com.shomer.phone.helpers.VoicemailCarrierEnvironment
import com.shomer.phone.helpers.VoicemailDiagnosticSession
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.helpers.ensureBackgroundThread
import com.shomer.phone.R
import com.shomer.phone.BuildConfig

/** Viewer/exporter for the automatic, foreground-only Phone diagnostics. */
class VoicemailDiagnosticsActivity : SimpleActivity() {
    override val leftSoftkeyIsMenu = false
    private lateinit var scroll: ScrollView
    private lateinit var report: TextView
    private lateinit var actionLabel: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var resumed = false
    private var exporting = false
    private var sampling = false
    private var upstream = "Upstream carrier / radio snapshot: pending\n"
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
        actionLabel = text("OK: Refresh report", 13f, primary).apply {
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
            addView(report, android.widget.FrameLayout.LayoutParams(-1, -2))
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
        refresh()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        handler.removeCallbacks(refreshLoop)
        handler.post(refreshLoop)
        sampleUpstream()
    }
    override fun onPause() {
        resumed = false
        handler.removeCallbacks(refreshLoop)
        super.onPause()
    }
    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
    private fun reportText(snapshot: String = upstream): String =
        "Phone ${BuildConfig.VERSION_NAME} voicemail diagnostics\nNo personal identifiers or message content.\n\n" +
            VoicemailDiagnosticSession.report() + "\n" + Diag.summary(this) + "\n" + snapshot + "\n" + Diag.evidence(this)

    private fun sampleUpstream() {
        if (sampling) return
        sampling = true
        ensureBackgroundThread {
            val sample = runCatching { VoicemailCarrierEnvironment.capture(applicationContext) }
                .getOrDefault("Upstream carrier / radio snapshot: unavailable\n")
            runOnUiThread {
                sampling = false
                if (!isFinishing && !isDestroyed) {
                    upstream = sample
                    refresh()
                }
            }
        }
    }

    private fun refresh() {
        val updated = reportText()
        if (report.text.toString() != updated) report.text = updated
    }

    private fun exportReport() {
        if (exporting) return
        exporting = true
        // Export a fresh carrier sample; keep existing session and counters on the UI thread.
        val base = reportText("%%UPSTREAM%%")
        ensureBackgroundThread {
            val sample = runCatching { VoicemailCarrierEnvironment.capture(applicationContext) }
                .getOrDefault("Upstream carrier / radio snapshot: unavailable\n")
            val snapshot = base.replace("%%UPSTREAM%%", sample).toByteArray(Charsets.UTF_8)
            val output = runCatching {
                PortFiles.writeSafely(this, PortFiles.LOCATION_DOWNLOAD,
                    "Phone-voicemail-diagnostics-${BuildConfig.VERSION_NAME}.txt", "text/plain") { it.write(snapshot) }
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
                    sampleUpstream()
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
