package com.sysadmindoc.callshield.service.senior

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CallLog
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What senior care says out loud, and the name its speech sample reads. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class SeniorSpeechTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `each kind of caller is announced in its own words`() {
        assertEquals("Call from Anna", SeniorCallers.announcement(context, SeniorCaller.Named("Anna")))
        assertEquals("Call from a trusted number", SeniorCallers.announcement(context, SeniorCaller.Trusted))
        assertEquals("Possible spam call", SeniorCallers.announcement(context, SeniorCaller.PossibleSpam))
        assertEquals("Unknown caller", SeniorCallers.announcement(context, SeniorCaller.Unknown))
    }

    @Test
    fun `the speech sample reads the latest named caller, or a stand-in without the call log`() {
        Robolectric.setupContentProvider(RecentCalls::class.java, CallLog.AUTHORITY)

        assertEquals("Anna", SpeechSample.callerName(context))

        shadowOf(context).grantPermissions(Manifest.permission.READ_CALL_LOG)
        assertEquals("Grandpa Joe", SpeechSample.callerName(context))
    }

    /** The call log, newest first, with a padded name the sample trims. */
    class RecentCalls : ContentProvider() {
        override fun onCreate() = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = MatrixCursor(arrayOf(CallLog.Calls.CACHED_NAME)).apply { addRow(arrayOf(" Grandpa Joe ")) }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = 0
    }
}
