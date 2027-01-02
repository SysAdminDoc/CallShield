package com.sysadmindoc.callshield.service

import android.app.role.RoleManager
import android.content.Context
import android.os.Looper
import android.service.quicksettings.Tile
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Another app took the call screening role while call blocking is still switched on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreeningRoleTileTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val roles = shadowOf(context.getSystemService(RoleManager::class.java))
    private lateinit var fixture: IsolatedRepositoryFixture

    @Before
    fun setUp() {
        roles.addAvailableRole(RoleManager.ROLE_CALL_SCREENING)
        fixture = IsolatedRepositoryFixture(context)
        SpamRepository.replaceInstanceForTests(fixture.repository)
    }

    @After
    fun tearDown() {
        SpamRepository.replaceInstanceForTests(null)
        fixture.close()
    }

    @Test
    fun `the tile says calls aren't screened, and a tap asks for the role instead of switching off`() {
        val tile = Robolectric.buildService(CallShieldTileService::class.java).create().get()
        var asked = 0
        tile.openRoleRequest = { asked++ }

        tile.onStartListening()
        waitFor("the subtitle") { tile.qsTile.subtitle == context.getString(R.string.tile_calls_unscreened) }
        assertEquals(Tile.STATE_INACTIVE, tile.qsTile.state)

        tile.onClick()
        waitFor("the role request") { asked == 1 }
        assertTrue(runBlocking { fixture.repository.blockCallsEnabled.first() })
        assertTrue(runBlocking { fixture.repository.blockSmsEnabled.first() })
    }

    @Test
    fun `with the role held the tile is on`() {
        roles.addHeldRole(RoleManager.ROLE_CALL_SCREENING)
        val tile = Robolectric.buildService(CallShieldTileService::class.java).create().get()

        tile.onStartListening()

        waitFor("the subtitle") { tile.qsTile.subtitle == context.getString(R.string.tile_protection_on) }
        assertEquals(Tile.STATE_ACTIVE, tile.qsTile.state)
    }

    private fun waitFor(
        what: String,
        done: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + 10_000L
        while (!done()) {
            check(System.currentTimeMillis() < deadline) { "Never saw $what" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }
}
