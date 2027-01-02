package com.sysadmindoc.callshield.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectionHealthWorkerTest {
    @Test
    fun `lost notification access is reported once, only while a feature needs it, and cleared when it returns`() {
        fun listener(
            meeting: Boolean = false,
            codes: Boolean = false,
            granted: Boolean = false,
            shown: Boolean = false,
        ) = evaluateListenerHealth(ListenerHealthSnapshot(ListenerFeatures(meetingMode = meeting, hideCodes = codes), granted, accessEverGranted = false, shown))

        assertEquals(ListenerHealthAction.NOTIFY_ACCESS_LOST, listener(meeting = true))
        assertEquals(ListenerHealthAction.NOTIFY_ACCESS_LOST, listener(codes = true))
        assertEquals(ListenerHealthAction.NONE, listener(meeting = true, shown = true))
        // Nothing needs it, so declining access is fine and nothing is posted.
        assertEquals(ListenerHealthAction.NONE, listener())
        assertEquals(ListenerHealthAction.NONE, listener(codes = true, granted = true))
        assertEquals(ListenerHealthAction.CLEAR_ACCESS_LOSS_NOTICE, listener(codes = true, granted = true, shown = true))
        assertEquals(ListenerHealthAction.CLEAR_ACCESS_LOSS_NOTICE, listener(shown = true))
    }

    @Test
    fun `a feature that's on by default only asks for access that was there before`() {
        fun action(
            features: ListenerFeatures,
            everGranted: Boolean,
            shown: Boolean = false,
        ) = evaluateListenerHealth(ListenerHealthSnapshot(features, accessGranted = false, accessEverGranted = everGranted, lossNoticeShown = shown))

        for (features in listOf(ListenerFeatures(messageFilter = true), ListenerFeatures(pushAlerts = true))) {
            assertEquals(ListenerHealthAction.NOTIFY_ACCESS_LOST, action(features, everGranted = true))
            // Setup's optional step was skipped.
            assertEquals(ListenerHealthAction.NONE, action(features, everGranted = false))
        }
        // Someone turned these on, so they ask either way.
        for (features in listOf(ListenerFeatures(meetingMode = true), ListenerFeatures(hideCodes = true), ListenerFeatures(callerNames = true))) {
            assertEquals(ListenerHealthAction.NOTIFY_ACCESS_LOST, action(features, everGranted = true))
            assertEquals(ListenerHealthAction.NOTIFY_ACCESS_LOST, action(features, everGranted = false))
        }
        assertEquals(ListenerHealthAction.NONE, action(ListenerFeatures(), everGranted = true))
        assertEquals(ListenerHealthAction.CLEAR_ACCESS_LOSS_NOTICE, action(ListenerFeatures(), everGranted = true, shown = true))
    }

    @Test
    fun `message filtering counts while texts are blocked or Android holds codes back, and a calendar alone needs no access`() {
        assertTrue(ListenerFeatures.messageFilter(filterOn = true, blockSms = true, codeTextsHeld = false))
        assertTrue(ListenerFeatures.messageFilter(filterOn = true, blockSms = false, codeTextsHeld = true))
        assertFalse(ListenerFeatures.messageFilter(filterOn = true, blockSms = false, codeTextsHeld = false))
        assertFalse(ListenerFeatures.messageFilter(filterOn = false, blockSms = true, codeTextsHeld = true))

        assertTrue(ListenerFeatures.meetingReadsNotifications(on = true, apps = emptySet(), calendar = false))
        assertTrue(ListenerFeatures.meetingReadsNotifications(on = true, apps = setOf("us.zoom.videomeetings"), calendar = true))
        assertFalse(ListenerFeatures.meetingReadsNotifications(on = true, apps = emptySet(), calendar = true))
        assertFalse(ListenerFeatures.meetingReadsNotifications(on = false, apps = emptySet(), calendar = false))
    }

    @Test
    fun `emergency buttons that can't call are reported once, and cleared when they can`() {
        assertEquals(true, lockScreenCallNotice(buttonsShown = true, canCall = false, noticeShown = false))
        assertNull("once", lockScreenCallNotice(buttonsShown = true, canCall = false, noticeShown = true))
        assertEquals(false, lockScreenCallNotice(buttonsShown = true, canCall = true, noticeShown = true))
        assertEquals("buttons turned off", false, lockScreenCallNotice(buttonsShown = false, canCall = false, noticeShown = true))
        assertNull(lockScreenCallNotice(buttonsShown = false, canCall = false, noticeShown = false))
        assertNull(lockScreenCallNotice(buttonsShown = true, canCall = true, noticeShown = false))
    }

    @Test
    fun `configured call protection notifies when the screening role is lost`() {
        assertEquals(
            ProtectionHealthAction.NOTIFY_ROLE_LOST,
            evaluateProtectionHealth(configuredSnapshot(roleHeld = false)),
        )
    }

    @Test
    fun `a shown loss notice is not repeated`() {
        assertEquals(
            ProtectionHealthAction.NONE,
            evaluateProtectionHealth(
                configuredSnapshot(
                    roleHeld = false,
                    noticeShown = true,
                ),
            ),
        )
    }

    @Test
    fun `restoring the role clears the notice gate`() {
        assertEquals(
            ProtectionHealthAction.CLEAR_ROLE_LOSS_NOTICE,
            evaluateProtectionHealth(
                configuredSnapshot(
                    roleHeld = true,
                    noticeShown = true,
                ),
            ),
        )
    }

    @Test
    fun `intentional protection off clears a stale notice without nagging`() {
        assertEquals(
            ProtectionHealthAction.CLEAR_ROLE_LOSS_NOTICE,
            evaluateProtectionHealth(
                configuredSnapshot(
                    roleHeld = false,
                    noticeShown = true,
                ).copy(callBlockingEnabled = false),
            ),
        )
        assertEquals(
            ProtectionHealthAction.NONE,
            evaluateProtectionHealth(
                configuredSnapshot(roleHeld = false).copy(callBlockingEnabled = false),
            ),
        )
    }

    @Test
    fun `an install that never held the role is not told the role was lost`() {
        // "Continue anyway" onboarding path: the loss alert's copy claims
        // Android *stopped* routing calls through CallShield, which would be
        // false for a never-granted install.
        assertEquals(
            ProtectionHealthAction.NONE,
            evaluateProtectionHealth(
                configuredSnapshot(roleHeld = false).copy(callScreeningRoleEverHeld = false),
            ),
        )
    }

    @Test
    fun `never-onboarded and unsupported devices do not nag`() {
        assertEquals(
            ProtectionHealthAction.NONE,
            evaluateProtectionHealth(configuredSnapshot(roleHeld = false).copy(onboardingDone = false)),
        )
        assertEquals(
            ProtectionHealthAction.NONE,
            evaluateProtectionHealth(
                configuredSnapshot(roleHeld = false).copy(callScreeningRoleAvailable = false),
            ),
        )
    }

    private fun configuredSnapshot(
        roleHeld: Boolean,
        noticeShown: Boolean = false,
    ) = ProtectionHealthSnapshot(
        onboardingDone = true,
        callBlockingEnabled = true,
        callScreeningRoleAvailable = true,
        callScreeningRoleHeld = roleHeld,
        lossNoticeShown = noticeShown,
    )
}
