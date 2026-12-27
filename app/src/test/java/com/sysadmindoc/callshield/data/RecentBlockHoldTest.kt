package com.sysadmindoc.callshield.data

import android.content.Context
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The outgoing-call hold's lookup of what CallShield blocked lately (OutgoingCallGuard.RecentBlock). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecentBlockHoldTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fixture = IsolatedRepositoryFixture(context)
    private val repository = fixture.repository
    private val now = 1_800_000_000_000L

    @Before
    fun setUp() {
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("us")
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    @After
    fun tearDown() {
        fixture.close()
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    @Test
    fun `the latest block in 30 days counts, not a quiet-hours silence, an unblocked number or an old block`() =
        runBlocking {
            block("+12125550141", now - 10 * DAY, BlockReasonCode.HEURISTIC)
            block("+12125550141", now - 2 * DAY, BlockReasonCode.TIME_BLOCK)
            block("+12125550142", now - 31 * DAY, BlockReasonCode.ML_SCORER)
            block("+12125550143", now - DAY, BlockReasonCode.USER_BLOCKLIST)
            block("+12125550144", now - DAY, BlockReasonCode.CONTACTS_ONLY, isCall = false)

            val found = repository.lastBlockFrom("+12125550141", now)
            assertEquals(now - 10 * DAY to BlockReasonCode.HEURISTIC, found?.let { it.timestamp to it.reasonCode })
            assertNull("older than 30 days", repository.lastBlockFrom("+12125550142", now))
            assertNull("on the blocklist it's held as that; unblocked, not at all", repository.lastBlockFrom("+12125550143", now))
            assertEquals(false, repository.lastBlockFrom("+12125550144", now)?.isCall)
        }

    private suspend fun block(
        number: String,
        at: Long,
        reason: BlockReasonCode,
        isCall: Boolean = true,
    ) {
        fixture.dao.insertBlockedCall(BlockedCall(number = number, timestamp = at, isCall = isCall, matchReason = reason.wireValue, reasonCode = reason))
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
    }
}
