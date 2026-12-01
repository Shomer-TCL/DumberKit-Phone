package org.fossify.phone.helpers

import android.content.Context
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import org.fossify.phone.R
import org.fossify.phone.extensions.config
import kotlin.math.abs
import kotlin.math.max

/**
 * Tells when the flip of a flip phone opens or closes, during a call. Android has no one way for apps to know this,
 * so it listens to whatever the phone offers:
 * - a hinge angle sensor (Android 11 and up, foldables and some flips);
 * - a sensor whose name says hall, flip, lid or cover (a magnet sensor in the hinge). Its value for "open" is learned
 *   whenever a key of the inner keypad is pressed, since the keypad can only be pressed with the flip open;
 * - the "keyboard hidden" or "navigation hidden" change Android sends when a lid switch is set up to hide the keys.
 * Phones that keep the flip to themselves (some do) send none of these; then the display going off and on during a
 * call stands in for the flip (FlipScreenFallback), until Android reports a lid change itself.
 */
class FlipWatcher(private val context: Context, private val onFlip: (open: Boolean) -> Unit) : SensorEventListener {
    companion object {
        private const val HINGE_OPEN_DEGREES = 90f
        private const val LEARN_EVERY_MS = 30_000L
        private val NAME_HINTS = listOf("hall", "flip", "lid", "cover", "hinge")

        /** When a real flip signal (sensor or lid change, not the display fallback) last said the flip closed. */
        @Volatile
        var lastRealCloseAt = 0L
            private set

        private fun markRealClose(open: Boolean) {
            if (!open) lastRealCloseAt = android.os.SystemClock.elapsedRealtime()
        }

        fun findSensor(context: Context): Sensor? {
            val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return null
            val all = try {
                manager.getSensorList(Sensor.TYPE_ALL)
            } catch (e: Exception) {
                emptyList()
            }
            val hinge = all.filter { it.type == Sensor.TYPE_HINGE_ANGLE }
            val named = all.filter { sensor ->
                val text = "${sensor.name} ${sensor.stringType}".lowercase()
                sensor.type != Sensor.TYPE_HINGE_ANGLE && NAME_HINTS.any { text.contains(it) }
            }
            // the wake-up kind keeps reporting while the screen is off
            return (hinge.sortedByDescending { it.isWakeUpSensor } + named.sortedByDescending { it.isWakeUpSensor }).firstOrNull()
        }

        /** One line for the settings: which flip signal this phone gives, as far as the app can see. */
        fun describe(context: Context): String {
            val sensor = findSensor(context)
            return when {
                sensor == null -> context.getString(R.string.port_flip_status_none)
                sensor.type == Sensor.TYPE_HINGE_ANGLE -> context.getString(R.string.port_flip_status_hinge, sensor.name)
                context.config.flipSensorOpenValue.isNaN() || context.config.flipSensorName != sensor.name ->
                    context.getString(R.string.port_flip_status_learning, sensor.name)

                else -> context.getString(R.string.port_flip_status_ready, sensor.name)
            }
        }

        /** The flip is open right now (a key of the inner keypad was pressed): remember what the sensor says. */
        private var lastLearnAt = 0L

        fun learnOpen(context: Context) {
            val now = android.os.SystemClock.uptimeMillis()
            if (lastLearnAt != 0L && now - lastLearnAt < LEARN_EVERY_MS) {
                return
            }
            lastLearnAt = now
            val sensor = findSensor(context) ?: return
            if (sensor.type == Sensor.TYPE_HINGE_ANGLE) {
                return
            }
            val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
            val appContext = context.applicationContext
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    manager.unregisterListener(this)
                    appContext.config.flipSensorOpenValue = event.values.firstOrNull() ?: return
                    appContext.config.flipSensorName = sensor.name
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            }
            // an on-change sensor gives its current value right away; stop listening after a moment either way
            if (manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)) {
                Handler(Looper.getMainLooper()).postDelayed({ manager.unregisterListener(listener) }, 2000)
            }
        }
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private var sensor: Sensor? = null
    private var lastOpen: Boolean? = null
    private var keyboardHidden = Configuration.HARDKEYBOARDHIDDEN_UNDEFINED
    private var navigationHidden = Configuration.NAVIGATIONHIDDEN_UNDEFINED
    private var fallback: FlipScreenFallback? = null

    fun start() {
        val configuration = context.resources.configuration
        keyboardHidden = configuration.hardKeyboardHidden
        navigationHidden = configuration.navigationHidden
        sensor = findSensor(context)
        sensor?.let { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        if (sensor == null) {
            fallback = FlipScreenFallback(context) { open -> changed(open) }.also { it.start() }
        }
    }

    fun stop() {
        fallback?.stop()
        fallback = null
        sensorManager?.unregisterListener(this)
        sensor = null
        lastOpen = null
    }

    /** From the service's onConfigurationChanged: a lid switch may show up as the keys being hidden or shown. */
    fun onConfigurationChanged(configuration: Configuration) {
        if (configuration.hardKeyboardHidden != keyboardHidden && configuration.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_UNDEFINED) {
            keyboardHidden = configuration.hardKeyboardHidden
            stopFallback()
            markRealClose(keyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO)
            changed(keyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO)
        } else if (configuration.navigationHidden != navigationHidden && configuration.navigationHidden != Configuration.NAVIGATIONHIDDEN_UNDEFINED) {
            navigationHidden = configuration.navigationHidden
            stopFallback()
            markRealClose(navigationHidden == Configuration.NAVIGATIONHIDDEN_NO)
            changed(navigationHidden == Configuration.NAVIGATIONHIDDEN_NO)
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val current = sensor ?: return
        val value = event.values.firstOrNull() ?: return
        val open = if (current.type == Sensor.TYPE_HINGE_ANGLE) {
            value >= HINGE_OPEN_DEGREES
        } else {
            val openValue = context.config.flipSensorOpenValue
            // not learned yet (or another sensor): better do nothing than end a call when the flip opens
            if (openValue.isNaN() || context.config.flipSensorName != current.name) {
                return
            }
            abs(value - openValue) <= max(0.5f, abs(openValue) * 0.25f)
        }
        if (open != lastOpen) markRealClose(open)
        report(open)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /** Android reports the lid itself: the display changes no longer stand in for it. */
    private fun stopFallback() {
        fallback?.stop()
        fallback = null
    }

    /** A change Android announced itself: it counts even as the first thing heard. */
    private fun changed(open: Boolean) {
        val previous = lastOpen
        lastOpen = open
        if (previous != open) {
            onFlip(open)
        }
    }

    /** Reports changes only: the first reading just sets where the flip stands. */
    private fun report(open: Boolean) {
        val previous = lastOpen
        lastOpen = open
        if (previous != null && previous != open) {
            onFlip(open)
        }
    }
}
