package com.sysadmindoc.callshield.data

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import java.util.concurrent.CopyOnWriteArrayList

/** Android's calendar: the events that touch the time asked about, whatever they are, and a record of each read. */
class FakeCalendar : ContentProvider() {
    class Event(
        val begin: Long,
        val end: Long,
        val allDay: Boolean = false,
        val availability: Int = Events.AVAILABILITY_BUSY,
        val myAnswer: Int = Attendees.ATTENDEE_STATUS_ACCEPTED,
        val calendarShown: Boolean = true,
    )

    val events = CopyOnWriteArrayList<Event>()
    val reads = CopyOnWriteArrayList<List<String>>()

    /** Runs inside each read, for a calendar that's slow or refuses. */
    var onRead: () -> Unit = {}

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val columns = projection.orEmpty().toList()
        reads += columns
        onRead()
        val (from, to) = uri.pathSegments.takeLast(2).map(String::toLong)
        val rows = MatrixCursor(columns.toTypedArray())
        events
            .filter { it.begin <= to && it.end >= from && (it.calendarShown || selection != "${Instances.VISIBLE} = 1") }
            .forEach { event ->
                rows.addRow(
                    columns.map { column ->
                        when (column) {
                            Instances.BEGIN -> event.begin
                            Instances.END -> event.end
                            Instances.ALL_DAY -> if (event.allDay) 1 else 0
                            Instances.AVAILABILITY -> event.availability
                            Instances.SELF_ATTENDEE_STATUS -> event.myAnswer
                            else -> "private"
                        }
                    },
                )
            }
        return rows
    }

    override fun onCreate() = true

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
