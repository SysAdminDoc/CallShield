package com.sysadmindoc.callshield.service.senior

import android.os.OutcomeReceiver
import android.os.ParcelUuid
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.CallEndpointException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.util.UUID

/** Android 14 and later say whether the speaker request worked, so the log says moved only then. */
@RunWith(RobolectricTestRunner::class)
class SpeakerCallSoundTest {
    private val moved get() = ShadowLog.getLogsForTag(SPEAKER_TAG).any { "moved to the speaker" in it.msg }

    private fun endpoint(type: Int) = CallEndpoint("endpoint $type", type, ParcelUuid(UUID(0L, type.toLong())))

    @Test
    @Config(sdk = [34])
    fun `the speaker endpoint is asked for, and only Telecom's answer counts as moved`() {
        val earpiece = endpoint(CallEndpoint.TYPE_EARPIECE)
        val speaker = endpoint(CallEndpoint.TYPE_SPEAKER)
        val asked = mutableListOf<Pair<CallEndpoint, OutcomeReceiver<Void?, CallEndpointException>>>()
        val sound = EndpointSound(current = { earpiece }, request = { endpoint, answer -> asked += endpoint to answer })
        sound.available = listOf(endpoint(CallEndpoint.TYPE_BLUETOOTH), earpiece, speaker)

        assertEquals(CallAudioState.ROUTE_EARPIECE, sound.route)
        assertEquals(CallAudioState.ROUTE_EARPIECE or CallAudioState.ROUTE_BLUETOOTH or CallAudioState.ROUTE_SPEAKER, sound.supportedRoutes)
        sound.moveToSpeaker()
        assertEquals(listOf(speaker), asked.map { it.first })
        assertFalse(moved)

        asked.single().second.onError(CallEndpointException("no", CallEndpointException.ERROR_REQUEST_TIME_OUT))
        assertFalse(moved)
        assertTrue(ShadowLog.getLogsForTag(SPEAKER_TAG).any { "didn't move" in it.msg })

        asked.single().second.onResult(null)
        assertTrue(moved)
    }

    @Test
    @Config(sdk = [34])
    fun `the in-call service goes by the endpoints Telecom lists`() {
        val service = Robolectric.buildService(SpeakerInCallService::class.java).create().get()

        service.onAvailableCallEndpointsChanged(listOf(endpoint(CallEndpoint.TYPE_SPEAKER)))

        assertTrue(service.sound is EndpointSound)
        assertEquals(CallAudioState.ROUTE_SPEAKER, service.sound.supportedRoutes)
    }

    @Test
    @Config(sdk = [33])
    fun `Android 13 is still asked for the speaker route`() {
        val service = Robolectric.buildService(SpeakerInCallService::class.java).create().get()
        assertTrue(service.sound is RouteSound)
        var asked = 0
        val state = CallAudioState(false, CallAudioState.ROUTE_EARPIECE, CallAudioState.ROUTE_EARPIECE or CallAudioState.ROUTE_SPEAKER)
        val sound = RouteSound(state = { state }, setRoute = { asked = it })

        sound.moveToSpeaker()

        assertEquals(CallAudioState.ROUTE_SPEAKER, asked)
        assertFalse(moved)
    }
}
