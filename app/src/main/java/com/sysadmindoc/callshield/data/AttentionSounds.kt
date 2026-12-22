package com.sysadmindoc.callshield.data

import androidx.annotation.RawRes
import androidx.annotation.StringRes
import com.sysadmindoc.callshield.R

/**
 * The attention sounds CallShield brings along (#53), written by
 * scripts/generate_attention_sounds.py. The settings store the [id].
 */
enum class AttentionSound(
    val id: String,
    @param:RawRes val sound: Int,
    @param:StringRes val label: Int,
) {
    TWIN_BELL("twin_bell", R.raw.attention_twin_bell, R.string.settings_senior_attention_twin_bell),
    HORN("horn", R.raw.attention_horn, R.string.settings_senior_attention_horn),
    SONAR("sonar", R.raw.attention_sonar, R.string.settings_senior_attention_sonar),
    CAUTION_CHIME("caution_chime", R.raw.attention_caution_chime, R.string.settings_senior_attention_caution_chime),
    TWO_TONE("two_tone", R.raw.attention_two_tone, R.string.settings_senior_attention_two_tone),
    ;

    companion object {
        fun of(id: String): AttentionSound? = entries.firstOrNull { it.id == id }
    }
}

/**
 * A sound file the user added to the attention sounds. [file] is its name in
 * [TrustedMedia]'s folder, [name] what the file was called, for the list.
 */
data class OwnSound(
    val file: String,
    val name: String,
    val picked: Boolean = true,
) {
    companion object {
        const val MAX_SOUNDS = 5
        const val MAX_NAME = 60
        private val FIELD = Char(0x1F)
        private val RECORD = Char(0x1E)
        private const val PICKED = "1"

        fun encode(sounds: List<OwnSound>): String =
            sounds.joinToString(RECORD.toString()) { sound ->
                listOf(sound.file, sound.name, if (sound.picked) PICKED else "0").joinToString(FIELD.toString()) { field ->
                    field.replace(FIELD, ' ').replace(RECORD, ' ')
                }
            }

        fun decode(text: String?): List<OwnSound> =
            text
                .orEmpty()
                .split(RECORD)
                .mapNotNull { record ->
                    val fields = record.split(FIELD)
                    if (fields.size != FIELDS || fields[0].isBlank()) return@mapNotNull null
                    OwnSound(fields[0], fields[1], fields[2] == PICKED)
                }

        private const val FIELDS = 3
    }
}

/** When the attention sound changes, with two or more picked. The settings store the [id]. */
enum class AttentionRotation(
    val id: String,
    /** How many days one sound stays, or 0 when days don't come into it. */
    val days: Int = 0,
) {
    SAME("same"),
    EACH_CALL("each_call"),
    WEEK("week", 7),
    TWO_WEEKS("two_weeks", 14),
    ;

    companion object {
        fun of(id: String?): AttentionRotation = entries.firstOrNull { it.id == id } ?: SAME

        /**
         * The one of [picks] this ring plays, or null when there's none.
         * [last] is the one the call before played; [since] and [today] are
         * days since 1970. The day count alone decides a 7 or 14-day turn, so
         * nothing has to run in between, and a clock set back only moves the
         * turn, never out of the list.
         */
        fun pick(
            picks: List<String>,
            rotation: AttentionRotation,
            last: String?,
            since: Long,
            today: Long,
        ): String? {
            if (picks.isEmpty()) return null
            return when (rotation) {
                SAME -> picks.first()

                // The one after the last, so with two or more it's never the same twice running.
                EACH_CALL -> picks[(picks.indexOf(last) + 1) % picks.size]

                WEEK, TWO_WEEKS -> picks[Math.floorMod(Math.floorDiv(today - since, rotation.days.toLong()), picks.size.toLong()).toInt()]
            }
        }
    }
}
