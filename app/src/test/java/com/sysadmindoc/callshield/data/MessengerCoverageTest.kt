package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.service.senior.SeniorVoipCalls
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Senior care reads some messengers' calls, and the call-back buttons open some
 * others. The guide has a table of both (docs/getting-started.md, "Which
 * messengers"), so an app added to either list has to be added here and there.
 */
class MessengerCoverageTest {
    @Test
    fun `each messenger is covered where the guide says`() {
        val covered =
            (SeniorVoipCalls.APPS + MessengerCalls.packageNames).associateWith { app ->
                (app in SeniorVoipCalls.APPS) to (app in MessengerCalls.packageNames)
            }

        assertEquals(
            mapOf(
                "com.whatsapp" to (true to true),
                "com.whatsapp.w4b" to (true to false),
                "org.telegram.messenger" to (true to true),
                "org.thoughtcrime.securesms" to (true to false),
                "ru.oneme.app" to (false to true),
            ),
            covered,
        )
    }
}
