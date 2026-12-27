package com.sysadmindoc.callshield.ui.viewmodel

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.ui.UndoableRemoval
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PickerResetUndoTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture

    @Before
    fun setUp() {
        fixture = IsolatedRepositoryFixture(context)
    }

    @After
    fun tearDown() {
        fixture.close()
    }

    @Test
    fun `each picker's Restore defaults offers an Undo that puts back exactly what it held`() =
        runBlocking {
            val work = SupervisorJob(coroutineContext.job)
            val settings =
                SettingsViewModelDelegate(
                    context,
                    fixture.repository,
                    CoroutineScope(coroutineContext + work),
                    CoroutineExceptionHandler { _, _ -> },
                )
            val screened = setOf("com.whatsapp", "com.google.android.apps.messaging")
            fixture.repository.setNotificationScreeningPackages(screened)
            fixture.repository.togglePushAlertPackage("com.example.alerts", false)
            fixture.repository.togglePushAlertPackage("com.example.news", false)

            var screenedUndo: UndoableRemoval? = null
            settings.resetNotificationScreeningPackages { screenedUndo = it }.join()
            assertNull(stored(SpamRepository.KEY_NOTIFICATION_SCREENING_PACKAGES))
            // Already at the defaults: a second tap has nothing to put back.
            var again: UndoableRemoval? = null
            settings.resetNotificationScreeningPackages { again = it }.join()
            assertNull(again)
            checkNotNull(screenedUndo) { "no Undo was offered" }.undo()
            assertEquals(screened, awaitStored(SpamRepository.KEY_NOTIFICATION_SCREENING_PACKAGES, screened))

            var alertUndo: UndoableRemoval? = null
            settings.resetPushAlertPackages { alertUndo = it }.join()
            assertNull(stored(SpamRepository.KEY_PUSH_ALERT_DISABLED))
            checkNotNull(alertUndo) { "no Undo was offered" }.undo()
            val muted = setOf("com.example.alerts", "com.example.news")
            assertEquals(muted, awaitStored(SpamRepository.KEY_PUSH_ALERT_DISABLED, muted))
            work.cancel()
        }

    private suspend fun stored(key: Preferences.Key<Set<String>>) = fixture.settingsStore.data.first()[key]

    /** The Undo writes from its own coroutine, so wait for the value to land. */
    private suspend fun awaitStored(
        key: Preferences.Key<Set<String>>,
        expected: Set<String>,
    ) = withTimeout(10_000) { fixture.settingsStore.data.first { it[key] == expected }[key] }
}
