package com.sysadmindoc.callshield.data

import java.time.LocalTime

/**
 * The hours of "Softer at night" (#53), in minutes since midnight. They only
 * decide how loud a ring is; quiet hours, which block, are a setting of their own.
 */
object NightHours {
    const val MINUTES_PER_HOUR = 60
    const val MINUTES_PER_DAY = 24 * MINUTES_PER_HOUR

    /**
     * Whether [minute] is inside [start] to [end], the end left out. A start
     * later than the end runs over midnight, and equal ones cover the whole day.
     */
    fun covers(
        minute: Int,
        start: Int,
        end: Int,
    ): Boolean =
        when {
            start == end -> true
            start < end -> minute in start until end
            else -> minute >= start || minute < end
        }

    /** The time on the phone's clock now. */
    fun now(): Int = LocalTime.now().let { it.hour * MINUTES_PER_HOUR + it.minute }
}
