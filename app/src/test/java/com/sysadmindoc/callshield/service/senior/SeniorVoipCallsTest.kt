package com.sysadmindoc.callshield.service.senior

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeniorVoipCallsTest {
    private val callStyle = "android.app.Notification\$CallStyle"

    @Test
    fun `a call style says whether it's ringing`() {
        assertTrue(SeniorVoipCalls.isRinging(SeniorVoipCalls.WHATSAPP, "call", callStyle, 7, callType = 1, hasFullScreenIntent = true))
        assertFalse(SeniorVoipCalls.isRinging(SeniorVoipCalls.WHATSAPP, "call", callStyle, 7, callType = 2, hasFullScreenIntent = false))
        // Screening (3) is a call the app is still deciding on, not a ring.
        assertFalse(SeniorVoipCalls.isRinging(SeniorVoipCalls.SIGNAL, "call", callStyle, 7, callType = 3, hasFullScreenIntent = true))
    }

    @Test
    fun `Telegram's own ids tell ringing from talking`() {
        assertTrue(SeniorVoipCalls.isRinging(SeniorVoipCalls.TELEGRAM, null, null, 202, callType = 0, hasFullScreenIntent = false))
        assertFalse(SeniorVoipCalls.isRinging(SeniorVoipCalls.TELEGRAM, "call", null, 201, callType = 0, hasFullScreenIntent = true))
        // The download on telegram.org has a package name of its own.
        assertTrue(SeniorVoipCalls.isRinging("org.telegram.messenger.web", null, null, 202, callType = 0, hasFullScreenIntent = false))
        assertFalse(SeniorVoipCalls.isRinging("org.telegram.messenger.web", "call", null, 201, callType = 0, hasFullScreenIntent = true))
    }

    @Test
    fun `an older call notification rings while it has the incoming-call screen`() {
        assertTrue(SeniorVoipCalls.isRinging(SeniorVoipCalls.SIGNAL, "call", null, 3, callType = 0, hasFullScreenIntent = true))
        assertFalse(SeniorVoipCalls.isRinging(SeniorVoipCalls.SIGNAL, "call", null, 3, callType = 0, hasFullScreenIntent = false))
    }

    @Test
    fun `a message or another app's call never counts`() {
        assertFalse(SeniorVoipCalls.isRinging(SeniorVoipCalls.WHATSAPP, "msg", null, 1, callType = 0, hasFullScreenIntent = true))
        assertFalse(SeniorVoipCalls.isRinging("us.zoom.videomeetings", "call", callStyle, 1, callType = 1, hasFullScreenIntent = true))
    }
}
