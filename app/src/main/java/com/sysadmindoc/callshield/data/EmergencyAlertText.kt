package com.sysadmindoc.callshield.data

import java.util.Locale

/**
 * What an emergency text from Russia's civil defense services says (#81):
 * which dangers it announces, which it calls off, and where. Anything unclear
 * is read as the danger still being on, never as over.
 */
internal object EmergencyAlertText {
    /** Worst first. */
    enum class Danger(
        internal val code: Char,
    ) {
        MISSILE('M'),
        AIR_RAID('R'),
        AIRCRAFT('A'),

        /** A drone about to hit, one step above [DRONE]. */
        DRONE_STRIKE('S'),
        DRONE('D'),
    }

    /** The places a text names, without their case endings. */
    data class Places(
        val regions: Set<String> = emptySet(),
        val districts: Set<String> = emptySet(),
    ) {
        val isEmpty: Boolean get() = regions.isEmpty() && districts.isEmpty()
    }

    data class Message(
        val starts: Set<Danger>,
        val ends: Set<Danger>,
        /** Something was called off, but the text doesn't say what. */
        val unclearEnd: Boolean,
        val places: Places,
    )

    private const val MAX_CHARS = 1_000
    private const val WORD = "(?<!\\p{L})"
    private const val WORD_END = "(?!\\p{L})"

    /** A second danger sharing the noun, as in "ракетная и беспилотная опасность". */
    private const val JOINED = "(?:(?:,| и| или| ?/) ?\\p{L}{5,}){0,2}"
    private const val DRONE_NAME = "(?:беспилотн|бпла|бвс|бла$WORD_END|дрон)"

    private val quotes = Regex("[«»\"“”„'()\\[\\]]")
    private val spaces = Regex("[ \\t\\u00A0]+")

    private val abbreviations = setOf("обл", "р-н", "р-на", "р-не", "г", "гг", "о", "м", "мо", "го", "пос", "п", "ст", "ст-ца", "ст-це", "с", "д", "тел", "ул", "им", "пгт", "респ")

    /** A comma inside "ракетная, беспилотная опасность" doesn't end a clause. */
    private val clauseEnd = Regex("(?<!(?:ракетн|беспилотн|авиационн)\\p{L}{2,3}),|$WORD(?:но|однако|при этом)$WORD_END")

    private val missile =
        Regex(
            "${WORD}ракетн\\p{L}{2,3}$JOINED (?:опас|угроз|тревог|атак|удар|обстрел)" +
                "|$WORD(?:угроз|опас)\\p{L}*(?: \\p{L}+){0,3} ракет",
        )
    private val airRaid = Regex("${WORD}воздушн\\p{L}{2,3} (?:тревог|опас)")
    private val aircraft = Regex("${WORD}авиационн\\p{L}{2,3}$JOINED (?:опас|угроз|удар)|${WORD}авиаопас")
    private val droneStrike = Regex("$WORD(?:угроз|опас)\\p{L}*(?: \\p{L}+)? (?:удар|поражен|паден)\\p{L}*(?: \\p{L}+){0,2} $DRONE_NAME\\p{L}*")
    private val drone =
        Regex(
            "${WORD}беспилотн\\p{L}{2,3}$JOINED (?:опас|угроз|тревог|атак)" +
                "|$WORD(?:угроз|опас|атак|налет)\\p{L}*(?: \\p{L}+){0,3} $DRONE_NAME",
        )
    private val anyDrone = Regex(WORD + DRONE_NAME)

    /** "Отбой" and "отмена" as the news itself. "До отбоя" means the alert is on. */
    private val calledOff = Regex("$WORD(?:отбой|отмена|отменен[аоы]?|снят[аоы]?)$WORD_END")
    private val notCalledOff =
        Regex(
            "$WORD(?:не|нет|до|после|будет|будут|ожида\\p{L}*|дождит\\p{L}*|если|когда|при|сигнал[аеу]" +
                "|в связи|из-за|ввиду|вследствие|по причине|на фоне)$WORD_END",
        )
    private val stillOn = Regex("$WORD(?:сохран|оста[ею]тся|остается|продолж|действу)")
    private val ofDanger = Regex("$WORD(?:опас\\p{L}*ости|угрозы|тревоги)$WORD_END")
    private val unnamedEnd = Regex("${WORD}отбой$WORD_END|$WORD(?:отмена|отменен[аоы]?|снят[аоы]?)(?: \\p{L}+)? (?:тревог|опас|угроз)|(?:тревог|опас|угроз)\\p{L}* (?:отменен|снят)")

    /** Advice about a danger, not news of one, when it comes before the danger's name. */
    private val advice = Regex("$WORD(?:при|в случае|во время|что делать|правила|памятка)$WORD_END")
    private val none = Regex("${WORD}нет$WORD_END")
    private val drill =
        Regex(
            "(?<!не )$WORD(?:учебн\\p{L}* (?:\\p{L}+ )?(?:тревог|сигнал|опас)|тренировочн\\p{L}* (?:\\p{L}+ )?(?:тревог|сигнал|опас)" +
                "|провер\\p{L}* (?:\\p{L}+ ){0,2}(?:систем|сирен|оповещ))",
        )

