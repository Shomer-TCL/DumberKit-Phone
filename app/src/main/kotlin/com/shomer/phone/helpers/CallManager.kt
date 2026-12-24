package com.shomer.phone.helpers

import android.annotation.SuppressLint
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.Connection
import android.telecom.InCallService
import android.telecom.VideoProfile
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import com.shomer.phone.extensions.getStateCompat
import com.shomer.phone.extensions.hasCapability
import com.shomer.phone.extensions.isConference
import com.shomer.phone.models.AudioRoute
import java.util.concurrent.CopyOnWriteArraySet

// inspired by https://github.com/Chooloo/call_manage
class CallManager {
    companion object {
        @SuppressLint("StaticFieldLeak")
        var inCallService: InCallService? = null
            private set
        private var lastPrimary: Call? = null
        private val call get() = rankedCalls().firstOrNull()
        private val calls = mutableListOf<Call>()
        private val callbacks = java.util.IdentityHashMap<Call, Call.Callback>()
        private val listeners = CopyOnWriteArraySet<CallManagerListener>()
        private val main = Handler(Looper.getMainLooper())

        /** All mutations and UI callbacks are on main, scoped to this exact binding. */
        fun onCallAdded(owner: InCallService, call: Call, onChanged: () -> Unit) {
            if (inCallService !== owner) {
                clearBinding()
                inCallService = owner
            }
            if (callbacks.containsKey(call)) return
            val callback = object : Call.Callback() {
                private fun isCurrent() = inCallService === owner && callbacks[call] === this
                private fun changed() {
                    if (!isCurrent()) return
                    updateState()
                    onChanged()
                }

                override fun onStateChanged(call: Call, state: Int) {
                    if (isCurrent() && state == Call.STATE_HOLDING) holdRefusedCalls.remove(call)
                    changed()
                }

                override fun onDetailsChanged(call: Call, details: Call.Details) = changed()
                override fun onParentChanged(call: Call, parent: Call?) = changed()
                override fun onChildrenChanged(call: Call, children: MutableList<Call>) = changed()
                override fun onConferenceableCallsChanged(call: Call, conferenceableCalls: MutableList<Call>) = changed()
                override fun onCallDestroyed(call: Call) = changed()

                override fun onConnectionEvent(call: Call, event: String, extras: android.os.Bundle?) {
                    if (!isCurrent()) return
                    when (event) {
                        Connection.EVENT_CALL_REMOTELY_HELD -> remotelyHeldCalls.add(call)
                        Connection.EVENT_CALL_REMOTELY_UNHELD -> remotelyHeldCalls.remove(call)
                        EVENT_CALL_HOLD_FAILED -> holdRefusedCalls.add(call)
                        else -> return
                    }
                    changed()
                }
            }
            calls.add(call)
            callbacks[call] = callback
            call.registerCallback(callback, main)
            updateState()
        }

        private val remotelyHeldCalls = mutableSetOf<Call>()

        /** Connection.EVENT_CALL_HOLD_FAILED, which the SDK has only since Android 12; the phone sends it before that. */
        private const val EVENT_CALL_HOLD_FAILED = "android.telecom.event.CALL_HOLD_FAILED"

        /** Calls whose last hold request was turned down, or never answered. */
        private val holdRefusedCalls = mutableSetOf<Call>()

        fun isRemotelyHeld() = call?.let { it in remotelyHeldCalls } == true

        fun onCallRemoved(owner: InCallService, call: Call): Boolean {
            if (inCallService !== owner) return false
            val callback = callbacks.remove(call) ?: return false
            call.unregisterCallback(callback)
            remotelyHeldCalls.remove(call)
            holdRefusedCalls.remove(call)
            cancelSleepTimer(call)
            calls.removeAll { it === call }
            for (listener in listeners) listener.onCallRemoved(call)
            updateState()
            return true
        }

        /** Telecom can unbind while its final callbacks are queued. Older services cannot clear a new binding. */
        fun detach(owner: InCallService): Boolean {
            if (inCallService !== owner) return false
            clearBinding()
            updateState()
            return true
        }

        private fun clearBinding() {
            dtmf.cancel()
            callbacks.forEach { (target, callback) -> runCatching { target.unregisterCallback(callback) } }
            callbacks.clear()
            calls.clear()
            remotelyHeldCalls.clear()
            holdRefusedCalls.clear()
            sleepTimers.clear()
            sleepTimerHandler.removeCallbacksAndMessages(null)
            inCallService = null
        }

        private val sleepTimerHandler = Handler(Looper.getMainLooper())
        private data class SleepTimer(val endsAt: Long, val task: Runnable)
        private val sleepTimers = java.util.IdentityHashMap<Call, SleepTimer>()

        fun sleepTimerEndsAtFor(target: Call): Long = sleepTimers[target]?.endsAt ?: 0L

        fun setSleepTimer(target: Call, minutes: Int): Boolean {
            if (!isPrimaryLive(target) || target.getStateCompat() !in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING)) return false
            cancelSleepTimer(target)
            if (minutes <= 0) return true
            val delay = minutes * 60_000L
            val task = Runnable {
                sleepTimers.remove(target)
                if (isLiveAttached(target)) requestCallControl { target.disconnect() }
                updateState()
            }
            sleepTimers[target] = SleepTimer(System.currentTimeMillis() + delay, task)
            sleepTimerHandler.postDelayed(task, delay)
            return true
        }

