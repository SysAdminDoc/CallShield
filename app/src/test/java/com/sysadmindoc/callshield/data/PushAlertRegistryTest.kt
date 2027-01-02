package com.sysadmindoc.callshield.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PushAlertRegistryTest {
    @Test
    fun `supported sources have stable human-readable labels`() {
        assertEquals("Uber Driver", pushAlertSourceDisplayName("com.ubercab.driver"))
        assertEquals("Amazon Shopping", pushAlertSourceDisplayName("com.amazon.mShop.android.shopping"))
        assertEquals("USPS", pushAlertSourceDisplayName("gov.usps.mobile"))
        assertTrue(
            PushAlertRegistry.ALERT_SOURCE_PACKAGES.all {
                pushAlertSourceDisplayName(it).isNotBlank()
            },
        )
    }

    @Test
    fun `apps that show a stranger's own words aren't sources`() {
        listOf("com.google.android.calendar", "com.microsoft.office.outlook", "com.google.android.gm").forEach {
            assertFalse(it, PushAlertRegistry.isAllowedSource(it))
        }
    }
}