    private const val PLACE = "(\\p{L}{3,}(?:-\\p{L}{2,})*)"
    private val regionBefore = Regex("$WORD$PLACE (?:обл$WORD_END|област\\p{L}*|кра[йяюе]$WORD_END|краем$WORD_END|республик\\p{L}*)")
    private val regionAfter = Regex("${WORD}респ(?:ублик\\p{L}*|\\.) $PLACE")
    private val districtBefore = Regex("$WORD$PLACE (?:р-н\\p{L}?$WORD_END|район\\p{L}*|(?:\\p{L}+ ){0,2}округ\\p{L}*|г\\.? ?о$WORD_END|м\\.? ?о$WORD_END)")
    private val districtAfter = Regex("$WORD(?:г\\.?|город[аеу]?|пос\\.?|поселк[аеу]|поселок|пгт\\.?|с\\.|сел[оеа]|д\\.|деревн\\p{L}+|ст\\.|ст-ц[аеы]|станиц[аеы]) $PLACE")
    private val notAPlace = Regex("^(?:городск|муниципальн|территори|област|район|округ|кра[йяе]|республик|наш|ваш|эт|вс|федеральн|автономн|жител|внимани|опас)")
    private val caseEnding = Regex("(?:(?:ск|цк)(?:ая|ой|ую|ий|ого|ому|ом|им|ие|их)|(?<=\\p{L}{3})(?:ая|ой|ую|ый|ий|ого|ому|ом|ым|ые|ых)|[аеуыияю])$")

    /** What [body] announces or calls off, or null when it's about neither or only a drill. */
    fun parse(body: String): Message? {
        val text =
            body
                .take(MAX_CHARS)
                .lowercase(Locale.ROOT)
                .replace('ё', 'е')
                .replace(quotes, " ")
                .replace(spaces, " ")
        if (drill.containsMatchIn(text)) return null
        val starts = linkedSetOf<Danger>()
        val ends = linkedSetOf<Danger>()
        var unclear = false
        for (sentence in sentences(text)) {
            // "Отбой ракетной опасности, угрозы БПЛА" calls off both.
            var ending = false
            for (clause in sentence.split(clauseEnd).map(String::trim)) {
                val named = dangersIn(clause)
                val off = calledOff.containsMatchIn(clause) && !notCalledOff.containsMatchIn(clause)
                val goesOn = stillOn.containsMatchIn(clause)
                when {
                    off && !goesOn && named.isNotEmpty() -> {
                        ends += named
                        ending = true
                    }

                    off && !goesOn && anyDrone.containsMatchIn(clause) -> {
                        ends += Danger.DRONE
                        ending = true
                    }

                    off && !goesOn -> {
                        unclear = unclear || unnamedEnd.containsMatchIn(clause)
                    }

                    ending && !goesOn && ofDanger.containsMatchIn(clause) -> {
                        ends += named
                    }

                    else -> {
                        starts += named.filter { isNews(it, clause) }
                    }
                }
            }
        }
        if (starts.isEmpty() && ends.isEmpty() && !unclear) return null
        // One text both ways about the same danger: it's on.
        return Message(starts, ends - starts, unclear, placesIn(text))
    }

    private fun dangersIn(clause: String): Set<Danger> =
        buildSet {
            if (missile.containsMatchIn(clause)) add(Danger.MISSILE)
            if (airRaid.containsMatchIn(clause)) add(Danger.AIR_RAID)
            if (aircraft.containsMatchIn(clause)) add(Danger.AIRCRAFT)
            if (droneStrike.containsMatchIn(clause)) add(Danger.DRONE_STRIKE)
            if (drone.containsMatchIn(clause.replace(droneStrike, " . "))) add(Danger.DRONE)
        }

    private fun isNews(
        danger: Danger,
        clause: String,
    ): Boolean {
        if (none.containsMatchIn(clause)) return false
        val at = patternOf(danger).find(clause)?.range?.first ?: return true
        return !advice.containsMatchIn(clause.take(at))
    }

    private fun patternOf(danger: Danger): Regex =
        when (danger) {
            Danger.MISSILE -> missile
            Danger.AIR_RAID -> airRaid
            Danger.AIRCRAFT -> aircraft
            Danger.DRONE_STRIKE -> droneStrike
            Danger.DRONE -> drone
        }

    /** Splits at sentence ends but not at the period of "Тел." or "обл.". */
    private fun sentences(text: String): List<String> {
        val parts = mutableListOf<String>()
        var from = 0
        text.forEachIndexed { at, char ->
            val ends = char in "!?;\n\r" || (char == '.' && text.substring(from, at).takeLastWhile { it.isLetter() || it == '-' } !in abbreviations)
            if (ends) {
                parts += text.substring(from, at)
                from = at + 1
            }
        }
        parts += text.substring(from)
        return parts.filter(String::isNotBlank)
    }

    private fun placesIn(text: String): Places =
        Places(
            regions = names(regionBefore, text) + names(regionAfter, text),
            districts = names(districtBefore, text) + names(districtAfter, text),
        )

    private fun names(
        pattern: Regex,
        text: String,
    ): Set<String> =
        pattern
            .findAll(text)
            .map { it.groupValues[1] }
            .filterNot(notAPlace::containsMatchIn)
            .map { it.replace(caseEnding, "") }
            .toSet()
}
