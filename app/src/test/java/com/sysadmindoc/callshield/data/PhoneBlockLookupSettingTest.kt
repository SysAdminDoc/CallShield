package com.sysadmindoc.callshield.data

import android.app.Application
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A ringing call reads the PhoneBlock switch straight from the settings file, without building the repository (#77). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class PhoneBlockLookupSettingTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `a ringing call reads the PhoneBlock switch, off until it's turned on`() =
        runBlocking {
            assertFalse(SpamRepository.readPhoneBlockLookup(context))

            SettingsStores.get(context).settings.edit { it[SpamRepository.KEY_PHONEBLOCK_LOOKUP] = true }

            assertTrue(SpamRepository.readPhoneBlockLookup(context))
        }
}
