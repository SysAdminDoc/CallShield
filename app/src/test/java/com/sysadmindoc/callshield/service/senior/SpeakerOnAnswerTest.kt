package com.sysadmindoc.callshield.service.senior

import android.telecom.CallAudioState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerOnAnswerTest {
    private val earpieceAndSpeaker = CallAudioState.ROUTE_EARPIECE or CallAudioState.ROUTE_SPEAKER

    private fun decide(
        turnOnSpeaker: Boolean = true,
        incoming: Boolean = true,
        knownCaller: Boolean = true,
        alreadySwitched: Boolean = false,
        active: Boolean = true,
        route: Int = CallAudioState.ROUTE_EARPIECE,
        supportedRoutes: Int = earpieceAndSpeaker,
    ) = SpeakerOnAnswer.shouldSwitch(turnOnSpeaker, incoming, knownCaller, alreadySwitched, active, route, supportedRoutes)

    @Test
    fun `an answered call from someone known on the earpiece goes to the speaker`() {
        assertTrue(decide())
    }

    @Test
    fun `a headset or the speaker already in use is left alone`() {
        assertFalse(decide(route = CallAudioState.ROUTE_BLUETOOTH, supportedRoutes = earpieceAndSpeaker or CallAudioState.ROUTE_BLUETOOTH))
        assertFalse(decide(route = CallAudioState.ROUTE_WIRED_HEADSET, supportedRoutes = CallAudioState.ROUTE_WIRED_HEADSET or CallAudioState.ROUTE_SPEAKER))
        assertFalse(decide(route = CallAudioState.ROUTE_SPEAKER))
    }

    @Test
    fun `a call moved back to the earpiece stays there`() {
        assertFalse(decide(alreadySwitched = true))
    }

    @Test
    fun `strangers, outgoing calls and calls not connected keep the earpiece`() {
        assertFalse(decide(knownCaller = false))
        assertFalse(decide(incoming = false))
        assertFalse(decide(active = false))
    }

    @Test
    fun `nothing moves with the switch off or no speaker to move to`() {
        assertFalse(decide(turnOnSpeaker = false))
        assertFalse(decide(supportedRoutes = CallAudioState.ROUTE_EARPIECE))
    }

    @Test
    fun `the command grants the app op to this package`() {
        assertEquals(
            "adb shell appops set com.sysadmindoc.callshield MANAGE_ONGOING_CALLS allow",
            SpeakerAccess.adbCommand("com.sysadmindoc.callshield"),
        )
    }
}
