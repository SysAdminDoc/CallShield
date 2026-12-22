package com.sysadmindoc.callshield.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.CancellationSignal
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Whether a busy event on the phone's calendar is running, for meeting mode's
 * "During calendar events" switch. It reads when an event starts and ends,
 * whether it lasts all day, whether it's marked busy and whether the user
 * declined it. It never reads titles, notes, places or guests, and keeps
 * nothing but the last answer in memory.
 *
 * The answer holds until the next event starts or ends, at most a minute, so
 * a burst of calls reads the calendar once and a meeting added or moved just
 * now still counts.
 */
internal class CalendarMeetings(
    private val clock: () -> Long = System::currentTimeMillis,
    private val readLimitMs: Long = READ_LIMIT_MS,
) {
    private data class Answer(
        val busy: Boolean,
        val from: Long,
        val until: Long,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var answer: Answer? = null

    /**
     * False without calendar permission, and when the calendar can't be read
     * within [readLimitMs]: the call being screened rings rather than waits.
     */
    suspend fun busyNow(context: Context): Boolean {
        if (!canRead(context)) {
            answer = null
            return false
        }
        val now = clock()
        answer?.let { if (now in it.from until it.until) return it.busy }
        val cancel = CancellationSignal()
        // On its own scope, so a calendar that hangs can't hold the caller past the limit.
        val reading = scope.async { read(context.applicationContext, now, cancel) }
        val fresh = withTimeoutOrNull(readLimitMs) { reading.await() }
        if (fresh == null) cancel.cancel()
        answer = fresh
        return fresh?.busy ?: false
    }

    /** The shared instance outlives a test; the next one starts with nothing read. */
    @VisibleForTesting
    fun forget() {
        answer = null
    }

    private fun read(
        context: Context,
        now: Long,
        cancel: CancellationSignal,
    ): Answer? =
        try {
            val horizon = now + ANSWER_LIFETIME_MS
            val uri =
                Instances.CONTENT_URI
                    .buildUpon()
                    .also {
                        ContentUris.appendId(it, now)
                        ContentUris.appendId(it, horizon)
                    }.build()
            context.contentResolver
                .query(uri, COLUMNS, "${Instances.VISIBLE} = 1", null, null, cancel)
                ?.use { cursor ->
                    var busy = false
                    var until = horizon
                    while (cursor.moveToNext()) {
                        val counts =
                            cursor.getInt(ALL_DAY) == 0 &&
                                cursor.getInt(AVAILABILITY) == Events.AVAILABILITY_BUSY &&
                                cursor.getInt(SELF_STATUS) != Attendees.ATTENDEE_STATUS_DECLINED
                        if (!counts) continue
                        val begin = cursor.getLong(BEGIN)
                        val end = cursor.getLong(END)
                        if (now in begin until end) {
                            busy = true
                            until = minOf(until, end)
                        } else if (begin > now) {
                            until = minOf(until, begin)
                        }
                    }
                    Answer(busy, now, until)
                }
        } catch (e: Exception) {
            // No calendar on this phone, access taken away mid-read, or the read ran out of time.
            Log.w(TAG, "Couldn't read the calendar", e)
            null
        }

    companion object {
        val shared = CalendarMeetings()

        fun canRead(context: Context): Boolean = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

        private const val TAG = "CalendarMeetings"
        internal const val ANSWER_LIFETIME_MS = 60_000L

        /** Well inside the few seconds Android gives call screening. */
        private const val READ_LIMIT_MS = 1_000L

        private val COLUMNS =
            arrayOf(
                Instances.BEGIN,
                Instances.END,
                Instances.ALL_DAY,
                Instances.AVAILABILITY,
                Instances.SELF_ATTENDEE_STATUS,
            )
        private const val BEGIN = 0
        private const val END = 1
        private const val ALL_DAY = 2
        private const val AVAILABILITY = 3
        private const val SELF_STATUS = 4
    }
}
