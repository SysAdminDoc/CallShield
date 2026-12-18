package com.sysadmindoc.callshield.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationScreeningSourcesTest {
    @Test
    fun `only Google and Samsung Messages are enabled by default`() {
        assertEquals(
            setOf("com.google.android.apps.messaging", "com.samsung.android.messaging"),
            NotificationScreeningSources.enabledPackages(null),
        )
    }

    @Test
    fun `the phone's own texting app joins the defaults when it's a listed texting app`() {
        val fixed = setOf("com.google.android.apps.messaging", "com.samsung.android.messaging")

        assertEquals(fixed + "com.android.mms", NotificationScreeningSources.enabledPackages(null, "com.android.mms"))
        assertEquals(
            fixed + "com.microsoft.android.smsorganizer",
            NotificationScreeningSources.enabledPackages(null, "com.microsoft.android.smsorganizer"),
        )
        // A private messenger or an app outside the list stays opt-in.
        assertEquals(fixed, NotificationScreeningSources.enabledPackages(null, "org.thoughtcrime.securesms"))
        assertEquals(fixed, NotificationScreeningSources.enabledPackages(null, "com.example.sms"))
        // A saved choice wins over every default.
        assertEquals(setOf("com.whatsapp"), NotificationScreeningSources.enabledPackages(setOf("com.whatsapp"), "com.android.mms"))
    }

    @Test
    fun `stored opt-ins are filtered to supported packages`() {
        val enabled =
            NotificationScreeningSources.enabledPackages(
                setOf("com.whatsapp", "untrusted.example"),
            )

        assertEquals(setOf("com.whatsapp"), enabled)
    }

    @Test
    fun `unselected source is rejected before notification content is read`() {
        val enabled = setOf("com.google.android.apps.messaging")

        assertTrue(NotificationScreeningSources.shouldReadPackage("com.google.android.apps.messaging", enabled))
        assertFalse(NotificationScreeningSources.shouldReadPackage("com.whatsapp", enabled))
        assertFalse(NotificationScreeningSources.shouldReadPackage("unknown.package", enabled))
    }

    @Test
    fun `catalog package names are unique`() {
        assertEquals(
            NotificationScreeningSources.catalog.size,
            NotificationScreeningSources.catalog
                .map { it.packageName }
                .toSet()
                .size,
        )
    }
}
