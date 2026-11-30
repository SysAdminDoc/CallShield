package com.sysadmindoc.callshield.data

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Where the Settings PIN lives and how wrong tries are counted. The hash goes
 * only in the private no-backup store, never in the settings store backups read.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class SettingsPinStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private val repo get() = fixture.repository
    private val start = 1_800_000_000_000L

    @Before
    fun setUp() {
        fixture = IsolatedRepositoryFixture(context)
    }

    @After
    fun tearDown() {
        fixture.close()
    }

    @Test
    fun `the PIN is kept only as a salted hash in the private store`() {
        await { repo.setSettingsPin("2468") }

        assertTrue(await { repo.settingsPinSet.first() })
        val stored = await { fixture.privateStore.data.first() }[SpamRepository.KEY_SETTINGS_PIN]
        assertNotNull(stored)
        assertTrue(SettingsPin.matches("2468", stored!!))
        assertFalse(stored == "2468")
        val settings = await { fixture.settingsStore.data.first() }
        assertNull(settings[SpamRepository.KEY_SETTINGS_PIN])
        assertNull(settings[SpamRepository.KEY_SETTINGS_PIN_FAILURES])
        assertNull(settings[SpamRepository.KEY_SETTINGS_PIN_LOCKED_UNTIL])
    }

    @Test
    fun `four wrong PINs are free, the fifth locks entry, and the next lockout is twice as long`() {
        await { repo.setSettingsPin("2468") }

        repeat(4) { assertEquals(SettingsPin.Check.Wrong(0L), check("1111", start)) }
        assertEquals(SettingsPin.Check.Wrong(start + 30_000L), check("1111", start))
        // Even the right PIN waits out the lockout.
        assertEquals(SettingsPin.Check.LockedOut(start + 30_000L), check("2468", start + 1_000L))
        assertEquals(start + 30_000L, await { repo.settingsPinLockedUntil(start + 1_000L) })

        assertEquals(SettingsPin.Check.Wrong(start + 90_000L), check("1111", start + 30_000L))
        assertEquals(SettingsPin.Check.Accepted, check("2468", start + 90_000L))
        // The right PIN starts the count over.
        assertEquals(SettingsPin.Check.Wrong(0L), check("1111", start + 91_000L))
        assertEquals(0L, await { repo.settingsPinLockedUntil(start + 91_000L) })
    }

    @Test
    fun `a lockout the clock went back on runs out an hour from now`() {
        await { repo.setSettingsPin("2468") }
        await { fixture.privateStore.edit { it[SpamRepository.KEY_SETTINGS_PIN_LOCKED_UNTIL] = start + 10 * HOUR } }

        assertEquals(start + HOUR, await { repo.settingsPinLockedUntil(start) })
        assertEquals(start + HOUR, await { fixture.privateStore.data.first() }[SpamRepository.KEY_SETTINGS_PIN_LOCKED_UNTIL])
        assertEquals(SettingsPin.Check.Accepted, check("2468", start + HOUR))
    }

    @Test
    fun `removing the PIN hands back its hash for Undo`() {
        await { repo.setSettingsPin("2468") }

        val removed = await { repo.removeSettingsPin() }
        assertFalse(await { repo.settingsPinSet.first() })
        // With no PIN nothing is asked.
        assertEquals(SettingsPin.Check.Accepted, check("0000", start))

        await { repo.restoreSettingsPin(removed!!) }
        assertTrue(await { repo.settingsPinSet.first() })
        assertEquals(SettingsPin.Check.Wrong(0L), check("1357", start))
        assertEquals(SettingsPin.Check.Accepted, check("2468", start))
    }

    @Test
    fun `setting a new PIN clears a lockout`() {
        await { repo.setSettingsPin("2468") }
        repeat(5) { check("1111", start) }
        assertEquals(start + 30_000L, await { repo.settingsPinLockedUntil(start) })

        await { repo.setSettingsPin("13579") }

        assertEquals(0L, await { repo.settingsPinLockedUntil(start) })
        assertEquals(SettingsPin.Check.Accepted, check("13579", start))
    }

    private fun check(
        pin: String,
        now: Long,
    ): SettingsPin.Check = await { repo.checkSettingsPin(pin, now) }

    /** Off the main thread, with the main looper kept moving (ProtectionHoldTest.await). */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!result.isCompleted) {
            if (System.currentTimeMillis() >= deadline) {
                result.cancel()
                error("The PIN store didn't answer")
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return runBlocking { result.await() }
    }

    private companion object {
        const val HOUR = 3_600_000L
        const val TIMEOUT_MS = 20_000L
    }
}