        private fun cancelSleepTimer(target: Call) {
            sleepTimers.remove(target)?.let { sleepTimerHandler.removeCallbacks(it.task) }
        }

        fun onAudioStateChanged(audioState: CallAudioState) {
            val route = AudioRoute.fromRoute(audioState.route) ?: return
            for (listener in listeners) {
                listener.onAudioStateChanged(route)
            }
        }

        fun hasActiveCall(): Boolean = hasLiveCallForNotification()

        fun hasAttachedCalls(owner: InCallService): Boolean = inCallService === owner && calls.isNotEmpty()

        private fun rankedCalls() = CallTopology.rankedRoots(calls, lastPrimary, { it.getStateCompat() }, { it.parent })

        fun getPhoneState(): PhoneState {
            val ranked = rankedCalls()
            val primary = ranked.firstOrNull() ?: return NoCall
            return ranked.getOrNull(1)?.let { TwoCalls(primary, it) } ?: SingleCall(primary)
        }

        internal fun isLiveAttached(target: Call): Boolean =
            callbacks.containsKey(target) && CallTopology.isLive(target.getStateCompat())

        internal fun isPrimaryLive(target: Call): Boolean = target === call && isLiveAttached(target)

        fun canAddCall(): Boolean = inCallService?.canAddCall() == true

        fun onCanAddCallChanged(canAdd: Boolean) {
            for (listener in listeners) listener.onCanAddCallChanged(canAdd)
        }

        private fun getCallAudioState() = inCallService?.callAudioState

        fun getSupportedAudioRoutes(): Array<AudioRoute> {
            return AudioRoute.values().filter {
                val supportedRouteMask = getCallAudioState()?.supportedRouteMask
                if (supportedRouteMask != null) {
                    supportedRouteMask and it.route == it.route
                } else {
                    false
                }
            }.toTypedArray()
        }

        fun getCallAudioRoute() = AudioRoute.fromRoute(getCallAudioState()?.route)

        fun isMuted(): Boolean = getCallAudioState()?.isMuted == true

        fun setMuted(target: Call, muted: Boolean): Boolean {
            val owner = inCallService ?: return false
            if (!isPrimaryLive(target)) return false
            return requestCallControl { owner.setMuted(muted) }
        }

        fun setAudioRouteFor(target: Call, route: Int): Boolean {
            val owner = inCallService ?: return false
            if (!isPrimaryLive(target)) return false
            val mask = getCallAudioState()?.supportedRouteMask ?: return false
            val supported = when (route) {
                CallAudioState.ROUTE_WIRED_OR_EARPIECE -> mask and route != 0
                else -> AudioRoute.fromRoute(route) != null && mask and route == route
            }
            return supported && requestCallControl { owner.setAudioRoute(route) }
        }

        private fun updateState() {
            val primary = call
            dtmf.retainOnly(primary)
            if (primary !== lastPrimary && primary != null) {
                lastPrimary = primary
                for (listener in listeners) listener.onPrimaryCallChanged(primary)
            } else {
                lastPrimary = primary
                for (listener in listeners) listener.onStateChanged()
            }
        }

        internal fun hasLiveCallForNotification(): Boolean =
            calls.any { CallTopology.isLive(it.getStateCompat()) }

        fun getPrimaryCall(): Call? = call

        fun getConferenceCalls(): List<Call> = rankedCalls().firstOrNull { it.isConference() }
            ?.children?.filter(::isLiveAttached).orEmpty()

        internal fun acceptRinging(target: Call): Boolean =
            canAnswerWithoutEnding(target) &&
                requestCallControl { target.answer(VideoProfile.STATE_AUDIO_ONLY) }

        fun canAnswerWithoutEnding(target: Call): Boolean {
            if (!isPrimaryLive(target) || target.getStateCompat() != Call.STATE_RINGING) return false
            val others = rankedCalls().filterNot { it === target }.map {
                it.getStateCompat() to survivesOtherCall(it, target)
            }
            return CallTopology.canAnswerWithoutEnding(others)
        }

        /** True when a separate live root is present; conference children aren't waiting calls. */
        fun hasWaitingCall() = rankedCalls().let { it.size > 1 && it.first().getStateCompat() == Call.STATE_RINGING }

        fun reject() { call?.let(::rejectExact) }

        internal fun rejectExact(target: Call): Boolean =
            isPrimaryLive(target) && requestCallControl {
                if (target.getStateCompat() == Call.STATE_RINGING) target.reject(false, null)
                else target.disconnect()
            }

        internal fun holdStatus(): CallControlPolicy.Hold = call?.let(::holdStatus) ?: CallControlPolicy.Hold.NOT_CONNECTED

