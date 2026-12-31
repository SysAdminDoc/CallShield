package com.sysadmindoc.callshield.data

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy.TrustedPerson

/**
 * The emergency contacts on the lock screen (#80): one or two people a
 * notification there calls with one tap and no PIN. Off until someone turns it on.
 */
data class LockScreenCallSettings(
    val enabled: Boolean = false,
    /** In the order the buttons show them. */
    val people: List<TrustedPerson> = emptyList(),
) {
    /** Whether there's anything to show. */
    val active: Boolean get() = enabled && people.isNotEmpty()

    /** [people] with the one at [index] replaced, added at the end, or taken off when [person] is null. */
    fun withPerson(
        index: Int,
        person: TrustedPerson?,
    ): LockScreenCallSettings {
        val changed = people.toMutableList()
        when {
            index in changed.indices && person == null -> changed.removeAt(index)
            index in changed.indices && person != null -> changed[index] = person
            person != null -> changed += person
        }
        return copy(people = clean(changed))
    }

    fun writeTo(preferences: MutablePreferences) {
        val kept = clean(people)
        preferences[SpamRepository.KEY_LOCK_SCREEN_CALL] = enabled
        if (kept.isEmpty()) {
            preferences.remove(SpamRepository.KEY_LOCK_SCREEN_CALL_PEOPLE)
        } else {
            preferences[SpamRepository.KEY_LOCK_SCREEN_CALL_PEOPLE] = encode(kept)
        }
    }

    companion object {
        /** Two buttons fit side by side on a small phone's lock screen; three don't. */
        const val MAX_PEOPLE = 2

        fun from(preferences: Preferences): LockScreenCallSettings =
            LockScreenCallSettings(
                enabled = preferences[SpamRepository.KEY_LOCK_SCREEN_CALL] ?: false,
                people = decode(preferences[SpamRepository.KEY_LOCK_SCREEN_CALL_PEOPLE]),
            )

        /** One person a line, as "number=name". */
        fun encode(people: List<TrustedPerson>): String = people.joinToString("\n") { "${it.number}=${it.name}" }

        /** Skips a line with no number a dialer could call, a repeated number, and anyone past the second. */
        fun decode(stored: String?): List<TrustedPerson> =
            clean(
                stored.orEmpty().lines().mapNotNull { line ->
                    CallTimeLimitPolicy.trustedPerson(name = line.substringAfter('=', ""), number = line.substringBefore('='))
                },
            )

        private fun clean(people: List<TrustedPerson>): List<TrustedPerson> =
            people
                .mapNotNull { CallTimeLimitPolicy.trustedPerson(it.name.replace(LINE_BREAKS, " "), it.number) }
                .fold(emptyList<TrustedPerson>()) { kept, person ->
                    if (kept.any { CallTimeLimitPolicy.sameNumber(it.number, person.number) }) kept else kept + person
                }.take(MAX_PEOPLE)

        private val LINE_BREAKS = Regex("[\\r\\n]+")
    }
}
