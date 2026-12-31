package com.sysadmindoc.callshield.data

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import kotlin.math.abs

/**
 * Senior care: aids for someone who misses calls because they can't hear or
 * see the phone ring. Everything is off until the master switch is on. Each
 * aid keeps its own switch, and only acts while the master is on, so turning
 * the master off and on again brings back the same picks.
 */
@Suppress("LongParameterList")
data class SeniorCareSettings(
    val enabled: Boolean = false,
    val ringerFloor: Boolean = false,
    val ringerFloorPercent: Int = DEFAULT_FLOOR_PERCENT,
    val escalatingRing: Boolean = false,
    val escalateAfterSeconds: Int = DEFAULT_ESCALATE_AFTER_SECONDS,
    val missedCallReminders: Boolean = false,
    val reminderMinutes: Int = DEFAULT_REMINDER_MINUTES,
    val spokenReminder: Boolean = false,
    // A file of the user's own that a reminder plays in place of its chime and
    // words (#65), "" for none. It stays on this phone, as the own sounds below do.
    val reminderRecording: String = "",
    val flashAlerts: Boolean = false,
    val speakCaller: Boolean = false,
    val strongVibration: Boolean = false,
    // A pulsing frame around the screen while it rings (#53); needs "Display over other apps".
    val pulseScreen: Boolean = false,
    // Not an aid that acts on a ring: it keeps quick Block actions out of reach,
    // so a tap meant for something else can't block a caller the person needs.
    val hideBlockButtons: Boolean = false,
    // Acts once a call is answered, not while it rings, and needs a grant from
    // a computer, so the master switch's recommended set leaves it off.
    val speakerOnAnswer: Boolean = false,
    // Acts once a call is answered too, so it's a choice the recommended set leaves off.
    val callVolumeFloor: Boolean = false,
    val callVolumePercent: Int = DEFAULT_CALL_VOLUME_PERCENT,
    // A sound made to be noticed, in turns with the spoken name (#53). A choice
    // too: it's a second sound over the ringtone, which not everyone wants.
    val attentionSound: Boolean = false,
    // The built-in ones picked, by AttentionSound.id.
    val attentionSounds: Set<String> = setOf(AttentionSound.TWIN_BELL.id),
    // The user's own files, which stay on this phone, as trusted numbers' ring sounds do.
    val ownSounds: List<OwnSound> = emptyList(),
    val attentionRotation: AttentionRotation = AttentionRotation.SAME,
    // The day (since 1970) the 7 or 14-day turns count from.
    val attentionSince: Int = 0,
    // Each gap between reminders a little shorter or longer than picked (#53).
    val varyReminders: Boolean = false,
    // The missed calls as a large card over the screen too (#78); needs "Display over other apps".
    val reminderCard: Boolean = false,
    // Opening CallShield's Recent calls counts as having seen the missed calls (#78).
    val recentsEndReminders: Boolean = false,
    // The strong vibration's rhythm (#53).
    val vibrationPattern: VibrationPattern = VibrationPattern.LONG_PULSES,
    // How loud CallShield's own sounds play next to the ringtone, and their shape (#53).
    val soundGainDb: Int = SoundTuning.DEFAULT_GAIN_DB,
    val soundShape: SoundShape = SoundShape.AS_RECORDED,
    // The speech engine that says the caller and the reminder, by package; empty is the phone's default (#76).
    val speechEngine: String = "",
    // Between these hours a ring stays at or under a cap, with nothing flashing (#53). It blocks nothing.
    val softerAtNight: Boolean = false,
    val nightStartMinutes: Int = DEFAULT_NIGHT_START_MINUTES,
    val nightEndMinutes: Int = DEFAULT_NIGHT_END_MINUTES,
    val nightCapPercent: Int = DEFAULT_NIGHT_CAP_PERCENT,
    // Numbers on the allow list ring as they do by day.
    val nightTrustedExempt: Boolean = true,
) {
    val keepRingerAudible: Boolean get() = enabled && ringerFloor
    val ringLouder: Boolean get() = enabled && escalatingRing
    val remindMissedCalls: Boolean get() = enabled && missedCallReminders
    val speakReminder: Boolean get() = remindMissedCalls && spokenReminder
    val showReminderCard: Boolean get() = remindMissedCalls && reminderCard
    val endRemindersOnRecents: Boolean get() = remindMissedCalls && recentsEndReminders
    val flash: Boolean get() = enabled && flashAlerts
    val screenPulse: Boolean get() = enabled && pulseScreen
    val announceCaller: Boolean get() = enabled && speakCaller
    val vibrateStrongly: Boolean get() = enabled && strongVibration
    val hidesBlockButtons: Boolean get() = enabled && hideBlockButtons
    val turnOnSpeaker: Boolean get() = enabled && speakerOnAnswer
    val keepCallVolume: Boolean get() = enabled && callVolumeFloor

    /** Every attention sound picked, in the list's order: built-in ids, then own file names. */
    val attentionPicks: List<String>
        get() = AttentionSound.entries.map { it.id }.filter { it in attentionSounds } + ownSounds.filter { it.picked }.map { it.file }
    val playAttention: Boolean get() = enabled && attentionSound && attentionPicks.isNotEmpty()

    /** The files in the app's own storage that these settings name (see TrustedMedia). */
    val storedFiles: Set<String> get() = (ownSounds.map { it.file } + reminderRecording).filterTo(mutableSetOf()) { it.isNotEmpty() }

    /** How the spoken name, the attention sound, a person's ring sound and the reminder chime play. */
    val soundTuning: SoundTuning get() = SoundTuning(soundGainDb, soundShape)

    val softenNights: Boolean get() = enabled && softerAtNight

    /** The most of the ring volume a ring gets at [minuteOfDay], or null when it isn't held down then. */
    fun nightCapAt(minuteOfDay: Int): Int? = nightCapPercent.takeIf { softenNights && NightHours.covers(minuteOfDay, nightStartMinutes, nightEndMinutes) }

    /** Whether any aid does something while a call rings. */
    val actsOnRing: Boolean
        get() =
            keepRingerAudible || ringLouder || flash || announceCaller || vibrateStrongly || screenPulse || playAttention || softenNights

    fun sanitized(): SeniorCareSettings =
        copy(
            ringerFloorPercent = ringerFloorPercent.coerceIn(MIN_FLOOR_PERCENT, MAX_FLOOR_PERCENT),
            escalateAfterSeconds = escalateAfterSeconds.coerceIn(MIN_ESCALATE_AFTER_SECONDS, MAX_ESCALATE_AFTER_SECONDS),
            reminderMinutes = REMINDER_MINUTE_CHOICES.minBy { abs(it - reminderMinutes) },
            callVolumePercent = callVolumePercent.coerceIn(MIN_FLOOR_PERCENT, MAX_FLOOR_PERCENT),
            attentionSounds = attentionSounds.filterTo(linkedSetOf()) { AttentionSound.of(it) != null },
            ownSounds = ownSounds.distinctBy { it.file }.take(OwnSound.MAX_SOUNDS),
            attentionSince = attentionSince.coerceAtLeast(0),
            soundGainDb = soundGainDb.coerceIn(SoundTuning.MIN_GAIN_DB, SoundTuning.MAX_GAIN_DB),
            speechEngine = speechEngine.trim().takeIf { it.length <= MAX_PACKAGE_LENGTH && PACKAGE_NAME.matches(it) }.orEmpty(),
            nightStartMinutes = nightStartMinutes.coerceIn(0, NightHours.MINUTES_PER_DAY - 1),
            nightEndMinutes = nightEndMinutes.coerceIn(0, NightHours.MINUTES_PER_DAY - 1),
            nightCapPercent = nightCapPercent.coerceIn(MIN_NIGHT_CAP_PERCENT, MAX_NIGHT_CAP_PERCENT),
        )

    fun writeTo(preferences: MutablePreferences) {
        val clean = sanitized()
        preferences[SpamRepository.KEY_SENIOR_CARE] = clean.enabled
        preferences[SpamRepository.KEY_SENIOR_RINGER_FLOOR] = clean.ringerFloor
        preferences[SpamRepository.KEY_SENIOR_RINGER_FLOOR_PERCENT] = clean.ringerFloorPercent
        preferences[SpamRepository.KEY_SENIOR_ESCALATING_RING] = clean.escalatingRing
        preferences[SpamRepository.KEY_SENIOR_ESCALATE_AFTER_SECONDS] = clean.escalateAfterSeconds
        preferences[SpamRepository.KEY_SENIOR_MISSED_CALL_REMINDERS] = clean.missedCallReminders
        preferences[SpamRepository.KEY_SENIOR_REMINDER_MINUTES] = clean.reminderMinutes
        preferences[SpamRepository.KEY_SENIOR_SPOKEN_REMINDER] = clean.spokenReminder
        if (clean.reminderRecording.isEmpty()) {
            preferences.remove(SpamRepository.KEY_SENIOR_REMINDER_RECORDING)
        } else {
            preferences[SpamRepository.KEY_SENIOR_REMINDER_RECORDING] = clean.reminderRecording
        }
        preferences[SpamRepository.KEY_SENIOR_FLASH] = clean.flashAlerts
        preferences[SpamRepository.KEY_SENIOR_SPEAK_CALLER] = clean.speakCaller
        preferences[SpamRepository.KEY_SENIOR_STRONG_VIBRATION] = clean.strongVibration
        preferences[SpamRepository.KEY_SENIOR_PULSE_SCREEN] = clean.pulseScreen
        preferences[SpamRepository.KEY_SENIOR_HIDE_BLOCK_BUTTONS] = clean.hideBlockButtons
        preferences[SpamRepository.KEY_SENIOR_SPEAKER_ON_ANSWER] = clean.speakerOnAnswer
        preferences[SpamRepository.KEY_SENIOR_CALL_VOLUME_FLOOR] = clean.callVolumeFloor
        preferences[SpamRepository.KEY_SENIOR_CALL_VOLUME_PERCENT] = clean.callVolumePercent
        preferences[SpamRepository.KEY_SENIOR_ATTENTION_SOUND] = clean.attentionSound
        preferences[SpamRepository.KEY_SENIOR_ATTENTION_SOUNDS] = clean.attentionSounds
        if (clean.ownSounds.isEmpty()) {
            preferences.remove(SpamRepository.KEY_SENIOR_OWN_SOUNDS)
        } else {
            preferences[SpamRepository.KEY_SENIOR_OWN_SOUNDS] = OwnSound.encode(clean.ownSounds)
        }
        preferences[SpamRepository.KEY_SENIOR_ATTENTION_ROTATION] = clean.attentionRotation.id
        preferences[SpamRepository.KEY_SENIOR_ATTENTION_SINCE] = clean.attentionSince
        preferences[SpamRepository.KEY_SENIOR_VARY_REMINDERS] = clean.varyReminders
        preferences[SpamRepository.KEY_SENIOR_REMINDER_CARD] = clean.reminderCard
        preferences[SpamRepository.KEY_SENIOR_RECENTS_END_REMINDERS] = clean.recentsEndReminders
        preferences[SpamRepository.KEY_SENIOR_VIBRATION_PATTERN] = clean.vibrationPattern.id
        preferences[SpamRepository.KEY_SENIOR_SOUND_GAIN_DB] = clean.soundGainDb
        preferences[SpamRepository.KEY_SENIOR_SOUND_SHAPE] = clean.soundShape.id
        preferences[SpamRepository.KEY_SENIOR_SPEECH_ENGINE] = clean.speechEngine
        preferences[SpamRepository.KEY_SENIOR_SOFTER_AT_NIGHT] = clean.softerAtNight
        preferences[SpamRepository.KEY_SENIOR_NIGHT_START] = clean.nightStartMinutes
        preferences[SpamRepository.KEY_SENIOR_NIGHT_END] = clean.nightEndMinutes
        preferences[SpamRepository.KEY_SENIOR_NIGHT_CAP_PERCENT] = clean.nightCapPercent
        preferences[SpamRepository.KEY_SENIOR_NIGHT_TRUSTED_EXEMPT] = clean.nightTrustedExempt
    }

    companion object {
        const val DEFAULT_FLOOR_PERCENT = 60
        const val MIN_FLOOR_PERCENT = 30
        const val MAX_FLOOR_PERCENT = 100
        const val FLOOR_STEP_PERCENT = 10
        const val DEFAULT_ESCALATE_AFTER_SECONDS = 10
        const val MIN_ESCALATE_AFTER_SECONDS = 5
        const val MAX_ESCALATE_AFTER_SECONDS = 30
        const val ESCALATE_STEP_SECONDS = 1
        const val DEFAULT_CALL_VOLUME_PERCENT = 70
        const val DEFAULT_REMINDER_MINUTES = 2
        val REMINDER_MINUTE_CHOICES = listOf(1, 2, 5)

        /** A speech engine is named by its app's package; anything else a backup carries is dropped. */
        private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        private const val MAX_PACKAGE_LENGTH = 255

        /** 10:00 PM to 7:00 AM. */
        const val DEFAULT_NIGHT_START_MINUTES = 22 * NightHours.MINUTES_PER_HOUR
        const val DEFAULT_NIGHT_END_MINUTES = 7 * NightHours.MINUTES_PER_HOUR
        const val DEFAULT_NIGHT_CAP_PERCENT = 40
        const val MIN_NIGHT_CAP_PERCENT = 20
        const val MAX_NIGHT_CAP_PERCENT = 60

        /** The aids' own switches, which the master's first turn-on fills in. */
        private val AID_SWITCHES =
            listOf(
                SpamRepository.KEY_SENIOR_RINGER_FLOOR,
                SpamRepository.KEY_SENIOR_ESCALATING_RING,
                SpamRepository.KEY_SENIOR_MISSED_CALL_REMINDERS,
                SpamRepository.KEY_SENIOR_SPOKEN_REMINDER,
                SpamRepository.KEY_SENIOR_FLASH,
                SpamRepository.KEY_SENIOR_SPEAK_CALLER,
                SpamRepository.KEY_SENIOR_STRONG_VIBRATION,
                SpamRepository.KEY_SENIOR_PULSE_SCREEN,
                SpamRepository.KEY_SENIOR_ATTENTION_SOUND,
            )

        /**
         * The set the master switch turns on. The flash and the screen pulse
         * stay a choice: a strobing light bothers other people in the room, and
         * a phone lying face down can't show the flash anyway. So does the
         * attention sound, a second sound over the ringtone.
         */
        private val RECOMMENDED =
            setOf(
                SpamRepository.KEY_SENIOR_RINGER_FLOOR,
                SpamRepository.KEY_SENIOR_ESCALATING_RING,
                SpamRepository.KEY_SENIOR_MISSED_CALL_REMINDERS,
                SpamRepository.KEY_SENIOR_SPOKEN_REMINDER,
                SpamRepository.KEY_SENIOR_SPEAK_CALLER,
                SpamRepository.KEY_SENIOR_STRONG_VIBRATION,
            )

        fun from(preferences: Preferences): SeniorCareSettings =
            SeniorCareSettings(
                enabled = preferences[SpamRepository.KEY_SENIOR_CARE] ?: false,
                ringerFloor = preferences[SpamRepository.KEY_SENIOR_RINGER_FLOOR] ?: false,
                ringerFloorPercent = preferences[SpamRepository.KEY_SENIOR_RINGER_FLOOR_PERCENT] ?: DEFAULT_FLOOR_PERCENT,
                escalatingRing = preferences[SpamRepository.KEY_SENIOR_ESCALATING_RING] ?: false,
                escalateAfterSeconds =
                    preferences[SpamRepository.KEY_SENIOR_ESCALATE_AFTER_SECONDS] ?: DEFAULT_ESCALATE_AFTER_SECONDS,
                missedCallReminders = preferences[SpamRepository.KEY_SENIOR_MISSED_CALL_REMINDERS] ?: false,
                reminderMinutes = preferences[SpamRepository.KEY_SENIOR_REMINDER_MINUTES] ?: DEFAULT_REMINDER_MINUTES,
                spokenReminder = preferences[SpamRepository.KEY_SENIOR_SPOKEN_REMINDER] ?: false,
                reminderRecording = preferences[SpamRepository.KEY_SENIOR_REMINDER_RECORDING].orEmpty(),
                flashAlerts = preferences[SpamRepository.KEY_SENIOR_FLASH] ?: false,
                speakCaller = preferences[SpamRepository.KEY_SENIOR_SPEAK_CALLER] ?: false,
                strongVibration = preferences[SpamRepository.KEY_SENIOR_STRONG_VIBRATION] ?: false,
                pulseScreen = preferences[SpamRepository.KEY_SENIOR_PULSE_SCREEN] ?: false,
                hideBlockButtons = preferences[SpamRepository.KEY_SENIOR_HIDE_BLOCK_BUTTONS] ?: false,
                speakerOnAnswer = preferences[SpamRepository.KEY_SENIOR_SPEAKER_ON_ANSWER] ?: false,
                callVolumeFloor = preferences[SpamRepository.KEY_SENIOR_CALL_VOLUME_FLOOR] ?: false,
                callVolumePercent = preferences[SpamRepository.KEY_SENIOR_CALL_VOLUME_PERCENT] ?: DEFAULT_CALL_VOLUME_PERCENT,
                attentionSound = preferences[SpamRepository.KEY_SENIOR_ATTENTION_SOUND] ?: false,
                attentionSounds = preferences[SpamRepository.KEY_SENIOR_ATTENTION_SOUNDS] ?: setOf(AttentionSound.TWIN_BELL.id),
                ownSounds = OwnSound.decode(preferences[SpamRepository.KEY_SENIOR_OWN_SOUNDS]),
                attentionRotation = AttentionRotation.of(preferences[SpamRepository.KEY_SENIOR_ATTENTION_ROTATION]),
                attentionSince = preferences[SpamRepository.KEY_SENIOR_ATTENTION_SINCE] ?: 0,
                varyReminders = preferences[SpamRepository.KEY_SENIOR_VARY_REMINDERS] ?: false,
                reminderCard = preferences[SpamRepository.KEY_SENIOR_REMINDER_CARD] ?: false,
                recentsEndReminders = preferences[SpamRepository.KEY_SENIOR_RECENTS_END_REMINDERS] ?: false,
                vibrationPattern = VibrationPattern.of(preferences[SpamRepository.KEY_SENIOR_VIBRATION_PATTERN]),
                soundGainDb = preferences[SpamRepository.KEY_SENIOR_SOUND_GAIN_DB] ?: SoundTuning.DEFAULT_GAIN_DB,
                soundShape = SoundShape.of(preferences[SpamRepository.KEY_SENIOR_SOUND_SHAPE]),
                speechEngine = preferences[SpamRepository.KEY_SENIOR_SPEECH_ENGINE].orEmpty(),
                softerAtNight = preferences[SpamRepository.KEY_SENIOR_SOFTER_AT_NIGHT] ?: false,
                nightStartMinutes = preferences[SpamRepository.KEY_SENIOR_NIGHT_START] ?: DEFAULT_NIGHT_START_MINUTES,
                nightEndMinutes = preferences[SpamRepository.KEY_SENIOR_NIGHT_END] ?: DEFAULT_NIGHT_END_MINUTES,
                nightCapPercent = preferences[SpamRepository.KEY_SENIOR_NIGHT_CAP_PERCENT] ?: DEFAULT_NIGHT_CAP_PERCENT,
                nightTrustedExempt = preferences[SpamRepository.KEY_SENIOR_NIGHT_TRUSTED_EXEMPT] ?: true,
            ).sanitized()

        /**
         * Turns the master switch on or off. The first time it goes on, with no
         * aid ever picked, it turns on the recommended set; after that the
         * user's own picks stay as they are.
         */
        fun setEnabled(
            preferences: MutablePreferences,
            enabled: Boolean,
        ) {
            preferences[SpamRepository.KEY_SENIOR_CARE] = enabled
            if (enabled && AID_SWITCHES.none { preferences.contains(it) }) {
                AID_SWITCHES.forEach { preferences[it] = it in RECOMMENDED }
            }
        }
    }
}
