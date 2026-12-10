package com.shomer.phone.helpers

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.Connection
import android.telecom.InCallService
import android.telecom.VideoProfile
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
        private var call: Call? = null
        private val calls = mutableListOf<Call>()
        private val listeners = CopyOnWriteArraySet<CallManagerListener>()

        fun onCallAdded(call: Call) {
            dtmf.retainOnly(call)
            this.call = call
            calls.add(call)
            for (listener in listeners) {
                listener.onPrimaryCallChanged(call)
            }
            call.registerCallback(object : Call.Callback() {
                override fun onStateChanged(call: Call, state: Int) {
                    updateState()
                }

                override fun onDetailsChanged(call: Call, details: Call.Details) {
                    updateState()
                }

                override fun onConferenceableCallsChanged(call: Call, conferenceableCalls: MutableList<Call>) {
                    updateState()
                }

                // the network says the other side put this call on hold (not every network sends it)
                override fun onConnectionEvent(call: Call, event: String, extras: android.os.Bundle?) {
                    when (event) {
                        Connection.EVENT_CALL_REMOTELY_HELD -> remotelyHeldCalls.add(call)
                        Connection.EVENT_CALL_REMOTELY_UNHELD -> remotelyHeldCalls.remove(call)
                        else -> return
                    }
                    updateState()
                }
            })
        }

        private val remotelyHeldCalls = mutableSetOf<Call>()

        /** True when the other side has put the current call on hold. */
        fun isRemotelyHeld() = call != null && call in remotelyHeldCalls

        fun onCallRemoved(call: Call) {
            remotelyHeldCalls.remove(call)
            if (call == sleepTimerCall) {
                setSleepTimer(0)
            }
            calls.remove(call)
            updateState()
        }

        // ---- sleep timer: hang up this call by itself after a set time ----
        private val sleepTimerHandler = Handler(Looper.getMainLooper())
        private var sleepTimerCall: Call? = null

        /** Wall clock time the call will be hung up at, 0 with no timer. */
        var sleepTimerEndsAt = 0L
            private set

        fun setSleepTimer(minutes: Int) {
            sleepTimerHandler.removeCallbacksAndMessages(null)
            sleepTimerCall = null
            sleepTimerEndsAt = 0L
            val target = call ?: return
            if (minutes <= 0) {
                return
            }

            val delay = minutes * 60_000L
            sleepTimerCall = target
            sleepTimerEndsAt = System.currentTimeMillis() + delay
            sleepTimerHandler.postDelayed({
                val state = target.getStateCompat()
                if (state != Call.STATE_DISCONNECTED && state != Call.STATE_DISCONNECTING) {
                    target.disconnect()
                }
                sleepTimerCall = null
                sleepTimerEndsAt = 0L
            }, delay)
        }

        fun onAudioStateChanged(audioState: CallAudioState) {
            val route = AudioRoute.fromRoute(audioState.route) ?: return
            for (listener in listeners) {
                listener.onAudioStateChanged(route)
            }
        }

        /** True while a call is ringing, dialing, held or talking: the green key then goes back to it. */
        fun hasActiveCall(): Boolean = getPhoneState() != NoCall

        fun getPhoneState(): PhoneState {
            return when (calls.size) {
                0 -> NoCall
                1 -> SingleCall(calls.first())
                2 -> {
                    val ringing = calls.find { it.getStateCompat() == Call.STATE_RINGING }
                    if (ringing != null) {
                        return TwoCalls(ringing, calls.first { it != ringing })
                    }
                    val active = calls.find { it.getStateCompat() == Call.STATE_ACTIVE }
                    val newCall = calls.find { it.getStateCompat() == Call.STATE_CONNECTING || it.getStateCompat() == Call.STATE_DIALING }
                    val onHold = calls.find { it.getStateCompat() == Call.STATE_HOLDING }
                    if (active != null && newCall != null) {
                        TwoCalls(newCall, active)
                    } else if (newCall != null && onHold != null) {
                        TwoCalls(newCall, onHold)
                    } else if (active != null && onHold != null) {
                        TwoCalls(active, onHold)
                    } else {
                        TwoCalls(calls[0], calls[1])
                    }
                }

                else -> {
                    val conference = calls.find { it.isConference() } ?: return NoCall
                    val secondCall = if (conference.children.size + 1 != calls.size) {
                        calls.filter { !it.isConference() }
                            .subtract(conference.children.toSet())
                            .firstOrNull()
                    } else {
                        null
                    }
                    if (secondCall == null) {
                        SingleCall(conference)
                    } else {
                        val newCallState = secondCall.getStateCompat()
                        if (newCallState == Call.STATE_ACTIVE || newCallState == Call.STATE_CONNECTING || newCallState == Call.STATE_DIALING) {
                            TwoCalls(secondCall, conference)
                        } else {
                            TwoCalls(conference, secondCall)
                        }
                    }
                }
            }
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

        fun setAudioRoute(newRoute: Int) {
            inCallService?.setAudioRoute(newRoute)
        }

        private fun updateState() {
            val primaryCall = when (val phoneState = getPhoneState()) {
                is NoCall -> null
                is SingleCall -> phoneState.call
                is TwoCalls -> phoneState.active
            }
            dtmf.retainOnly(primaryCall)
            var notify = true
            if (primaryCall == null) {
                call = null
            } else if (primaryCall != call) {
                call = primaryCall
                for (listener in listeners) {
                    listener.onPrimaryCallChanged(primaryCall)
                }
                notify = false
            }
            if (notify) {
                for (listener in listeners) {
                    listener.onStateChanged()
                }
            }

            // remove all disconnected calls manually in case they are still here
            calls.removeAll { it.getStateCompat() == Call.STATE_DISCONNECTED }
        }

        internal fun hasLiveCallForNotification(): Boolean =
            calls.any { CallNotificationPolicy.isLive(it.getStateCompat()) }

        fun getPrimaryCall(): Call? {
            return call
        }

        fun getConferenceCalls(): List<Call> {
            return calls.find { it.isConference() }?.children ?: emptyList()
        }

        fun accept() {
            call?.answer(VideoProfile.STATE_AUDIO_ONLY)
        }

        /** Another call is waiting: true while one rings and another goes on or is on hold. */
        fun hasWaitingCall() = calls.size > 1 && getState() == Call.STATE_RINGING

        /** Hangs up every other call, then answers the ringing one. */
        fun acceptAndEndOthers() {
            val ringing = call ?: return
            calls.filter { it != ringing && it.getStateCompat() != Call.STATE_DISCONNECTED }.forEach { it.disconnect() }
            ringing.answer(VideoProfile.STATE_AUDIO_ONLY)
        }

        fun reject() {
            if (call != null) {
                val state = getState()
                if (state == Call.STATE_RINGING) {
                    call!!.reject(false, null)
                } else if (state != Call.STATE_DISCONNECTED && state != Call.STATE_DISCONNECTING) {
                    call!!.disconnect()
                }
            }
        }

        /** Declines a ringing call; Telecom has the default messages app send [message] to the caller. */
        fun rejectWithMessage(message: String) {
            if (call != null && getState() == Call.STATE_RINGING) {
                call!!.reject(true, message)
            } else {
                reject()
            }
        }

        fun canToggleHold(): Boolean = call?.let(::canToggleHold) == true

        private fun canToggleHold(target: Call): Boolean =
            CallControlPolicy.canToggleHold(target.getStateCompat(), target.hasCapability(Call.Details.CAPABILITY_HOLD))

        /** True means the request was sent, not that Telecom has changed the call state. */
        fun toggleHold(): Boolean {
            val target = call?.takeIf(::canToggleHold) ?: return false
            return requestCallControl {
                if (target.getStateCompat() == Call.STATE_HOLDING) target.unhold() else target.hold()
            }
        }

        fun canSwap(): Boolean = call?.let { swapTarget(it) != null } == true

        private fun swapTarget(primary: Call): Call? = calls.firstOrNull {
            it !== primary && CallControlPolicy.canSwap(primary.getStateCompat(), it.getStateCompat(),
                it.hasCapability(Call.Details.CAPABILITY_HOLD))
        }

        fun swap(): Boolean {
            val primary = call ?: return false
            val target = swapTarget(primary) ?: return false
            return requestCallControl { target.unhold() }
        }

        private fun conferenceableTarget(primary: Call): Call? = primary.conferenceableCalls.firstOrNull {
            it !== primary && it in calls && CallNotificationPolicy.isLive(it.getStateCompat())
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
}

sealed class PhoneState
object NoCall : PhoneState()
class SingleCall(val call: Call) : PhoneState()
class TwoCalls(val active: Call, val onHold: Call) : PhoneState()
