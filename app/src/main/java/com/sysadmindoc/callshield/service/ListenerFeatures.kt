package com.sysadmindoc.callshield.service

/**
 * The features that read notifications and do nothing without access to them.
 * Home and the health check both ask for access by this one rule.
 */
internal data class ListenerFeatures(
    /** Message filtering, while something is left for it to do (see [messageFilter]). */
    val messageFilter: Boolean = false,
    val pushAlerts: Boolean = false,
    /** Meeting mode that goes by a meeting app's notification (see [meetingReadsNotifications]). */
    val meetingMode: Boolean = false,
    val hideCodes: Boolean = false,
    val callerNames: Boolean = false,
) {
    /**
     * Meeting mode, Hide codes and blocked caller names are off until someone
     * turns them on, so missing access always counts. Message filtering and push
     * alerts are on from the start, so they only count once access was there and
     * went away: whoever skipped that step of setup isn't asked again.
     */
    fun missAccess(
        granted: Boolean,
        everGranted: Boolean,
    ): Boolean = !granted && (meetingMode || hideCodes || callerNames || (everGranted && (messageFilter || pushAlerts)))

    companion object {
        /** With text blocking off it only matters where Android holds code texts back ([codeTextsHeld]), since it's what sees a code in time there. */
        fun messageFilter(
            filterOn: Boolean,
            blockSms: Boolean,
            codeTextsHeld: Boolean,
        ): Boolean = filterOn && (blockSms || codeTextsHeld)

        /** Calendar events alone don't need notification access. */
        fun meetingReadsNotifications(
            on: Boolean,
            apps: Set<String>,
            calendar: Boolean,
        ): Boolean = on && (apps.isNotEmpty() || !calendar)
    }
}
