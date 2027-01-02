package com.sysadmindoc.callshield.data

import java.util.Locale

/**
 * Russian scam texts (#75): a break-in alarm with the scammer's own number, a
 * SIM card that is about to "expire", a code that "cancels" a loan nobody asked
 * for, the "safe account", and a fine or a parcel with a stranger's link.
 *
 * Banks and the state portal send nearly the same alarms themselves, so an
 * alarm alone never counts. What gives a scam away is where it sends you: to a
 * mobile number, or to a site that isn't the sender's. A bank's short number
 * (900) or its 8 800 line, a card's last digits and a warning about scammers
 * all keep a real text out.
 *
 * It reads the text in lowercase, with ё as е and Latin look-alikes inside a
 * Russian word turned back. No `\b` or `\w`: Android's regex engine counts
 * Cyrillic in them and the JVM's doesn't.
 */
internal object SmsRussianScam {
    enum class Kind {
        /** An alarm that wants a call to a number written in the text. */
        CALL,

        /** Worded like a known scam, whatever it asks for. */
        WORDING,
    }

    private const val START = "(?<!\\p{L})"
    private const val END = "(?!\\p{L})"

    /** The state portal's own numbers, as on gosuslugi.ru, without the 7 or 8 in front. */
    private val PORTAL_LINES = setOf("8001007010", "4957274747")
    private const val NATIONAL_DIGITS = 10

    /** How far into a text its sender's name can be: "Почта России: ваша посылка...". */
    private const val SENDER_CHARS = 60

    /** Sites the named senders use, and the banks, carriers and shops that pass their notices on. */
    private val KNOWN_SITES =
        (
            "gosuslugi.ru gov.ru nalog.ru mos.ru mosreg.ru spb.ru tatarstan.ru cbr.ru pochta.ru cdek.ru sberbank.ru sber.ru " +
                "vtb.ru tbank.ru t.bank tinkoff.ru alfabank.ru gazprombank.ru psbank.ru yandex.ru ya.ru vk.ru vk.com max.ru " +
                "mts.ru megafon.ru beeline.ru t2.ru rt.ru ozon.ru wildberries.ru wb.ru avito.ru"
        ).split(' ')

    // ── What a text says ──

    private val line = Regex("(?<![0-9+])(?:\\+?7|8)[ ()-]{0,3}[0-9]{3}[ ()-]{0,3}[0-9](?:[ ()-]{0,2}[0-9]){6}(?![0-9])")
    private val askToCall =
        Regex(
            "$START(?:(?:по|пере)?звоните|наберите|свяжитесь|связаться|обратитесь|обращайтесь|уточнить|инфо" +
                "|(?:по )?(?:номеру|телефону)$END|тел[.: ]|горяч\\p{L}+ лини|служб\\p{L}+ (?:поддержк|безопасн))",
        )
    private val denial =
        Regex(
            "$START(?:не вы$END|не ваш\\p{L}* действи" +
                "|не (?:подавали|оформляли|запрашивали|оставляли|совершали|входили|выполняли|заказывали|делали|отправляли|меняли)$END)",
        )
    private val breakIn =
        Regex(
            "$START(?:нов\\p{L}+ устройств|вход\\p{L}* (?:в|на) (?:ваш\\p{L}* )?(?:личн|портал|госуслуг|аккаунт|кабинет|учетн|систем|приложени)" +
                "|подозрительн|несанкционирован|взлом|скомпрометирован|(?:за|раз)блокирован|попытк)|доверенност|2.?ндфл",
        )
    private val portal = Regex("$START(?:гос.?услуг|епгу$END|есиа$END)")
    private val money =
        Regex(
            "$START(?:банк|кредит|займ|заем|карт(?:а|ы|е|у|ой)$END|счет|списан|перевод|сим.?карт|перенос\\p{L}* номера|личн\\p{L}+ кабинет" +
                "|аккаунт|учетн\\p{L}+ запис)",
        )
    private val moneyAlarm = Regex("$START(?:(?:за|раз)блокирован|приостановлен|подозрительн|несанкционирован|взлом|попытк|нов\\p{L}+ устройств)")

    /** An unpaid bill is why a small internet provider locks an account and gives its own number. */
    private val unpaid = Regex("$START(?:неуплат|задолженност|баланс|пополн|оплат)")

    /** The last digits of a card or an account, which a mass text can't know. */
    private val cardEnding = Regex("(?:$START(?:карт\\p{L}*|счет\\p{L}*|visa|mir|мир|mastercard|maestro|ecmc)|\\*)[ *x•.-]{0,5}[0-9]{4}(?![0-9])")
    private val warning =
        Regex("$START(?:мошенни|аферист|обман|осторожн|бдительн|никогда|не (?:существует|бывает|верьте|переводите|называйте|перезванивайте|прос[ия]т))")

