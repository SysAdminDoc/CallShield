package com.sysadmindoc.callshield.data

import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CallLog
import android.telephony.SubscriptionManager
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSubscriptionManager

/** The phone's own call log, whose rows say which SIM account a call used. */
class PhoneCallLogWithSims : ContentProvider() {
    data class Row(
        val number: String,
        val date: Long,
        val account: String?,
        val type: Int = CallLog.Calls.BLOCKED_TYPE,
    )

    @Volatile
    var rows: List<Row> = emptyList()

    @Volatile
    var queries = 0

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        queries++
        val columns = requireNotNull(projection)
        val (from, to, outgoing) = requireNotNull(selectionArgs).map(String::toLong)
        val result = MatrixCursor(columns)
        rows.filter { it.date in from..to && it.type.toLong() != outgoing }.forEach { row ->
            result.addRow(
                columns.map { column ->
                    when (column) {
                        CallLog.Calls.NUMBER -> row.number
                        CallLog.Calls.DATE -> row.date
                        CallLog.Calls.PHONE_ACCOUNT_ID -> row.account
                        CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME -> SIM_ACCOUNTS.flattenToString()
                        else -> error("unexpected column $column")
                    }
                },
            )
        }
        return result
    }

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

    companion object {
        const val FIRST_SIM = "T-Mobile · 4821"
        const val SECOND_SIM = "Verizon · 9034"

        /** The service every SIM account of the phone app belongs to. */
        val SIM_ACCOUNTS = ComponentName("com.android.phone", "com.android.services.telephony.TelephonyConnectionService")

        /** Registers the log and puts [sims] SIMs in the phone, with the ids 1 and 2. */
        fun install(
            context: Context,
            sims: Int = 2,
        ): PhoneCallLogWithSims {
            shadowOf(context as Application).grantPermissions(
                android.Manifest.permission.READ_PHONE_STATE,
                android.Manifest.permission.READ_CALL_LOG,
            )
            val infos =
                listOf("T-Mobile" to "+12125554821", "Verizon" to "+14155559034").take(sims).mapIndexed { slot, (name, line) ->
                    ShadowSubscriptionManager.SubscriptionInfoBuilder
                        .newBuilder()
                        .setId(slot + 1)
                        .setSimSlotIndex(slot)
                        .setDisplayName(name)
                        .setNumber(line)
                        .buildSubscriptionInfo()
                }
            shadowOf(context.getSystemService(SubscriptionManager::class.java)).setActiveSubscriptionInfos(*infos.toTypedArray())
            return Robolectric.setupContentProvider(PhoneCallLogWithSims::class.java, CallLog.Calls.CONTENT_URI.authority)
        }
    }
}
