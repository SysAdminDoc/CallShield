package com.sysadmindoc.callshield.service.senior

import android.os.Build
import android.os.OutcomeReceiver
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.CallEndpointException
import android.util.Log
import androidx.annotation.RequiresApi

/** Where a call's sound is and could go, as CallAudioState routes, and the way to move it to the speaker. */
internal interface CallSound {
    val route: Int
    val supportedRoutes: Int

    /** Asks Telecom for the speaker and logs what came of it, without a number in the line. */
    fun moveToSpeaker()
}

/** Android 13 and older: Telecom takes a route and never says whether it followed. */
internal class RouteSound(
    private val state: () -> CallAudioState?,
    private val setRoute: (Int) -> Unit,
) : CallSound {
    override val route: Int get() = state()?.route ?: 0

    override val supportedRoutes: Int get() = state()?.supportedRouteMask ?: 0

    override fun moveToSpeaker() {
        setRoute(CallAudioState.ROUTE_SPEAKER)
        Log.i(SPEAKER_TAG, "Asked for the speaker for an answered call from someone known")
    }
}

/** Android 14 and later: Telecom lists the endpoints a call can use and answers each request. */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
internal class EndpointSound(
    private val current: () -> CallEndpoint?,
    private val request: (CallEndpoint, OutcomeReceiver<Void?, CallEndpointException>) -> Unit,
) : CallSound {
    /** The endpoints Telecom last listed. */
    var available: List<CallEndpoint> = emptyList()

    override val route: Int get() = current()?.let(::routeOf) ?: 0

    override val supportedRoutes: Int get() = available.fold(0) { routes, endpoint -> routes or routeOf(endpoint) }

    override fun moveToSpeaker() {
        val speaker = available.firstOrNull { it.endpointType == CallEndpoint.TYPE_SPEAKER } ?: return
        request(
            speaker,
            object : OutcomeReceiver<Void?, CallEndpointException> {
                override fun onResult(result: Void?) {
                    Log.i(SPEAKER_TAG, "Answered call from someone known moved to the speaker")
                }

                override fun onError(error: CallEndpointException) {
                    Log.w(SPEAKER_TAG, "The phone didn't move the call to the speaker, code ${error.code}", error)
                }
            },
        )
    }

    private fun routeOf(endpoint: CallEndpoint): Int =
        when (endpoint.endpointType) {
            CallEndpoint.TYPE_EARPIECE -> CallAudioState.ROUTE_EARPIECE
            CallEndpoint.TYPE_BLUETOOTH -> CallAudioState.ROUTE_BLUETOOTH
            CallEndpoint.TYPE_WIRED_HEADSET -> CallAudioState.ROUTE_WIRED_HEADSET
            CallEndpoint.TYPE_SPEAKER -> CallAudioState.ROUTE_SPEAKER
            else -> 0
        }
}

internal const val SPEAKER_TAG = "SpeakerOnAnswer"
