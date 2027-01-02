package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.data.EmergencyAlertText.Danger
import com.sysadmindoc.callshield.data.EmergencyAlertText.Places
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * The emergency alerts the texts on this phone told of (#81), one entry per
 * danger, place and sender. An alert ends only by a newer text that calls off
 * the same danger there. Without one it turns into "not confirmed", and never
 * disappears early.
 */
internal data class EmergencyAlertLog(
    val alerts: List<Alert> = emptyList(),
) {
    /** When something happened, by the wall clock and by one that a changed clock doesn't touch. [boot] counts restarts. */
    data class Moment(
        val wall: Long,
        val elapsed: Long,
        val boot: Int,
    ) {
        fun since(earlier: Moment): Long = (if (boot == earlier.boot) elapsed - earlier.elapsed else wall - earlier.wall).coerceAtLeast(0)

        fun minus(millis: Long) = Moment(wall - millis, elapsed - millis, boot)
    }

    data class Alert(
        val danger: Danger,
        val places: Places,
        /** "" for the official senders, which speak for one another. */
        val sender: String,
        /** Who sent [text], as the phone shows it. */
        val shownSender: String,
        val text: String,
        /** The message center's time of the newest text that announced it. Only ever compared with other such times. */
        val sentAt: Long,
        val seen: Moment,
        /** The message center's time of the text that called it off. */
        val endedAt: Long? = null,
        /** A text called something off without saying clearly that it was this. */
        val doubtful: Boolean = false,
    )

    enum class Level { NONE, CALLED_OFF, NOT_CONFIRMED, CAUTION, TAKE_COVER }

    /** What to show. [others] are the other dangers that are on or not confirmed over. */
    data class View(
        val level: Level,
        val alert: Alert? = null,
        val others: List<Danger> = emptyList(),
    )

    /** One text as it arrived. */
    data class Arrival(
        val sender: String,
        val body: String,
        val sentAt: Long,
        val now: Moment,
    )

    fun after(arrival: Arrival): EmergencyAlertLog {
        val sender = senderKey(arrival.sender) ?: return this
        val message = EmergencyAlertText.parse(arrival.body) ?: return this
        val sentAt = arrival.sentAt.takeIf { it > 0 } ?: arrival.now.wall
        // A text that waited for the phone to come back is as old as its own time says.
        val late = (arrival.now.wall - sentAt).takeIf { it in 0..GONE_MS } ?: 0
        val entry =
            Alert(
                danger = Danger.DRONE,
                places = message.places,
                sender = sender,
                shownSender = arrival.sender.trim().take(MAX_SENDER),
                text = arrival.body.trim().take(MAX_TEXT),
                sentAt = sentAt,
                seen = arrival.now.minus(late),
            )
        var next = pruned(arrival.now)
        message.ends.forEach { next = next.ended(it, entry) }
        if (message.unclearEnd) next = next.doubted(entry)
        message.starts.forEach { next = next.started(entry.copy(danger = it)) }
        return next.copy(alerts = next.alerts.sortedBy { it.seen.wall }.takeLast(MAX_ALERTS))
    }

    private fun started(alert: Alert): EmergencyAlertLog {
        val alreadyOver =
            alerts.any {
                it.endedAt != null && it.danger.isCoveredBy(alert.danger) && alert.sentAt <= it.endedAt &&
                    speaksFor(it.sender, alert.sender) && it.places.reach(alert.places) == Reach.ALL
            }
        if (alreadyOver) return this
        val at = alerts.indexOfFirst { it.danger == alert.danger && it.places == alert.places && it.sender == alert.sender }
        if (at < 0) return copy(alerts = alerts + alert)
        // The same text again, or one that was overtaken.
        if (alert.sentAt <= alerts[at].sentAt) return this
        return copy(alerts = alerts.toMutableList().also { it[at] = alert })
    }

    private fun ended(
        danger: Danger,
        by: Alert,
    ): EmergencyAlertLog {
        var found = false
        val next =
            alerts.map { alert ->
                val reach = by.places.reach(alert.places)
                if (!alert.danger.isCoveredBy(danger) || !speaksFor(by.sender, alert.sender) || reach == Reach.NONE) {
                    alert
                } else {
                    found = true
                    when {
                        // An older cancel says nothing about a newer alert.
                        by.sentAt <= (alert.endedAt ?: alert.sentAt) -> alert

                        reach == Reach.PART -> if (alert.endedAt == null) alert.copy(doubtful = true) else alert

                        else -> alert.copy(shownSender = by.shownSender, text = by.text, seen = by.seen, endedAt = by.sentAt, doubtful = false)
                    }
                }
            }
        // The start may still be on its way, and then it's already over.
        val own = if (found || by.sender.isNotEmpty()) emptyList() else listOf(by.copy(danger = danger, endedAt = by.sentAt))
        return copy(alerts = next + own)
    }

    private fun doubted(by: Alert) =
        copy(
            alerts =
                alerts.map {
                    if (it.endedAt == null && by.sentAt > it.sentAt && speaksFor(by.sender, it.sender)) it.copy(doubtful = true) else it
                },
        )

    fun pruned(now: Moment) = copy(alerts = alerts.filter { now.since(it.seen) < GONE_MS })

    fun view(now: Moment): View {
        val open = alerts.filter { it.endedAt == null && now.since(it.seen) < GONE_MS }
        val on = open.filter { isOn(it, now) }.minWithOrNull(compareBy<Alert> { it.danger }.thenByDescending { it.seen.wall })
        val shown = on ?: open.maxByOrNull { it.seen.wall }
        if (shown != null) {
            val level =
                when {
                    on == null -> Level.NOT_CONFIRMED
                    on.danger == Danger.DRONE -> Level.CAUTION
                    else -> Level.TAKE_COVER
                }
            return View(
                level,
                shown,
                open
                    .map { it.danger }
                    .distinct()
                    .minus(shown.danger)
                    .sorted(),
            )
        }
        val over = alerts.filter { it.endedAt != null && now.since(it.seen) < CALLED_OFF_MS }.maxByOrNull { it.seen.wall }
        return if (over == null) View(Level.NONE) else View(Level.CALLED_OFF, over)
    }

    private fun isOn(
        alert: Alert,
        now: Moment,
    ) = !alert.doubtful && now.since(alert.seen) < ON_MS

    /** How long until [view] changes by itself, or null when it won't. */
    fun nextChange(now: Moment): Long? =
        alerts
            .map { alert ->
                val age = now.since(alert.seen)
                when {
                    alert.endedAt != null -> CALLED_OFF_MS - age
                    isOn(alert, now) -> ON_MS - age
                    else -> GONE_MS - age
                }
            }.filter { it > 0 }
            .minOrNull()

    private enum class Reach { ALL, PART, NONE }

    /** How much of [other] a cancel for these places takes with it. */
    private fun Places.reach(other: Places): Reach =
        when {
            isEmpty || other.isEmpty -> Reach.ALL

            districts.isNotEmpty() && other.districts.isNotEmpty() -> if (districts.any { it in other.districts }) Reach.ALL else Reach.NONE

            // One district of a region that's on as a whole.
            districts.isNotEmpty() -> if (regions.isEmpty() || regions.any { it in other.regions }) Reach.PART else Reach.NONE

            // A whole region takes its districts along.
            other.regions.isEmpty() || regions.any { it in other.regions } -> Reach.ALL

            else -> Reach.NONE
        }

    companion object {
        /** An alert nobody called off is on for this long. */
        val ON_MS: Long = TimeUnit.HOURS.toMillis(6)
        val CALLED_OFF_MS: Long = TimeUnit.HOURS.toMillis(1)
        val GONE_MS: Long = TimeUnit.HOURS.toMillis(24)
        private const val MAX_ALERTS = 20
        private const val MAX_TEXT = 200
        private const val MAX_SENDER = 20
        private val official = setOf("RSCHS", "MCHS", "112", "РСЧС", "МЧС")

        /**
         * "" for an official sender and the name itself for any other sender
         * with letters, which can only end what it started. Null for a phone
         * number: anyone can send from one.
         */
        internal fun senderKey(sender: String): String? {
            val name = sender.trim().uppercase(Locale.ROOT)
            return when {
                name in official -> ""
                name.none(Char::isLetter) || PhoneIdentityCanonicalizer.isPhoneSender(name) -> null
                else -> name
            }
        }

        private fun speaksFor(
            sender: String,
            other: String,
        ) = sender.isEmpty() || sender == other

        /** The end of the drone danger ends the strike warning inside it, not the other way around. */
        private fun Danger.isCoveredBy(called: Danger) = this == called || (this == Danger.DRONE_STRIKE && called == Danger.DRONE)
    }
}