    private val expiring =
        Regex(
            "$START(?:(?:срок\\p{L}{0,2} (?:действия )?(?:ваш\\p{L}* )?(?:договор|сим.?карт|sim|номера)|договор\\p{L}{0,3} (?:на )?(?:связ|услуг\\p{L}* связи)" +
                "|(?:сим|sim).?карт)[^.!?]{0,60}?(?:истека|истек|заканчива|закончи|просроч)" +
                "|(?:истека|истек|заканчива|закончи)\\p{L}* срок\\p{L}* (?:действия )?(?:ваш\\p{L}* )?(?:договор|сим.?карт|sim|номера))",
        )
    private val phoneService = Regex("$START(?:абонент|сим.?карт|sim|мобильн|оператор\\p{L}* связи|договор\\p{L}* (?:на )?(?:связ|услуг\\p{L}* связи))")
    private val renew = Regex("$START(?:продл|перезаключ|код|ссылк|кабинет|(?:по|пере)?звоните|(?:за)?блокиров|отключ)|http")

    /** Contracts that do run out, and a balance that needs a top-up. */
    private val otherContract =
        Regex(
            "$START(?:осаго|каско|страх|полис|аренд|вклад|найм|подписк|абонемент|акци|скидк|пакет|тариф|баланс|пополн|паспорт" +
                "|миграц|поверк|счетчик|газ|водо|электро|теплов|домофон|обслуживани)",
        )

    private val cancelCode = Regex("$START(?:код\\p{L}{0,3} (?:для )?(?:отмены|отказа))$END")
    private val cancelled = Regex("$START(?:кредит|займ|заем|списани|перевод|доверенност|перенос\\p{L}* номера)")
    private val anOrder = Regex("$START(?:заказ|доставк|брон|запис)")

    private val neverAsked = Regex("$START(?:кредит|займ|заем|доверенност|перенос\\p{L}* номера)|2.?ндфл")
    private val urgent = Regex("$START(?:срочно|немедленно|незамедлительно|специалист|поддержк)")
    private val anyNumber = Regex("$START(?:(?:по|пере)?звоните|наберите|номер\\p{L}*|телефон\\p{L}*|тел)[ .:]{0,3}(?:(?:на|по) )?(?:номер\\p{L}* )?\\+?[0-9]")

    private val safeAccount = Regex("$START(?:безопасн|защищенн|резервн)\\p{L}* (?:банковск\\p{L}* )?(?:счет|ячейк)")
    private val moveMoney = Regex("$START(?:перевед|перевест|переведи|перечисл|зачисл|перемест|внес|сохран|перевод)")

    private val centralBank = Regex("^[^\\p{L}]{0,5}(?:уведомление )?(?:от )?(?:центробанк|центральн\\p{L}+ банк|цб рф|банк\\p{L}? россии|(?:рос)?финмониторинг)")
    private val accountAlarm = Regex("$START(?:зафиксирован|несанкционирован|подозрительн|попытк|заблокирован|приостановлен)")

    private val senders =
        Regex(
            "$START(?:гос.?услуг|епгу$END|есиа$END|фнс$END|налогов\\p{L}+ (?:служб|инспекц)|фссп$END|служб\\p{L}+ судебн" +
                "|почт\\p{L}+ росси|сдэк$END|центробанк|цб рф)",
        )
    private val demand =
        Regex(
            "$START(?:(?:за|раз)блокир|задолженност|арест|штраф|пошлин|уточн\\p{L}+ (?:ваш\\p{L}* )?(?:адрес|данн)|уточнени\\p{L}+ (?:адрес|данн)" +
                "|подтверд\\p{L}+ (?:ваш\\p{L}* )?(?:адрес|данн|личност)|не (?:удалось |была |был )?доставл|компенсац|выплат)",
        )
    private val host = Regex("(?<![\\p{L}\\p{N}@._-])(?:[\\p{L}0-9-]+\\.)+(?:[a-z]{2,24}|рф|xn--[a-z0-9-]+)(?![\\p{L}\\p{N}])")

    private val codePhrase =
        Regex(
            "$START(?:(?:одноразов|проверочн|секретн)\\p{L}* (?:код|парол)|код\\p{L}{0,3} (?:для )?(?:подтвержден|вход|доступа|авторизаци|безопасност)" +
                "|парол\\p{L}* (?:для )?(?:вход|подтвержден)|(?:никому )?не (?:сообщайте|говорите|называйте|передавайте) (?:\\p{L}+ ){0,2}(?:код|парол)" +
                "|код[^.!?]{0,40}[.!] (?:никому )?не (?:сообщайте|говорите|называйте|передавайте))",
        )
    private val promo = Regex("$START(?:скидк|промо|бонус|выигр|казино|ставк|розыгрыш)")
    private val codeDigits = Regex("(?<![0-9])[0-9]{4,8}(?![0-9])")