        private fun holdStatus(target: Call): CallControlPolicy.Hold {
            val holdable = target.hasCapability(Call.Details.CAPABILITY_HOLD)
            return CallControlPolicy.hold(target.getStateCompat(), holdable, !holdable && isEmergency(target))
        }

        fun canToggleHold(): Boolean = holdStatus() == CallControlPolicy.Hold.READY

        fun isHoldRefused(target: Call): Boolean = target in holdRefusedCalls

        /** The phone gave no answer to a hold request in time. */
        fun markHoldRefused(target: Call) {
            if (isLiveAttached(target) && target.getStateCompat() == Call.STATE_ACTIVE) holdRefusedCalls.add(target)
        }

        private fun survivesOtherCall(target: Call, other: Call): Boolean {
            val holdable = target.hasCapability(Call.Details.CAPABILITY_HOLD)
            val account = target.details?.accountHandle
            return CallControlPolicy.survivesOtherCall(holdable, account != null && account == other.details?.accountHandle,
                !holdable && isEmergency(target), target in holdRefusedCalls)
        }

        private fun isEmergency(target: Call): Boolean {
            val details = target.details ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                details.hasProperty(Call.Details.PROPERTY_NETWORK_IDENTIFIED_EMERGENCY_CALL)) return true
            val number = details.handle?.takeIf { it.scheme == "tel" }?.schemeSpecificPart ?: return false
            return runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    inCallService?.getSystemService(TelephonyManager::class.java)?.isEmergencyNumber(number) == true
                else @Suppress("DEPRECATION") PhoneNumberUtils.isEmergencyNumber(number)
            }.getOrDefault(false)
        }

        /** True means the request was sent, not that Telecom has changed the call state. */
        fun toggleHold(): Boolean {
            val target = call?.takeIf { holdStatus(it) == CallControlPolicy.Hold.READY } ?: return false
            holdRefusedCalls.remove(target)
            return requestCallControl {
                if (target.getStateCompat() == Call.STATE_HOLDING) target.unhold() else target.hold()
            }
        }

        fun canSwap(): Boolean = call?.let { swapTarget(it) != null } == true

        private fun swapTarget(primary: Call): Call? = rankedCalls().firstOrNull {
            it !== primary && CallControlPolicy.canSwap(primary.getStateCompat(), it.getStateCompat(),
                survivesOtherCall(primary, it))
        }

        fun swap(): Boolean {
            val primary = call ?: return false
            val target = swapTarget(primary) ?: return false
            return requestCallControl { target.unhold() }
        }

        private fun conferenceableTarget(primary: Call): Call? = primary.conferenceableCalls.firstOrNull {
            it !== primary && isLiveAttached(it)
        }

        fun canMerge(): Boolean = call?.let {
            CallControlPolicy.canMerge(it.getStateCompat(), conferenceableTarget(it) != null,
                it.hasCapability(Call.Details.CAPABILITY_MERGE_CONFERENCE))
        } == true

        fun merge(): Boolean {
            val primary = call ?: return false
            val other = conferenceableTarget(primary)
            val canMergeConference = primary.hasCapability(Call.Details.CAPABILITY_MERGE_CONFERENCE)
            if (!CallControlPolicy.canMerge(primary.getStateCompat(), other != null, canMergeConference)) return false
            return requestCallControl {
                if (other != null) primary.conference(other) else primary.mergeConference()
            }
        }

        private inline fun requestCallControl(action: () -> Unit): Boolean = try {
            action()
            true
        } catch (_: RuntimeException) {
            false
        }

        fun addListener(listener: CallManagerListener) {
            listeners.add(listener)
        }

        fun removeListener(listener: CallManagerListener) {
            listeners.remove(listener)
        }

        fun getState() = getPrimaryCall()?.getStateCompat()

        private val dtmfHandler = Handler(Looper.getMainLooper())
        private val dtmf = DtmfPulseQueue(
            toneMs = DIALPAD_TONE_LENGTH_MS,
            gapMs = 70L,
            schedule = { delay, action ->
                val callback = Runnable { action() }
                dtmfHandler.postDelayed(callback, delay)
                val cancel: () -> Unit = { dtmfHandler.removeCallbacks(callback) }
                cancel
            },
            isEligible = { target: Call -> target === call && target.getStateCompat() == Call.STATE_ACTIVE },
            startTone = { target, digit -> requestCallControl { target.playDtmfTone(digit) } },
            stopTone = { target -> requestCallControl { target.stopDtmfTone() } },
        )

        internal fun cancelPendingDtmf() = dtmf.cancel()

        fun keypad(char: Char): Boolean {
            val target = call ?: return false
            return dtmf.enqueue(target, char)
        }
    }
}

interface CallManagerListener {
    fun onStateChanged()
    fun onAudioStateChanged(audioState: AudioRoute)
    fun onPrimaryCallChanged(call: Call)
    fun onCallRemoved(call: Call) {}
    fun onCanAddCallChanged(canAdd: Boolean) {}
}

sealed class PhoneState
object NoCall : PhoneState()
class SingleCall(val call: Call) : PhoneState()
class TwoCalls(val active: Call, val onHold: Call) : PhoneState()
