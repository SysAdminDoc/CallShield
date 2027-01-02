package com.sysadmindoc.callshield.service.senior

import android.app.AppOpsManager
import android.content.Context
import android.os.Build
import android.os.Process
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.InCallService
import android.util.Log
import androidx.annotation.RequiresApi
import com.sysadmindoc.callshield.data.EmergencyNumbers
import com.sysadmindoc.callshield.service.LiveCalls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * When an answered call goes to the speaker: an incoming call from someone the
 * person knows, the first time it connects, and only while the sound is on the
 * earpiece. A Bluetooth or wired headset is left alone, and so is a call the
 * person already moved back to the earpiece.
 */
internal object SpeakerOnAnswer {
    @Suppress("LongParameterList")
    fun shouldSwitch(
        turnOnSpeaker: Boolean,
        incoming: Boolean,
        knownCaller: Boolean,
        alreadySwitched: Boolean,
        active: Boolean,
        route: Int,
        supportedRoutes: Int,
    ): Boolean =
        turnOnSpeaker &&
            incoming &&
            knownCaller &&
            !alreadySwitched &&
            active &&
            route == CallAudioState.ROUTE_EARPIECE &&
            supportedRoutes and CallAudioState.ROUTE_SPEAKER != 0
}

/**
 * Whether Android lets CallShield move a call's sound. MANAGE_ONGOING_CALLS is
 * an app op with no screen to grant it, so it takes one command from a
 * computer. Android 11 and older have no such grant for an app that isn't the
 * phone app.
 */
internal object SpeakerAccess {
    private const val OP_MANAGE_ONGOING_CALLS = "android:manage_ongoing_calls"

    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    fun granted(context: Context): Boolean {
        if (!supported) return false
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        return try {
            appOps.unsafeCheckOpNoThrow(OP_MANAGE_ONGOING_CALLS, Process.myUid(), context.packageName) ==
                AppOpsManager.MODE_ALLOWED
        } catch (e: IllegalArgumentException) {
            Log.w("SpeakerAccess", "This Android doesn't know the ongoing calls op", e)
            false
        }
    }

    fun adbCommand(packageName: String): String = "adb shell appops set $packageName MANAGE_ONGOING_CALLS allow"
}

/**
 * Senior care's speaker on answer. Telecom binds this as a non-UI in-call
 * service once MANAGE_ONGOING_CALLS is allowed (see [SpeakerAccess]): the phone
 * app keeps its own call screen, and this only asks for the speaker route.
 * It also hands every call to [LiveCalls], which ends the call from a number
 * the user blocks and starts a placed call's time limit at its answer.
 * Callbacks arrive on the main thread, and every map here stays there.
 */
class SpeakerInCallService : InCallService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val knownCallers = mutableMapOf<Call, Deferred<Boolean>>()
    private val callbacks = mutableMapOf<Call, Call.Callback>()
    private val switched = mutableSetOf<Call>()

    internal val sound: CallSound by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            EndpointSound(
                current = { currentCallEndpoint },
                request = { endpoint, answer -> requestCallEndpointChange(endpoint, mainExecutor, answer) },
            )
        } else {
            // Before Android 14 the audio state and its route are all there is.
            @Suppress("DEPRECATION")
            RouteSound(state = { callAudioState }, setRoute = { setAudioRoute(it) })
        }
    }
    private val lines = mutableMapOf<Call, Pair<LiveCalls.Line, Call.Callback>>()

    override fun onCreate() {
        super.onCreate()
        LiveCalls.connected(true)
    }

    override fun onCallAdded(call: Call) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) watch(call)
        if (call.details.callDirection != Call.Details.DIRECTION_INCOMING) return
        val handle = call.details.handle
        val number = handle?.schemeSpecificPart.orEmpty()
        val app = applicationContext
        knownCallers[call] =
            scope.async {
                SeniorCare.settings(app).turnOnSpeaker &&
                    number.isNotBlank() &&
                    (SeniorCallers.contactName(app, number) != null || SeniorCallers.trustedEntry(app, number) != null)
            }
        val callback =
            object : Call.Callback() {
                override fun onStateChanged(
                    call: Call,
                    state: Int,
                ) {
                    if (state == Call.STATE_ACTIVE) onAnswered(call)
                }
            }
        callbacks[call] = callback
        call.registerCallback(callback)
    }

    override fun onCallRemoved(call: Call) {
        lines.remove(call)?.let { (line, callback) ->
            call.unregisterCallback(callback)
            LiveCalls.removed(line)
        }
        callbacks.remove(call)?.let(call::unregisterCallback)
        knownCallers.remove(call)?.cancel()
        switched.remove(call)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun onAvailableCallEndpointsChanged(availableEndpoints: List<CallEndpoint>) {
        (sound as? EndpointSound)?.available = availableEndpoints
    }

    override fun onDestroy() {
        LiveCalls.connected(false)
        lines.clear()
        scope.cancel()
        super.onDestroy()
    }

    /** Every call, either way, goes to [LiveCalls] with each change of state. */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun watch(call: Call) {
        val app = applicationContext
        val line = TelecomLine(app, call)
        val callback =
            object : Call.Callback() {
                override fun onStateChanged(
                    call: Call,
                    state: Int,
                ) {
                    LiveCalls.stateChanged(app, line)
                }
            }
        lines[call] = line to callback
        call.registerCallback(callback)
        LiveCalls.added(app, line)
    }

    private fun onAnswered(call: Call) {
        val lookup = knownCallers[call] ?: return
        scope.launch {
            try {
                val known = lookup.await()
                // Telecom settles the answered call's route a moment after it goes
                // active; asking before then can lose to its own pick.
                delay(SETTLE_MS)
                val route = sound.route
                val supported = sound.supportedRoutes

                // Call.getState is deprecated for Details.getState, which needs Android 12.
                @Suppress("DEPRECATION")
                val state = call.state
                val switch =
                    SpeakerOnAnswer.shouldSwitch(
                        turnOnSpeaker = true,
                        incoming = true,
                        knownCaller = known,
                        alreadySwitched = call in switched,
                        active = state == Call.STATE_ACTIVE && call in callbacks,
                        route = route,
                        supportedRoutes = supported,
                    )
                if (switch) {
                    switched += call
                    sound.moveToSpeaker()
                } else {
                    // No number in the line, only what decided it, for "why didn't it switch?".
                    Log.i(SPEAKER_TAG, "Answered call left as is: known=$known route=$route supported=$supported")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                Log.w(SPEAKER_TAG, "Couldn't move the call to the speaker", e)
            }
        }
    }

    private companion object {
        const val SETTLE_MS = 500L
    }
}

/** A Telecom call as [LiveCalls] sees it. Call.Details.getCallDirection needs Android 10. */
@RequiresApi(Build.VERSION_CODES.Q)
private class TelecomLine(
    private val context: Context,
    private val call: Call,
) : LiveCalls.Line {
    override val number: String
        get() =
            call.details.handle
                ?.schemeSpecificPart
                .orEmpty()

    override val outgoing: Boolean
        get() = call.details.callDirection == Call.Details.DIRECTION_OUTGOING

    // Call.getState is deprecated for Details.getState, which needs Android 12.
    @Suppress("DEPRECATION")
    override val state: Int
        get() = call.state

    override val emergency: Boolean
        // An unknown answer counts as an emergency number, so it's never hung up.
        get() = EmergencyNumbers.isEmergency(context, number, ifUnknown = true)

    override fun reject() = call.reject(false, null)

    override fun disconnect() = call.disconnect()
}