    /** What [visible] gives away, or null. Takes [SmsTextNormalizer.Result.visible]. */
    fun find(visible: String): Kind? {
        val text = plain(visible) ?: return null
        return when {
            wantsACallToItsOwnLine(text) -> Kind.CALL
            expiringSim(text) || cancelsWithACode(text) || neverAskedFor(text) || usesASafeAccount(text) -> Kind.WORDING
            posesAsTheCentralBank(text) || sendsToAStrangersSite(text) -> Kind.WORDING
            else -> null
        }
    }

    /** True for a one-time code text that shows none of the scams above. */
    fun isCodeText(visible: String): Boolean {
        val text = plain(visible) ?: return false
        return codePhrase.containsMatchIn(text) &&
            codeDigits.containsMatchIn(text) &&
            !promo.containsMatchIn(text) &&
            find(visible) == null
    }

    private fun wantsACallToItsOwnLine(text: String): Boolean {
        val lines = line.findAll(text).map { match -> match.value.filter { it in '0'..'9' }.takeLast(NATIONAL_DIGITS) }.toList()
        val denied = denial.containsMatchIn(text)
        if (lines.isEmpty() || !(denied || askToCall.containsMatchIn(text))) return false
        if (portal.containsMatchIn(text)) {
            val warned = warning.containsMatchIn(text)
            val stranger = lines.none { it in PORTAL_LINES } && !(warned && lines.all(::isFreeLine))
            return stranger && (denied || breakIn.containsMatchIn(text))
        }
        return lines.any { it.startsWith("9") } &&
            money.containsMatchIn(text) &&
            (denied || moneyAlarm.containsMatchIn(text)) &&
            !unpaid.containsMatchIn(text) &&
            !cardEnding.containsMatchIn(text)
    }

    private fun isFreeLine(national: String): Boolean = national.startsWith("800") || national.startsWith("804")

    /** No Russian carrier's contract or SIM card runs out on a date. */
    private fun expiringSim(text: String): Boolean =
        expiring.containsMatchIn(text) &&
            phoneService.containsMatchIn(text) &&
            renew.containsMatchIn(text) &&
            !otherContract.containsMatchIn(text) &&
            !warning.containsMatchIn(text)

    private fun cancelsWithACode(text: String): Boolean =
        cancelCode.containsMatchIn(text) &&
            cancelled.containsMatchIn(text) &&
            !cardEnding.containsMatchIn(text) &&
            !anOrder.containsMatchIn(text)

    /** "If you didn't apply, contact support at once", with no number to call, which a real bank gives. */
    private fun neverAskedFor(text: String): Boolean =
        neverAsked.containsMatchIn(text) &&
            denial.containsMatchIn(text) &&
            urgent.containsMatchIn(text) &&
            askToCall.containsMatchIn(text) &&
            !cardEnding.containsMatchIn(text) &&
            !anyNumber.containsMatchIn(text)

    private fun usesASafeAccount(text: String): Boolean = safeAccount.containsMatchIn(text) && moveMoney.containsMatchIn(text) && !warning.containsMatchIn(text)

    /** The central bank has no accounts for people and never texts them. */
    private fun posesAsTheCentralBank(text: String): Boolean = centralBank.containsMatchIn(text) && accountAlarm.containsMatchIn(text) && !warning.containsMatchIn(text)

    private fun sendsToAStrangersSite(text: String): Boolean =
        senders.containsMatchIn(text.take(SENDER_CHARS)) &&
            demand.containsMatchIn(text) &&
            !warning.containsMatchIn(text) &&
            host.findAll(text).any { match -> KNOWN_SITES.none { match.value == it || match.value.endsWith(".$it") } }

    private val letters = Regex("\\p{L}+")

    /** [visible] in lowercase with each Russian word in Russian letters, or null when there's no Russian in it. */
    private fun plain(visible: String): String? {
        if (visible.none(::isRussian)) return null
        return letters.replace(visible.lowercase(Locale.ROOT)) { match ->
            val word = match.value
            if (word.any(::isRussian)) word.map { RUSSIAN_TWINS[it] ?: it }.joinToString("") else word
        }
    }

    private fun isRussian(char: Char): Boolean = char in '\u0400'..'\u045F'

    /** Lowercase Latin letters that pass for Russian ones, and ё, which people type as е. */
    private val RUSSIAN_TWINS: Map<Char, Char> =
        mapOf(
            'a' to '\u0430',
            'b' to '\u0432',
            'c' to '\u0441',
            'e' to '\u0435',
            'h' to '\u043D',
            'k' to '\u043A',
            'm' to '\u043C',
            'o' to '\u043E',
            'p' to '\u0440',
            't' to '\u0442',
            'x' to '\u0445',
            'y' to '\u0443',
            '\u0451' to '\u0435',
        )
}
