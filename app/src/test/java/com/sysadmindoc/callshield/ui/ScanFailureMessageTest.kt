package com.sysadmindoc.callshield.ui

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Looper
import android.provider.CallLog
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.viewmodel.MAIN_VIEW_MODEL_TAG
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * A Home scan that failed showed "Scan failed:" and the exception's own
 * text, which is English and means nothing to the person. It now says what
 * happened in the app's language, and the exception goes to the log.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "es")
class ScanFailureMessageTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        fixture = IsolatedRepositoryFixture(context)
        SpamRepository.replaceInstanceForTests(fixture.repository)
        val adapter = SpamRepositoryAdapter(fixture.repository)
        viewModel =
            MainViewModel(
                appContext = context,
                repo = fixture.repository,
                syncDatabase = SyncDatabaseUseCase(adapter),
                manageBlocklist = ManageBlocklistUseCase(adapter),
                exportLogs = ExportLogsUseCase(context),
            )
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        SpamRepository.replaceInstanceForTests(null)
        ViewModelStore().apply { put("viewModel", viewModel) }.clear()
        shadowOf(Looper.getMainLooper()).idle()
        fixture.close()
    }

    @Test
    fun `a call log scan that fails says so in Spanish and logs the reason`() {
        Robolectric.setupContentProvider(BrokenCallLog::class.java, CallLog.AUTHORITY)
        ShadowLog.reset()

        viewModel.scanCallLog()
        waitWhile { viewModel.scanningCalls.value }

        val result = viewModel.scanResult.value
        val error = result?.error.orEmpty()
        assertEquals("No se pudo terminar el análisis. Inténtalo de nuevo.", error)
        assertFalse("the exception's text stays off the screen: $error", error.contains(PROVIDER_FAILURE))
        assertTrue(
            "the exception's text is in the log",
            ShadowLog.getLogsForTag(MAIN_VIEW_MODEL_TAG).any { log -> log.throwable?.message?.contains(PROVIDER_FAILURE) == true },
        )
    }

    /** Until [busy] turns false, with the main looper moving while the scan reads on IO. */
    private fun waitWhile(busy: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (busy()) {
            check(System.currentTimeMillis() < deadline) { "The scan didn't finish" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** A call log whose provider fails the way a damaged one can. */
    class BrokenCallLog : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = throw IllegalStateException(PROVIDER_FAILURE)

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    private companion object {
        const val PROVIDER_FAILURE = "Couldn't read row 7 from the window"
        const val TIMEOUT_MS = 20_000L
    }
}
