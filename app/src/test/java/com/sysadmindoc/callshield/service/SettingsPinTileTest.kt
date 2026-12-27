package com.sysadmindoc.callshield.service

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.UnknownCallWindow
import com.sysadmindoc.callshield.ui.PinGateActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowTileService

/**
 * The Quick Settings tiles are the quickest way around a Settings PIN, so with
 * one set they open the PIN instead of turning protection off or letting
 * strangers ring. Turning protection on, or ending a window, never asks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsPinTileTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private val repo get() = fixture.repository

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        ProtectionHold.resetForTests()
        UnknownCallWindow.shared.clear()
        fixture = IsolatedRepositoryFixture(context)
        SpamRepository.replaceInstanceForTests(fixture.repository)
    }

    @After
    fun tearDown() {
        UnknownCallWindow.shared.clear()
        ProtectionHold.resetForTests()
        SpamRepository.replaceInstanceForTests(null)
        fixture.close()
    }

    @Test
    fun `with a PIN set the protection tile asks for it and leaves protection on`() {
        await { repo.setSettingsPin("2468") }
        val tile = Robolectric.buildService(CallShieldTileService::class.java).create().get()
        var asked: String? = null
        tile.openPin = { asked = it }

        tile.onClick()
        waitFor("the tile to ask for the PIN") { asked != null }

        assertEquals(PinGateActivity.ACTION_PROTECTION_OFF, asked)
        assertTrue(await { repo.blockCallsEnabled.first() })
        assertTrue(await { repo.blockSmsEnabled.first() })
    }

    @Test
    fun `turning protection on from the tile never asks for the PIN`() {
        await { repo.setSettingsPin("2468") }
        await {
            repo.setBlockCalls(false)
            repo.setBlockSms(false)
        }
        val tile = Robolectric.buildService(CallShieldTileService::class.java).create().get()
        var asked: String? = null
        tile.openPin = { asked = it }

        tile.onClick()
        waitFor("protection to come on") { await { repo.blockCallsEnabled.first() && repo.blockSmsEnabled.first() } }

        assertNull(asked)
    }

    @Test
    fun `on a locked phone the protection tile turns protection off only after the unlock`() {
        val tile = Robolectric.buildService(CallShieldTileService::class.java).create().get()
        Shadow.extract<ShadowTileService>(tile).setLocked(true)

        tile.onClick()
        waitFor("protection to go off") { await { !repo.blockCallsEnabled.first() && !repo.blockSmsEnabled.first() } }

        // Robolectric's unlockAndRun unlocks, then runs; a direct toggle would leave the phone locked.
        assertFalse(tile.isLocked)
    }

    @Test
    fun `with a PIN set a locked tap unlocks first, then asks for the PIN`() {
        await { repo.setSettingsPin("2468") }
        val tile = Robolectric.buildService(CallShieldTileService::class.java).create().get()
        Shadow.extract<ShadowTileService>(tile).setLocked(true)
        var asked: String? = null
        tile.openPin = { asked = it }

        tile.onClick()
        waitFor("the tile to ask for the PIN") { asked != null }

        assertFalse(tile.isLocked)
        assertTrue(await { repo.blockCallsEnabled.first() })
    }

    @Test
    fun `the right PIN turns protection off the way the tile would have`() {
        await { PinGateActivity.perform(context, PinGateActivity.ACTION_PROTECTION_OFF) }

        assertFalse(await { repo.blockCallsEnabled.first() })
        assertFalse(await { repo.blockSmsEnabled.first() })
    }

    @Test
    fun `with a PIN set the Expecting a call tile asks before letting strangers ring`() {
        await { repo.setSettingsPin("2468") }
        val tile = Robolectric.setupService(ExpectingCallTileService::class.java)
        var asked: String? = null
        tile.openPin = { asked = it }

        tile.onClick()
        waitFor("the tile to ask for the PIN") { asked != null }

        assertEquals(PinGateActivity.ACTION_EXPECTING_CALL, asked)
        assertTrue(await { repo.expectingCallUntil.first() } <= System.currentTimeMillis())
    }

    @Test
    fun `the right PIN opens the hour the tile asked for, and ending it never asks`() {
        await { repo.setSettingsPin("2468") }
        await { PinGateActivity.perform(context, PinGateActivity.ACTION_EXPECTING_CALL) }
        assertTrue(await { repo.expectingCallUntil.first() } > System.currentTimeMillis())

        val tile = Robolectric.setupService(ExpectingCallTileService::class.java)
        var asked: String? = null
        tile.openPin = { asked = it }
        tile.onClick()
        waitFor("the window to end") { await { repo.expectingCallUntil.first() } <= System.currentTimeMillis() }

        assertNull(asked)
    }

    private fun waitFor(
        what: String,
        done: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!done()) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for $what" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    /** Off the main thread, with the main looper kept moving (ProtectionHoldTest.await). */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!result.isCompleted) {
            if (System.currentTimeMillis() >= deadline) {
                result.cancel()
                error("The change didn't finish")
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return runBlocking { result.await() }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}
