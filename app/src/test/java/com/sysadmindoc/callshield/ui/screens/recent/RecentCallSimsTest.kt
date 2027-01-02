package com.sysadmindoc.callshield.ui.screens.recent

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.database.MatrixCursor
import android.os.Build
import android.provider.CallLog
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.PhoneCallLogWithSims
import com.sysadmindoc.callshield.data.PhoneCallLogWithSims.Companion.FIRST_SIM
import com.sysadmindoc.callshield.data.PhoneCallLogWithSims.Companion.SECOND_SIM
import com.sysadmindoc.callshield.data.PhoneCallLogWithSims.Companion.SIM_ACCOUNTS
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Recent shows which SIM each call used on a phone with two. Android 10 and 11
 * name a SIM's account by the card's serial number, which apps can't read, so
 * the phone is asked which SIM the account is for, once per account.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [30])
class RecentCallSimsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val now = System.currentTimeMillis()

    @Test
    fun `Android 11 shows the SIM of each call and asks the phone once per SIM`() {
        PhoneCallLogWithSims.install(context)
        shadowOf(context.getSystemService(TelephonyManager::class.java)).apply {
            setPhoneAccountHandleSubscriptionId(PhoneAccountHandle(SIM_ACCOUNTS, FIRST_SERIAL), 1)
            setPhoneAccountHandleSubscriptionId(PhoneAccountHandle(SIM_ACCOUNTS, SECOND_SERIAL), 2)
        }
        val phone = PhoneAsks(context)

        val calls = readCallLogEntries(phone, callLog(SECOND_SERIAL, FIRST_SERIAL, SECOND_SERIAL))

        assertEquals(listOf(SECOND_SIM, FIRST_SIM, SECOND_SIM), calls.map { it.simBadge })
        assertEquals(2, phone.asks)
    }

    @Test
    @Config(sdk = [29])
    fun `Android 10 shows the SIM by its account's name`() {
        PhoneCallLogWithSims.install(context)
        context
            .getSystemService(TelecomManager::class.java)
            .registerPhoneAccount(PhoneAccount.builder(PhoneAccountHandle(SIM_ACCOUNTS, SECOND_SERIAL), "Verizon").build())
        val phone = PhoneAsks(context)

        val calls = readCallLogEntries(phone, callLog(SECOND_SERIAL, SECOND_SERIAL))

        assertEquals(listOf(SECOND_SIM, SECOND_SIM), calls.map { it.simBadge })
        assertEquals(1, phone.asks)
    }

    @Test
    fun `a phone with one SIM shows no badge and never asks`() {
        PhoneCallLogWithSims.install(context, sims = 1)
        val phone = PhoneAsks(context)

        val calls = readCallLogEntries(phone, callLog(FIRST_SERIAL))

        assertEquals(listOf(null), calls.map { it.simBadge })
        assertEquals(0, phone.asks)
    }

    @Test
    fun `a call with a hidden number is read with a blank one, and a short code still isn't`() {
        val columns = callLogProjection(Build.VERSION.SDK_INT)
        val cursor = MatrixCursor(columns)
        // Nothing in the log, the code some phones leave for a private caller, and an operator's short code.
        for ((number, presentation) in listOf(null to null, "-2" to CallLog.Calls.PRESENTATION_RESTRICTED, "611" to CallLog.Calls.PRESENTATION_ALLOWED)) {
            cursor.addRow(
                columns.map { column ->
                    when (column) {
                        CallLog.Calls.NUMBER -> number
                        CallLog.Calls.NUMBER_PRESENTATION -> presentation
                        CallLog.Calls.TYPE -> CallLog.Calls.MISSED_TYPE
                        CallLog.Calls.DATE -> now
                        else -> null
                    }
                },
            )
        }

        assertEquals(listOf("", ""), readCallLogEntries(context, cursor).map { it.number })
    }

    /** The phone's call log as Recent asks for it: one incoming call per account, newest first. */
    private fun callLog(vararg accounts: String): MatrixCursor {
        val columns = callLogProjection(Build.VERSION.SDK_INT)
        return MatrixCursor(columns).apply {
            accounts.forEachIndexed { index, account ->
                addRow(
                    columns.map { column ->
                        when (column) {
                            CallLog.Calls.NUMBER -> "+1212555010$index"
                            CallLog.Calls.TYPE -> CallLog.Calls.INCOMING_TYPE
                            CallLog.Calls.DATE -> now - index * 60_000L
                            CallLog.Calls.PHONE_ACCOUNT_ID -> account
                            CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME -> SIM_ACCOUNTS.flattenToString()
                            else -> null
                        }
                    },
                )
            }
        }
    }

    /** Counts how often the phone is asked which SIM an account is for. */
    private class PhoneAsks(
        base: Context,
    ) : ContextWrapper(base) {
        var asks = 0
            private set

        override fun getSystemService(name: String): Any? {
            if (name == Context.TELEPHONY_SERVICE || name == Context.TELECOM_SERVICE) asks++
            return super.getSystemService(name)
        }
    }

    private companion object {
        /** Android 10 and 11 name a SIM account by the card's serial number. */
        const val FIRST_SERIAL = "89012601234567890123"
        const val SECOND_SERIAL = "89148000001234567890"
    }
}
