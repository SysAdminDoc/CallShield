package com.sysadmindoc.callshield.util

import android.app.Application
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.Locale

/** The Activity tab's lists show seconds; every other screen keeps minutes. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class DateTimeFormatTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val originalLocale = Locale.getDefault()

    /** Dec 5, 2:03:27 PM on this machine's clock. */
    private val at =
        Calendar
            .getInstance()
            .apply {
                clear()
                set(2026, Calendar.DECEMBER, 5, 14, 3, 27)
            }.time

    @Before
    fun setUp() {
        Locale.setDefault(Locale.US)
    }

    @After
    fun tearDown() {
        // Robolectric resets the 12/24-hour setting between tests.
        Locale.setDefault(originalLocale)
    }

    @Test
    fun `24-hour clocks show seconds when asked`() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")

        val shown = localizedDateTimeFormat(context, withSeconds = true).format(at)

        assertTrue(shown, shown.contains("14:03:27"))
        assertTrue(shown, shown.contains("Dec 5"))
        assertFalse(shown, shown.contains("PM"))
    }

    @Test
    fun `12-hour clocks show seconds before AM or PM when asked`() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")

        val shown = localizedDateTimeFormat(context, withSeconds = true).format(at)

        assertTrue(shown, shown.contains("2:03:27"))
        assertFalse(shown, shown.contains("14:03"))
        assertTrue(shown, shown.contains("PM"))
        assertTrue(shown, shown.indexOf("2:03:27") < shown.indexOf("PM"))
    }

    @Test
    fun `without seconds the time stays at minutes`() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        val shown24 = localizedDateTimeFormat(context).format(at)
        assertTrue(shown24, shown24.contains("14:03"))
        assertFalse(shown24, shown24.contains(":27"))

        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
        val shown12 = localizedDateTimeFormat(context).format(at)
        assertTrue(shown12, shown12.contains("2:03"))
        assertFalse(shown12, shown12.contains(":27"))

        val withYear = localizedDateTimeFormat(context, withYear = true).format(at)
        assertTrue(withYear, withYear.contains("2026"))
        assertFalse(withYear, withYear.contains(":27"))
    }
}
