package com.sysadmindoc.callshield.data

import java.util.Locale

/**
 * Call lures: a text with no link that names a purchase you never made, or a
 * court file about to close, and wants you on the phone. In Portuguese (the
 * "direct debit at a shop" and "compra em análise" texts) and Turkish (the
 * fake law office).
 *
 * What keeps a real notice out is what a mass text can't know: the last
 * digits of the card, or the number of the court file. Measured locally on a
 * public Turkish collection on 2027-01-01: 3 in 4 of its law-office texts
 * matched, and 1 of its 924 normal ones.
 *
 * It reads the text without accents and in lowercase, so the patterns are
 * plain ASCII and the JVM's and Android's regex engines agree on them.
 */
internal object SmsCallLure {
    /** [namesLine] is true when the text also spells out a number to call. */
    data class Match(
        val namesLine: Boolean,
    )

    /** How far around "call 0800..." the purchase can be. */
    private const val CHARGE_BEFORE = 240
    private const val CHARGE_AFTER = 120

    private const val START = "(?<![a-z0-9])"
    private const val LINE = "\\+?\\(?[0-9](?:[ \\t.()-]{0,2}[0-9]){7,14}"

    // ── Portuguese: a purchase you didn't make ──

    private val callLine =
        Regex("$START(?:ligue|ligar|liga|telefone|contat|contact|central|entre em contat)[^0-9]{0,60}?$LINE")

    private val denial =
        Regex("${START}(?:nao (?:[ao]s? )?(?:reconhec|autoriz|foi voce|foi o sr|foste tu|fez|efetu|realiz|solicit)|desconhec)")
    private val charge =
        Regex("${START}(?:compra|debito|transac|transfer|pagamento|pix|emprestimo|cobranca|carteira|operac)")

    // "To cancel, call" and "questions? call" are on real receipts too, so they
    // need a purchase that went through and the kind of sum that frightens.
    private val cancelOrAsk = Regex("${START}(?:cancel|duvida)")
    private val purchase = Regex("${START}(?:compra|debito|pix|emprestimo)")
    private val wentThrough =
        Regex("${START}(?:aprovad|realizad|efetuad|em analise|processad|agendad|autorizad|regist(?:r)?ad|pendente|solicitad|com sucesso)")
    private val bigSum = Regex("(?<![0-9.,])(?:[0-9]{1,3}(?:\\.[0-9]{3})+|[0-9]{4,})(?:,[0-9]{2})?(?![0-9])")
    private val cardEnding = Regex("(?:${START}(?:final|terminad[oa])(?: em| com)?|\\*{2,}|x{2,})[ .:]{0,2}[0-9]{4}(?![0-9])")

    // ── Turkish: a court or enforcement file with a deadline ──

    private val yourFile =
        Regex(
            "${START}(?:(?:dosya|evrak)[a-z]{0,8}niz|e.?tebligat" +
                "|(?:hakkiniz|tarafiniz|adiniz)[a-z]{0,8}[^a-z].{0,60}?(?:dosya|dava|icra|sorusturma|takip|takib|evrak|tebligat)" +
                "|(?:icra|ceza|dava|sorusturma|uzlasma|uzlastirma|arabuluculuk|sulh)[a-z]{0,8} (?:dosya|evrak|takib|takip|islem|surec|asama|safha))",
            RegexOption.DOT_MATCHES_ALL,
        )
    private val lawWord =
        Regex(
            "${START}(?:hukuk|avukat|arabulucu|uzlasma|uzlastirma|icra(?!at)|infaz|sulh|sorusturma|(?:e.?)?tebligat" +
                "|ceza (?:dosya|evrak)|dava|karar oncesi|yasal sure|magdur|h\\. ?b(?![a-z])|hb(?![a-z]))",
        )
    private val deadline =
        Regex(
            "${START}(?:sure[a-z]{0,8}[^a-z].{0,30}?(?:dol|son|bit|gec)|son (?:gun|sure|ihtar|uyari|kez|islem|onay)|magdur" +
                "|islem[a-z]{0,8} (?:alin|asama|gun|bas)|sonuclan|sonucu (?:cik|belli)" +
                "|(?:uzlasma|uzlastirma|sulh|karar|infaz|icra)[a-z]{0,8} (?:asama|safha|surec|gun|buromuz)" +
                "|haciz|hacz|kesinles|acil|ivedi|derhal|hemen|gecikme|aksi (?:halde|takdirde)|baslatil|yakalama|gozalti" +
                "|cezai islem|ceza almam|haklariniz)",
            RegexOption.DOT_MATCHES_ALL,
        )
    private val askToCall =
        Regex(
            "${START}(?:ara(?:yin|yabil|yip|maniz)|irtibat|iletisim|ulas(?:in|abil|maniz)|(?:geri )?donus (?:yap|sagla)" +
                "|muracaat|basvur(?:un|man)|gorus(?:un|mek|me icin)|bilgi (?:almak )?icin)",
        )
    private val fileNumber = Regex("(?<![0-9])(?:19|20)[0-9]{2} ?/ ?[0-9]{1,7}(?![0-9])")
    private val anyLine = Regex("(?<![0-9])$LINE")

    /** [text] with look-alike letters already turned Latin ([SmsTextNormalizer.Result.folded]). */
    fun find(text: String): Match? {
        val plain = SmsTextNormalizer.foldAccents(text).lowercase(Locale.ROOT)
        return when {
            chargesYou(plain) -> Match(namesLine = true)
            threatensCourt(plain) -> Match(namesLine = anyLine.containsMatchIn(plain))
            else -> null
        }
    }

    private fun chargesYou(text: String): Boolean =
        callLine.findAll(text).any { call ->
            val around =
                text.substring(maxOf(0, call.range.first - CHARGE_BEFORE), minOf(text.length, call.range.last + 1 + CHARGE_AFTER))
            val denied = denial.containsMatchIn(around) && charge.containsMatchIn(around)
            val scare =
                cancelOrAsk.containsMatchIn(around) &&
                    purchase.containsMatchIn(around) &&
                    wentThrough.containsMatchIn(around) &&
                    bigSum.containsMatchIn(around.replace(call.value, " "))
            (denied || scare) && !cardEnding.containsMatchIn(around)
        }

    private fun threatensCourt(text: String): Boolean =
        yourFile.containsMatchIn(text) &&
            lawWord.containsMatchIn(text) &&
            deadline.containsMatchIn(text) &&
            (askToCall.containsMatchIn(text) || anyLine.containsMatchIn(text)) &&
            !fileNumber.containsMatchIn(text)
}
