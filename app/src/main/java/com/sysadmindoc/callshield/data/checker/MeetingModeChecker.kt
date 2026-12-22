package com.sysadmindoc.callshield.data.checker

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CalendarMeetings
import com.sysadmindoc.callshield.data.MeetingModeRegistry
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamRepository

/**
 * Meeting mode: silences a call from outside the user's contacts while one of
 * the meeting apps they picked shows an ongoing call notification (see
 * [MeetingModeRegistry]), or while a busy calendar event is running when they
 * turned that on (see [CalendarMeetings]). The apps ride on the notification
 * access CallShield already has; only the calendar needs a permission.
 *
 * It runs last of all that can stop a call, below every trusted caller's
 * allow and every spam layer, so it only catches a call that would otherwise
 * ring: spam still gets its own verdict and a trusted caller still gets
 * through. The screening service delivers it as a silence, never a reject, so
 * the caller reaches voicemail and Android still shows the missed call.
 */
internal class MeetingModeChecker(
    private val appContext: Context,
    private val spamHeuristics: SpamHeuristics,
    private val activeMeetingApps: () -> Set<String> = MeetingModeRegistry::activePackages,
    private val inCalendarEvent: suspend (Context) -> Boolean = CalendarMeetings.shared::busyNow,
    private val isContact: (Context, String) -> Boolean = { context, number -> spamHeuristics.isInContacts(context, number) },
) : IChecker {
    override val priority = CheckerPriority.MEETING_MODE
    override val name = MATCH_SOURCE

    override suspend fun isEnabled(ctx: CheckContext): Boolean =
        ctx.realtimeCall &&
            ctx.smsBody == null &&
            (ctx.prefs[SpamRepository.KEY_MEETING_MODE] ?: false) &&
            (!ctx.prefs[SpamRepository.KEY_MEETING_MODE_APPS].isNullOrEmpty() || usesCalendar(ctx.prefs))

    override suspend fun check(ctx: CheckContext): BlockResult? {
        if (meetingAppInUse(ctx.prefs, activeMeetingApps()) == null && !usesCalendar(ctx.prefs)) return null
        // Before the calendar, which a contact's call has no use for.
        if (isContact(appContext, ctx.number)) return null
        val meeting = meetingNow(appContext, ctx.prefs, activeMeetingApps(), inCalendarEvent) ?: return null
        return BlockResult.block(matchSource = MATCH_SOURCE, description = meeting)
    }

    companion object {
        const val MATCH_SOURCE = "meeting_mode"

        private fun usesCalendar(prefs: Preferences): Boolean = prefs[SpamRepository.KEY_MEETING_MODE_CALENDAR] == true

        /**
         * What meeting the user is in right now, in words for the log: the
         * picked app holding a call, or a calendar event. Null when meeting
         * mode is off or nothing is running. The screening service also uses
         * it for a withheld number, which never reaches the checkers.
         */
        suspend fun meetingNow(
            context: Context,
            prefs: Preferences,
            activeMeetingApps: Set<String> = MeetingModeRegistry.activePackages(),
            inCalendarEvent: suspend (Context) -> Boolean = CalendarMeetings.shared::busyNow,
        ): String? {
            if (prefs[SpamRepository.KEY_MEETING_MODE] != true) return null
            meetingAppInUse(prefs, activeMeetingApps)?.let { return MeetingModeRegistry.displayName(it) }
            return if (usesCalendar(prefs) && inCalendarEvent(context)) context.getString(R.string.meeting_mode_calendar_event) else null
        }

        /** The picked app holding a meeting right now, or null when meeting mode is off or no picked app is in one. */
        fun meetingAppInUse(
            prefs: Preferences,
            activeMeetingApps: Set<String> = MeetingModeRegistry.activePackages(),
        ): String? {
            if (prefs[SpamRepository.KEY_MEETING_MODE] != true) return null
            val selected = prefs[SpamRepository.KEY_MEETING_MODE_APPS].orEmpty()
            return activeMeetingApps.firstOrNull { it in selected }
        }
    }
}
