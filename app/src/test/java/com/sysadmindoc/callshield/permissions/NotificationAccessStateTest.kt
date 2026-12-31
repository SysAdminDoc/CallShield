package com.sysadmindoc.callshield.permissions

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.service.RcsNotificationListener
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Android writes the enabled_notification_listeners setting a moment after it
 * grants or removes access. The access-lost notice is checked in that moment,
 * so reading the setting posted it on a grant and cleared it on a removal.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationAccessStateTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val listener = ComponentName(context, RcsNotificationListener::class.java)
    private val notifications = shadowOf(context.getSystemService(NotificationManager::class.java))

    private fun setting(value: String) {
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", value)
    }

    @Test
    fun `a grant counts before the setting is written`() {
        setting("")
        notifications.setNotificationListenerAccessGranted(listener, true)

        assertTrue(CallShieldPermissions.hasNotificationListenerAccess(context))
    }

    @Test
    fun `a removal counts while the setting still lists the app`() {
        setting(listener.flattenToString())
        notifications.setNotificationListenerAccessGranted(listener, false)

        assertFalse(CallShieldPermissions.hasNotificationListenerAccess(context))
    }
}
