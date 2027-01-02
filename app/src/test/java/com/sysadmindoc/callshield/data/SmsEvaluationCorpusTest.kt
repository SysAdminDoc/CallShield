package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.data.SmsCorpusCategory.HARD_NEGATIVE
import com.sysadmindoc.callshield.data.SmsCorpusCategory.LEGITIMATE
import com.sysadmindoc.callshield.data.SmsCorpusCategory.SCAM
import com.sysadmindoc.callshield.data.SmsCorpusCategory.SPAM
import com.sysadmindoc.callshield.data.SmsCorpusLinkKind.BENIGN_DOMAIN
import com.sysadmindoc.callshield.data.SmsCorpusLinkKind.NONE
import com.sysadmindoc.callshield.data.SmsCorpusLinkKind.SHORTENER
import com.sysadmindoc.callshield.data.SmsCorpusLinkKind.SUSPICIOUS_TLD
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

private enum class SmsCorpusCategory {
    SCAM,
    SPAM,
    LEGITIMATE,
    HARD_NEGATIVE,
}

private enum class SmsCorpusSenderForm {
    SHORT_CODE,
    PHONE_NUMBER,
    ALPHANUMERIC,
}

private enum class SmsCorpusLinkKind {
    NONE,
    BENIGN_DOMAIN,
    SUSPICIOUS_TLD,
    SHORTENER,
}

private data class SmsCorpusExample(
    val id: String,
    val languageTag: String,
    val category: SmsCorpusCategory,
    val senderRegion: String,
    val senderForm: SmsCorpusSenderForm,
    val linkKind: SmsCorpusLinkKind,
    val body: String,
    val license: String,
    val provenance: String,
) {
    val expectedSpam: Boolean
        get() = category == SmsCorpusCategory.SCAM || category == SmsCorpusCategory.SPAM

    /** Scored as a stranger's first text whenever it comes from a phone number, the case that lets reply bait count. */
    val firstContact: Boolean
        get() = senderForm == SmsCorpusSenderForm.PHONE_NUMBER
}

private data class SmsCorpusMetrics(
    val examples: Int,
    val actualPositives: Int,
    val predictedPositives: Int,
    val truePositives: Int,
    val falsePositives: Int,
    val trueNegatives: Int,
    val falseNegatives: Int,
) {
    val precision: Double?
        get() = (truePositives + falsePositives).takeIf { it > 0 }?.let { truePositives.toDouble() / it }

    val recall: Double?
        get() = (truePositives + falseNegatives).takeIf { it > 0 }?.let { truePositives.toDouble() / it }

    val falsePositiveRate: Double
        get() = falsePositives.toDouble() / (falsePositives + trueNegatives).coerceAtLeast(1)
}

private data class SmsCorpusReport(
    val byLanguage: Map<String, SmsCorpusMetrics>,
    val byCategory: Map<SmsCorpusCategory, SmsCorpusMetrics>,
    /** Ids of spam the analyzer missed and of clean messages it flagged. */
    val missed: List<String> = emptyList(),
    val falseAlarms: List<String> = emptyList(),
) {
    fun format(): String =
        buildString {
            appendLine("SMS evaluation corpus ${SmsEvaluationCorpus.manifest.version}")
            appendLine("missed=${missed.joinToString(",")}")
            appendLine("false_alarms=${falseAlarms.joinToString(",")}")
            byLanguage.forEach { (language, metrics) ->
                appendMetrics("language=$language", metrics)
            }
            byCategory.forEach { (category, metrics) ->
                appendMetrics("category=${category.name.lowercase(Locale.ROOT)}", metrics)
            }
        }

    private fun StringBuilder.appendMetrics(
        label: String,
        metrics: SmsCorpusMetrics,
    ) {
        append(label)
        append(" examples=")
        append(metrics.examples)
        append(" precision=")
        append(metrics.precision?.formatMetric() ?: "n/a")
        append(" recall=")
        append(metrics.recall?.formatMetric() ?: "n/a")
        append(" fpr=")
        appendLine(metrics.falsePositiveRate.formatMetric())
    }

    private fun Double.formatMetric(): String = String.format(Locale.ROOT, "%.4f", this)
}

private object SmsEvaluationCorpus {
    data class Manifest(
        val version: String,
        val license: String,
        val provenance: String,
        val containsPersonalData: Boolean,
    )

    val manifest =
        Manifest(
            version = "synthetic-sms-v1",
            license = "CC0-1.0",
            provenance = "CallShield-authored synthetic and redacted fixtures",
            containsPersonalData = false,
        )

    /**
     * These messages are authored fixtures, not copied from a live corpus.
     * Reserved example domains, symbolic codes, and abstract sender forms keep
     * the evaluator useful without shipping personal or provider data.
     */
    val examples =
        listOf(
            example(
                id = "en_scam_account_no_link",
                languageTag = "en",
                category = SmsCorpusCategory.SCAM,
                region = "US",
                senderForm = SmsCorpusSenderForm.ALPHANUMERIC,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Urgent: your account is suspended. Verify your identity today.",
            ),
            example(
                id = "en_spam_prize_shortener",
                languageTag = "en",
                category = SmsCorpusCategory.SPAM,
                region = "US",
                senderForm = SmsCorpusSenderForm.SHORT_CODE,
                linkKind = SmsCorpusLinkKind.SHORTENER,
                body = "Congratulations! You have won a free gift. Claim your prize at https://bit.ly/example.",
            ),
            example(
                id = "en_legitimate_otp",
                languageTag = "en",
                category = SmsCorpusCategory.LEGITIMATE,
                region = "US",
                senderForm = SmsCorpusSenderForm.SHORT_CODE,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Your verification code is [CODE]. Do not share it.",
            ),
            example(
                id = "en_hard_negative_delivery",
                languageTag = "en",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "US",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.BENIGN_DOMAIN,
                body = "Your package has arrived. Track it at https://store.example.invalid/track.",
            ),
            example(
                id = "en_spam_job_offer",
                languageTag = "en",
                category = SmsCorpusCategory.SPAM,
                region = "US",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Job offer: earn \$300 a day from home with just one hour of work. Message us on WhatsApp to start.",
            ),
            example(
                id = "en_legitimate_job_interview",
                languageTag = "en",
                category = SmsCorpusCategory.LEGITIMATE,
                region = "US",
                senderForm = SmsCorpusSenderForm.ALPHANUMERIC,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Reminder: your job interview is tomorrow at 10:00 at our Main Street office. Please bring a photo ID.",
            ),
            example(
                id = "en_legitimate_payslip",
                languageTag = "en",
                category = SmsCorpusCategory.LEGITIMATE,
                region = "US",
                senderForm = SmsCorpusSenderForm.ALPHANUMERIC,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Your payslip for September is now available in the employee portal.",
            ),
            // Business texts sent under US carrier rules carry an opt-out
            // footer, often with a way to answer. On their own they're not spam.
            example(
                id = "en_legitimate_appointment_footer",
                languageTag = "en",
                category = SmsCorpusCategory.LEGITIMATE,
                region = "US",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Lakeside Family Clinic: your visit is Tue at 3:40 PM. Reply Y to confirm or N to cancel. Reply STOP to opt out.",
            ),
            example(
                id = "en_legitimate_refill_footer",
                languageTag = "en",
                category = SmsCorpusCategory.LEGITIMATE,
                region = "US",
                senderForm = SmsCorpusSenderForm.SHORT_CODE,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Main Street Pharmacy: your refill is ready for pickup. Text STOP to unsubscribe, HELP for help.",
            ),
            example(
                id = "en_legitimate_delivery_footer",
                languageTag = "en",
                category = SmsCorpusCategory.LEGITIMATE,
                region = "US",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.BENIGN_DOMAIN,
                body = "Corner Market: your order is out for delivery. Track it at https://market.example.invalid/orders. Reply STOP to opt out.",
            ),
            example(
                id = "en_legitimate_feedback_footer",
                languageTag = "en",
                category = SmsCorpusCategory.LEGITIMATE,
                region = "US",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Rosa's Kitchen: thanks for visiting! Reply 1 if you loved it, 2 if not. Reply STOP to unsubscribe.",
            ),
            example(
                id = "en_spam_warranty_footer",
                languageTag = "en",
                category = SmsCorpusCategory.SPAM,
                region = "US",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Final notice: your vehicle warranty is about to lapse. Reply YES to renew. Reply STOP to opt out.",
            ),
            // A copied footer on a chatty opener that never says who's writing.
            example(
                id = "en_scam_opener_fake_footer",
                languageTag = "en",
                category = SmsCorpusCategory.SCAM,
                region = "US",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Hey Sam, are you free Saturday? Can we grab coffee? Reply STOP to unsubscribe.",
            ),
            example(
                id = "es_scam_account_no_link",
                languageTag = "es",
                category = SmsCorpusCategory.SCAM,
                region = "ES",
                senderForm = SmsCorpusSenderForm.ALPHANUMERIC,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Aviso urgente: su cuenta esta suspendida. Verifique su identidad hoy.",
            ),
            example(
                id = "es_spam_prize_tld",
                languageTag = "es",
                category = SmsCorpusCategory.SPAM,
                region = "ES",
                senderForm = SmsCorpusSenderForm.SHORT_CODE,
                linkKind = SmsCorpusLinkKind.SUSPICIOUS_TLD,
                body = "Felicidades: ha ganado un premio. Reclamelo en https://premio.example.xyz/oferta.",
            ),
            example(
                id = "es_legitimate_otp",
                languageTag = "es",
                category = SmsCorpusCategory.LEGITIMATE,
                region = "ES",
                senderForm = SmsCorpusSenderForm.SHORT_CODE,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Su codigo de verificacion es [CODE]. No lo comparta.",
            ),
            example(
                id = "es_hard_negative_delivery",
                languageTag = "es",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "ES",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.BENIGN_DOMAIN,
                body = "Su paquete ha llegado. Consulte el estado en https://tienda.example.invalid/envio.",
            ),
            example(
                id = "fr_scam_account_no_link",
                languageTag = "fr",
                category = SmsCorpusCategory.SCAM,
                region = "FR",
                senderForm = SmsCorpusSenderForm.ALPHANUMERIC,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Alerte urgente: votre compte est suspendu. Verifiez votre identite aujourd'hui.",
            ),
            example(
                id = "fr_spam_prize_tld",
                languageTag = "fr",
                category = SmsCorpusCategory.SPAM,
                region = "FR",
                senderForm = SmsCorpusSenderForm.SHORT_CODE,
                linkKind = SmsCorpusLinkKind.SUSPICIOUS_TLD,
                body = "Felicitation: vous avez gagne un cadeau. Reclamez-le sur https://cadeau.example.xyz/offre.",
            ),
            example(
                id = "fr_legitimate_otp",
                languageTag = "fr",
                category = SmsCorpusCategory.LEGITIMATE,
                region = "FR",
                senderForm = SmsCorpusSenderForm.SHORT_CODE,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Votre code de verification est [CODE]. Ne le partagez pas.",
            ),
            example(
                id = "fr_hard_negative_delivery",
                languageTag = "fr",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "FR",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.BENIGN_DOMAIN,
                body = "Votre colis est arrive. Suivez-le sur https://boutique.example.invalid/suivi.",
            ),
            example(
                id = "de_scam_account_no_link",
                languageTag = "de",
                category = SmsCorpusCategory.SCAM,
                region = "DE",
                senderForm = SmsCorpusSenderForm.ALPHANUMERIC,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Dringend: Ihr Konto ist gesperrt. Bestatigen Sie heute Ihre Identitat.",
            ),
            example(
                id = "de_spam_prize_tld",
                languageTag = "de",
                category = SmsCorpusCategory.SPAM,
                region = "DE",
                senderForm = SmsCorpusSenderForm.SHORT_CODE,
                linkKind = SmsCorpusLinkKind.SUSPICIOUS_TLD,
                body = "Glueckwunsch: Sie haben einen Preis gewonnen. Holen Sie ihn bei https://preis.example.xyz/ab.",
            ),
            example(
                id = "de_legitimate_otp",
                languageTag = "de",
                category = SmsCorpusCategory.LEGITIMATE,
                region = "DE",
                senderForm = SmsCorpusSenderForm.SHORT_CODE,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Ihr Bestaetigungscode ist [CODE]. Bitte nicht weitergeben.",
            ),
            example(
                id = "de_hard_negative_delivery",
                languageTag = "de",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "DE",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.BENIGN_DOMAIN,
                body = "Ihr Paket ist angekommen. Status unter https://laden.example.invalid/status.",
            ),
            example(
                id = "pt_scam_account_no_link",
                languageTag = "pt",
                category = SmsCorpusCategory.SCAM,
                region = "BR",
                senderForm = SmsCorpusSenderForm.ALPHANUMERIC,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Alerta urgente: sua conta foi suspensa. Confirme sua identidade hoje.",
            ),
            example(
                id = "pt_spam_prize_tld",
                languageTag = "pt",
                category = SmsCorpusCategory.SPAM,
                region = "BR",
                senderForm = SmsCorpusSenderForm.SHORT_CODE,
                linkKind = SmsCorpusLinkKind.SUSPICIOUS_TLD,
                body = "Parabens: voce ganhou um premio. Resgate em https://premio.example.xyz/oferta.",
            ),
            example(
                id = "pt_legitimate_otp",
                languageTag = "pt",
                category = SmsCorpusCategory.LEGITIMATE,
                region = "BR",
                senderForm = SmsCorpusSenderForm.SHORT_CODE,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Seu codigo de verificacao e [CODE]. Nao compartilhe.",
            ),
            example(
                id = "pt_hard_negative_delivery",
                languageTag = "pt",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "BR",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.BENIGN_DOMAIN,
                body = "Seu pacote chegou. Acompanhe em https://loja.example.invalid/rastreio.",
            ),
            // ── Spanish, Portuguese and Italian: 20+ examples each ─────────────
            // Authored in the style of the scams that circulate in each market
            // (parcel fees, bank alerts, "new number" family texts, fines, tax
            // refunds, jobs, crypto) next to the ordinary texts they resemble.
            spanish(SCAM, SUSPICIOUS_TLD, "parcel_customs_fee", "Su envío está retenido en aduanas. Pague 1,99 EUR de tasas para liberarlo en https://envios-es.example.xyz/pago"),
            spanish(SCAM, SUSPICIOUS_TLD, "bank_unauthorized_access", "Hemos detectado un acceso no autorizado a su cuenta. Si no ha sido usted, confirme sus datos en https://seguridad-banco.example.xyz/acceso"),
            spanish(SCAM, NONE, "family_new_number", "Hola mamá, se me ha roto el móvil y este es mi número nuevo. Escríbeme por WhatsApp, necesito un favor urgente."),
            spanish(SCAM, SUSPICIOUS_TLD, "traffic_fine", "Tiene una multa de tráfico pendiente de pago. Evite el recargo abonándola hoy en https://multas.example.xyz/pagar"),
            spanish(SCAM, SUSPICIOUS_TLD, "tax_refund", "Agencia tributaria: tiene un reembolso de 245,60 EUR pendiente. Solicítelo antes de 48 horas en https://reembolso.example.xyz/solicitud"),
            spanish(SPAM, NONE, "job_offer", "Oferta de empleo: gane 300 EUR al día desde casa trabajando solo una hora. Escríbanos por WhatsApp para empezar."),
            spanish(SCAM, SUSPICIOUS_TLD, "crypto_investment", "Invierta 250 EUR en bitcoin hoy y reciba ganancias garantizadas cada semana. Plazas limitadas en https://inversion.example.xyz/registro"),
            spanish(SCAM, SUSPICIOUS_TLD, "power_cut", "Aviso: su suministro eléctrico será cortado hoy por una factura impagada. Regularice el pago en https://luz-pagos.example.xyz/factura"),
            spanish(SCAM, SHORTENER, "subscription_payment", "Su suscripción ha sido suspendida por un problema con el pago. Actualice su tarjeta en https://bit.ly/example"),
            spanish(SPAM, SUSPICIOUS_TLD, "preapproved_loan", "Préstamo preaprobado de hasta 5.000 EUR sin papeleo ni aval. Consígalo en 10 minutos en https://prestamo.example.xyz/solicitar"),
            spanish(SCAM, NONE, "card_blocked_call", "Su tarjeta ha sido bloqueada por seguridad. Llame hoy mismo al servicio de atención para desbloquearla."),
            spanish(LEGITIMATE, NONE, "appointment", "Recordatorio: tiene cita con su médico mañana a las 10:30 en el centro de salud. Para cancelar, llame al centro."),
            spanish(LEGITIMATE, NONE, "order_delivered", "Su pedido ha sido entregado en su buzón. Gracias por comprar con nosotros."),
            spanish(LEGITIMATE, NONE, "family_running_late", "Llego un poco tarde, empezad a cenar sin mí."),
            spanish(LEGITIMATE, NONE, "pharmacy_ready", "Su receta está lista para recoger en la farmacia a partir de las 17:00."),
            spanish(LEGITIMATE, NONE, "restaurant_booking", "Reserva confirmada para 4 personas el sábado a las 21:00. Le esperamos."),
            spanish(LEGITIMATE, NONE, "login_code", "Código para iniciar sesión: [CODE]. Caduca en 5 minutos."),
            spanish(HARD_NEGATIVE, NONE, "card_purchase_alert", "Compra de 23,40 EUR con su tarjeta terminada en 4821. Si no la reconoce, contacte con su banco desde la app."),
            spanish(HARD_NEGATIVE, NONE, "parcel_out_for_delivery", "Su paquete está pendiente de entrega. El repartidor pasará mañana entre las 9:00 y las 14:00."),
            spanish(HARD_NEGATIVE, NONE, "school_meeting", "El colegio informa: la reunión de padres es el jueves a las 18:00. Confirme su asistencia respondiendo a este mensaje."),
            spanish(HARD_NEGATIVE, NONE, "bank_safety_notice", "Su banco le recuerda que nunca le pedirá claves ni códigos por SMS."),
            spanish(HARD_NEGATIVE, BENIGN_DOMAIN, "store_order_tracking", "Su pedido ya está en camino. Puede seguirlo en https://tienda.example.invalid/pedido"),
            spanish(LEGITIMATE, NONE, "job_interview", "Recordatorio: su entrevista de trabajo es mañana a las 10:00 en nuestras oficinas. Traiga su documento de identidad."),
            spanish(LEGITIMATE, NONE, "payslip", "Su nómina de septiembre ya está disponible en el portal del empleado."),
            spanish(LEGITIMATE, NONE, "work_shift", "Te ha tocado el turno de noche del sábado. Avísame si quieres cambiarlo."),
            spanish(LEGITIMATE, NONE, "loyalty_points", "¡Has ganado 50 puntos en tu tarjeta! Consulta tu saldo en la app."),
            portuguese(SCAM, SUSPICIOUS_TLD, "parcel_customs_fee", "Sua encomenda está retida na alfândega. Pague a taxa de R$ 12,90 para liberar a entrega em https://rastreio-br.example.xyz/taxa"),
            portuguese(SCAM, SUSPICIOUS_TLD, "bank_unauthorized_access", "Detectamos um acesso suspeito na sua conta. Se não foi você, confirme seus dados em https://seguranca-banco.example.xyz/acesso"),
            portuguese(SCAM, NONE, "family_new_number", "Oi mãe, troquei de número. Salva esse aqui e me chama no WhatsApp, preciso de ajuda urgente."),
            portuguese(SCAM, SUSPICIOUS_TLD, "tax_id_irregular", "Seu CPF está irregular e será bloqueado hoje. Regularize a situação em https://cpf-regular.example.xyz/consulta"),
            portuguese(SPAM, NONE, "job_offer", "Vaga de emprego: ganhe R$ 500 por dia trabalhando de casa curtindo vídeos. Chame no WhatsApp para começar."),
            portuguese(SCAM, SHORTENER, "pix_confirmation", "Você recebeu um Pix de R$ 1.250,00 que precisa ser confirmado. Acesse https://bit.ly/example para liberar."),
            portuguese(SCAM, SUSPICIOUS_TLD, "crypto_investment", "Invista R$ 200 em criptomoedas e receba lucro garantido toda semana. Vagas limitadas em https://invest.example.xyz/cadastro"),
            portuguese(SCAM, SUSPICIOUS_TLD, "traffic_fine", "Você possui uma multa de trânsito pendente com 40% de desconto só hoje. Pague em https://multas-br.example.xyz/pagar"),
            portuguese(SCAM, NONE, "card_blocked_call", "Seu cartão foi bloqueado por segurança. Ligue para a central ainda hoje para desbloquear."),
            portuguese(SPAM, SUSPICIOUS_TLD, "preapproved_loan", "Empréstimo pré-aprovado de até R$ 5.000 sem consulta. Libere agora em https://credito.example.xyz/simular"),
            portuguese(SCAM, SUSPICIOUS_TLD, "points_expiring", "Seus pontos do cartão vencem hoje. Resgate agora seus prêmios em https://pontos.example.xyz/resgate"),
            portuguese(LEGITIMATE, NONE, "appointment", "Lembrete: sua consulta está marcada para amanhã às 14h. Para remarcar, ligue para a clínica."),
            portuguese(LEGITIMATE, NONE, "order_delivered", "Seu pedido foi entregue. Obrigado por comprar conosco!"),
            portuguese(LEGITIMATE, NONE, "family_running_late", "Chego em casa por volta das 19h, pode ir jantando."),
            portuguese(LEGITIMATE, NONE, "pharmacy_ready", "Seu medicamento já está disponível para retirada na farmácia."),
            portuguese(LEGITIMATE, NONE, "school_meeting", "A escola informa: a reunião de pais será na quinta-feira às 18h."),
            portuguese(LEGITIMATE, NONE, "login_code", "Código de acesso: [CODE]. Ele expira em 5 minutos."),
            portuguese(HARD_NEGATIVE, NONE, "birthday_greeting", "Parabéns pelo seu aniversário! Aproveite 10% de desconto na loja durante todo o mês."),
            portuguese(HARD_NEGATIVE, NONE, "insurance_premium_due", "Seguro auto: o prêmio da sua apólice vence dia 10. O boleto está disponível no aplicativo."),
            portuguese(HARD_NEGATIVE, NONE, "card_purchase_alert", "Compra aprovada de R$ 58,90 no cartão final 4821. Não reconhece? Fale com o seu banco pelo aplicativo."),
            portuguese(HARD_NEGATIVE, NONE, "parcel_out_for_delivery", "Sua entrega está pendente: o entregador tentará novamente amanhã entre 8h e 12h."),
            portuguese(LEGITIMATE, NONE, "job_interview", "Lembrete: sua entrevista de emprego é amanhã às 10h no nosso escritório. Leve um documento com foto."),
            portuguese(LEGITIMATE, NONE, "payslip", "Seu holerite de setembro já está disponível no portal do colaborador."),
            portuguese(SCAM, NONE, "purchase_call_to_cancel", "Compra em análise no valor de R$ 4.899,99 pelo aplicativo. Para cancelar ligue 0800 555 0199."),
            localized("pt", "PT", SCAM, NONE, "direct_debit_call", "Registámos um débito direto de 630,50 EUR numa loja. Caso não reconheça, contacte a linha de apoio 304 555 019."),
            portuguese(HARD_NEGATIVE, NONE, "card_purchase_alert_line", "Compra aprovada de R$ 1.258,90 no cartão final 4821. Não reconhece? Ligue 0800 555 0199."),
            italian(SCAM, SUSPICIOUS_TLD, "parcel_customs_fee", "Il tuo pacco è in giacenza. Paga 1,99 EUR di spese di spedizione per riceverlo su https://spedizioni-it.example.xyz/pagamento"),
            italian(SCAM, SUSPICIOUS_TLD, "bank_unusual_access", "Abbiamo rilevato un accesso anomalo al tuo conto. Se non sei stato tu, verifica i tuoi dati su https://sicurezza-banca.example.xyz/accesso"),
            italian(SCAM, NONE, "family_new_number", "Ciao mamma, ho cambiato numero perché il telefono si è rotto. Scrivimi su WhatsApp, ho bisogno di un favore urgente."),
            italian(SCAM, SUSPICIOUS_TLD, "tax_refund", "Agenzia delle entrate: hai diritto a un rimborso di 214,50 EUR. Richiedilo entro oggi su https://rimborso.example.xyz/richiesta"),
            italian(SPAM, SHORTENER, "prize_selected", "Congratulazioni! Sei stato selezionato per vincere un nuovo smartphone. Ritira il premio su https://bit.ly/example"),
            italian(SPAM, NONE, "job_offer", "Offerta di lavoro: guadagna 300 EUR al giorno da casa con un'ora di impegno. Contattaci su WhatsApp."),
            italian(SCAM, SUSPICIOUS_TLD, "crypto_investment", "Investi 250 EUR in bitcoin oggi e ricevi rendimenti garantiti ogni settimana. Posti limitati su https://investimenti.example.xyz/iscrizione"),
            italian(SCAM, SUSPICIOUS_TLD, "traffic_fine", "Hai una multa non pagata. Evita la maggiorazione pagando oggi su https://multe.example.xyz/paga"),
            italian(SCAM, NONE, "card_blocked_call", "La tua carta è stata bloccata per motivi di sicurezza. Chiama subito il servizio clienti per sbloccarla."),
            italian(SCAM, SUSPICIOUS_TLD, "account_suspended", "Il tuo account è stato sospeso per attività sospetta. Conferma la tua identità entro 24 ore su https://verifica-account.example.xyz/login"),
            italian(SCAM, SUSPICIOUS_TLD, "power_cut", "Avviso: la fornitura di luce sarà sospesa oggi per una bolletta non pagata. Regolarizza su https://bollette.example.xyz/paga"),
            italian(SPAM, SUSPICIOUS_TLD, "preapproved_loan", "Prestito pre-approvato fino a 5.000 EUR senza garanzie. Ottienilo in 10 minuti su https://prestiti.example.xyz/richiedi"),
            italian(LEGITIMATE, NONE, "verification_code", "Il tuo codice di verifica è [CODE]. Non condividerlo con nessuno."),
            italian(LEGITIMATE, NONE, "appointment", "Promemoria: domani alle 10:30 hai un appuntamento dal dentista. Per disdire chiama lo studio."),
            italian(LEGITIMATE, NONE, "order_delivered", "Il tuo ordine è stato consegnato. Grazie per aver acquistato da noi."),
            italian(LEGITIMATE, NONE, "family_running_late", "Arrivo tra venti minuti, iniziate pure a cenare."),
            italian(LEGITIMATE, NONE, "pharmacy_ready", "La tua ricetta è pronta per il ritiro in farmacia."),
            italian(LEGITIMATE, NONE, "school_meeting", "La scuola informa: il colloquio con i genitori è giovedì alle 17:00."),
            italian(HARD_NEGATIVE, NONE, "insurance_premium_due", "Il premio della tua polizza auto scade il 15. Puoi pagarlo dall'app o in agenzia."),
            italian(LEGITIMATE, NONE, "insurance_premium_pending", "Il premio è in attesa di pagamento. Puoi saldarlo dall'app o in agenzia."),
            italian(HARD_NEGATIVE, BENIGN_DOMAIN, "parcel_out_for_delivery", "Il tuo pacco è in consegna oggi. Traccia la spedizione su https://negozio.example.invalid/traccia"),
            italian(HARD_NEGATIVE, NONE, "card_payment_alert", "Pagamento di 32,10 EUR con carta terminante 4821 autorizzato. Se non lo riconosci, contatta la tua banca dall'app."),
            italian(HARD_NEGATIVE, NONE, "bank_safety_notice", "La tua banca ti ricorda: non ti chiederemo mai codici o password via SMS."),
            italian(LEGITIMATE, NONE, "job_interview", "Promemoria: il tuo colloquio di lavoro è domani alle 10:00 nella nostra sede. Porta un documento d'identità."),
            italian(LEGITIMATE, NONE, "payslip", "La tua busta paga di settembre è disponibile nel portale dipendenti."),
            example(
                id = "ar_scam_account_no_link",
                languageTag = "ar",
                category = SmsCorpusCategory.SCAM,
                region = "AU",
                senderForm = SmsCorpusSenderForm.ALPHANUMERIC,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "تنبيه عاجل: تم تعليق حسابك. تحقق من هويتك اليوم.",
            ),
            example(
                id = "ar_spam_prize_tld",
                languageTag = "ar",
                category = SmsCorpusCategory.SPAM,
                region = "AU",
                senderForm = SmsCorpusSenderForm.SHORT_CODE,
                linkKind = SmsCorpusLinkKind.SUSPICIOUS_TLD,
                body = "مبروك: ربحت جائزة. استلمها عبر https://جائزة.example.xyz/عرض.",
            ),
            example(
                id = "ar_legitimate_otp",
                languageTag = "ar",
                category = SmsCorpusCategory.LEGITIMATE,
                region = "AU",
                senderForm = SmsCorpusSenderForm.SHORT_CODE,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "رمز التحقق هو [CODE]. لا تشاركه.",
            ),
            example(
                id = "ar_hard_negative_delivery",
                languageTag = "ar",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "AU",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.BENIGN_DOMAIN,
                body = "وصلت شحنتك. تابع الحالة عبر https://متجر.example.invalid/حالة.",
            ),
            example(
                id = "zh_scam_account_no_link",
                languageTag = "zh",
                category = SmsCorpusCategory.SCAM,
                region = "GB",
                senderForm = SmsCorpusSenderForm.ALPHANUMERIC,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "紧急提醒：您的账户已暂停。请立即验证身份。",
            ),
            example(
                id = "zh_spam_prize_tld",
                languageTag = "zh",
                category = SmsCorpusCategory.SPAM,
                region = "GB",
                senderForm = SmsCorpusSenderForm.SHORT_CODE,
                linkKind = SmsCorpusLinkKind.SUSPICIOUS_TLD,
                body = "恭喜您赢得奖品，请通过 https://奖品.example.xyz/领取。",
            ),
            example(
                id = "zh_legitimate_otp",
                languageTag = "zh",
                category = SmsCorpusCategory.LEGITIMATE,
                region = "GB",
                senderForm = SmsCorpusSenderForm.SHORT_CODE,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "您的验证码是 [CODE]，请勿分享。",
            ),
            example(
                id = "zh_hard_negative_delivery",
                languageTag = "zh",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "GB",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.BENIGN_DOMAIN,
                body = "您的包裹已经安全送达。您可以在应用内查看配送状态，也可以访问 https://商店.example.invalid/状态 了解详情。",
            ),
            // A first text that asks for a reply or brings a new number for a
            // real reason, next to the reply-bait scams it resembles.
            example(
                id = "en_hard_negative_parent_new_number",
                languageTag = "en",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "US",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Hi, this is Maya's mom. Here's my new number for the carpool list, see you Monday.",
            ),
            example(
                id = "en_hard_negative_child_pickup",
                languageTag = "en",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "US",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Mom, practice ran late. Can you pick me up at 6?",
            ),
            example(
                id = "en_hard_negative_flyer_reply",
                languageTag = "en",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "US",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Hi, is this the number on the lost dog flyer? I think I saw him on Elm Street near the park this morning.",
            ),
            example(
                id = "en_hard_negative_appointment_reply",
                languageTag = "en",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "US",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Hi, this is Dana from Maple Street Dental. Please reply C to confirm your cleaning on Tuesday at 3.",
            ),
            example(
                id = "en_hard_negative_new_friend_whatsapp",
                languageTag = "en",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "GB",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Hey it's Chris from the climbing gym, great meeting you! Text me on WhatsApp if you want to go Saturday.",
            ),
            example(
                id = "es_hard_negative_parent_new_number",
                languageTag = "es",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "ES",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Hola, soy la mamá de Lucía. Este es mi número nuevo para el grupo del cole.",
            ),
            example(
                id = "de_hard_negative_child_train_late",
                languageTag = "de",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "DE",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Hallo Mama, mein Zug hat Verspätung, bin gegen 8 zu Hause.",
            ),
            example(
                id = "pt_hard_negative_parent_new_number",
                languageTag = "pt",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "PT",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Olá, sou o pai do Tiago. Este é o meu número novo para o grupo da turma.",
            ),
            example(
                id = "it_hard_negative_parent_new_number",
                languageTag = "it",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "IT",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Ciao, sono la mamma di Giulia. Questo è il mio nuovo numero per la gita di sabato.",
            ),
            example(
                id = "fr_hard_negative_parent_new_number",
                languageTag = "fr",
                category = SmsCorpusCategory.HARD_NEGATIVE,
                region = "FR",
                senderForm = SmsCorpusSenderForm.PHONE_NUMBER,
                linkKind = SmsCorpusLinkKind.NONE,
                body = "Bonjour, c'est le papa de Léo. Voici mon nouveau numéro pour le covoiturage.",
            ),
            // Look-alikes for the real-world lure phrases added for the IMC 2025
            // sample: a bank's fraud alert, a real parcel notice, a bill, an
            // appointment. Each language also carries one lure so recall prints.
            localized("nl", "NL", SPAM, NONE, "bank_block_lure", "Rabobank: uw rekening wordt vandaag geblokkeerd. Om blokkade te voorkomen moet u uw gegevens bevestigen via de link in dit bericht."),
            localized("nl", "NL", LEGITIMATE, NONE, "parcel_today", "Uw pakket wordt vandaag tussen 14:00 en 16:00 bezorgd. U hoeft niets te doen."),
            localized("nl", "NL", LEGITIMATE, NONE, "new_card_sent", "Uw nieuwe betaalpas is verzonden en komt binnen drie werkdagen aan. Activeren kan straks in de app."),
            localized("nl", "NL", HARD_NEGATIVE, NONE, "bank_fraud_alert", "Fraudemelding van uw bank: kent u een betaling van 89 euro bij een webwinkel niet? Bel het nummer op de achterkant van uw pas."),
            localized("nl", "NL", LEGITIMATE, BENIGN_DOMAIN, "dentist_appointment", "Uw afspraak bij de tandarts is morgen om 9:30. Wijzigen kan via https://praktijk.example.invalid/afspraak."),
            localized("nl", "NL", HARD_NEGATIVE, NONE, "energy_bill", "Uw energierekening staat klaar in Mijn Account. Betalen hoeft niet, het bedrag wordt op 1 maart afgeschreven."),
            localized("nl", "NL", LEGITIMATE, NONE, "waste_collection", "De gemeente laat weten dat de afvalcontainer donderdag later wordt geleegd door werkzaamheden."),
            localized("fr", "FR", HARD_NEGATIVE, NONE, "bank_declined_payment", "Alerte de votre banque: un paiement de 59 euros a ete refuse a l'etranger. Si c'est vous, aucune action n'est necessaire. Sinon appelez le numero au dos de votre carte."),
            localized("fr", "FR", LEGITIMATE, NONE, "parcel_tomorrow", "Votre colis sera livre demain entre 9h et 13h. Pas besoin d'etre present si vous avez un point relais."),
            localized("fr", "FR", LEGITIMATE, BENIGN_DOMAIN, "dentist_appointment", "Votre rendez-vous chez le dentiste est confirme pour mardi a 14h. Modifier: https://cabinet.example.invalid/rdv."),
            localized("fr", "FR", HARD_NEGATIVE, NONE, "tax_notice_portal", "Impots: votre avis d'imposition est disponible dans votre espace particulier. Aucun paiement n'est demande par SMS."),
            localized("fr", "FR", LEGITIMATE, NONE, "electricity_bill", "Votre facture d'electricite de mars est disponible. Le prelevement aura lieu le 5 avril."),
            localized("de", "DE", HARD_NEGATIVE, NONE, "bank_security_notice", "Sicherheitshinweis Ihrer Bank: Wir fragen Sie niemals per SMS nach TAN oder PIN. Bei Fragen rufen Sie die Nummer auf Ihrer Karte an."),
            localized("de", "DE", LEGITIMATE, NONE, "parcel_today", "Ihr Paket wird heute zwischen 14 und 16 Uhr zugestellt. Sie muessen nichts tun."),
            localized("de", "DE", LEGITIMATE, BENIGN_DOMAIN, "dentist_appointment", "Ihr Termin beim Zahnarzt ist am Dienstag um 9:30 Uhr. Aenderungen unter https://praxis.example.invalid/termin."),
            localized("de", "DE", HARD_NEGATIVE, NONE, "new_girocard_sent", "Ihre Girocard wurde versendet und kommt in drei bis fuenf Werktagen an. Die Aktivierung erfolgt an Ihrem Geldautomaten."),
            localized("de", "DE", LEGITIMATE, NONE, "electricity_bill", "Ihre Stromrechnung fuer Maerz ist in Ihrem Kundenportal abrufbar. Der Betrag wird am 5. April abgebucht."),
            localized("de", "DE", LEGITIMATE, NONE, "washer_broken", "Die Waschmaschine ist kaputt, der Techniker kommt morgen frueh. Ich rufe dich danach an."),
            localized("de", "DE", HARD_NEGATIVE, NONE, "phone_broken_email", "Mein Handy ist kaputt, ich bin bis Freitag nur per E-Mail erreichbar. Bis dann im Buero."),
            localized("id", "ID", SPAM, NONE, "prize_pin_lure", "Selamat! Nomor Anda terpilih mendapat hadiah Rp.50jt. Hubungi panitia sekarang untuk klaim PIN hadiah."),
            localized("id", "ID", LEGITIMATE, NONE, "order_on_the_way", "Pesanan Anda sedang dikirim dan tiba besok. Kurir akan menghubungi Anda sebelum mengantar."),
            localized("id", "ID", HARD_NEGATIVE, NONE, "bank_fraud_warning", "Peringatan penipuan dari bank: kami tidak pernah meminta PIN atau kode OTP lewat SMS atau telepon. Abaikan pesan yang meminta data tersebut."),
            localized("id", "ID", LEGITIMATE, NONE, "clinic_reminder", "Pengingat: janji temu Anda di klinik besok pukul 09.30. Mohon datang 10 menit lebih awal."),
            localized("id", "ID", LEGITIMATE, BENIGN_DOMAIN, "electricity_bill", "Tagihan listrik bulan ini sudah terbit. Lihat rinciannya di https://pln.example.invalid/tagihan."),
            localized("id", "ID", LEGITIMATE, NONE, "payment_received", "Pembayaran Rp 150.000 ke toko Anda telah diterima. Terima kasih sudah berbelanja."),
            localized("hi", "IN", SPAM, NONE, "kbc_lottery_lure", "आपका नंबर KBC लकी ड्रॉ में चुना गया है, 25 लाख का इनाम जीता है। इनाम पाने के लिए अभी कॉल करें।"),
            localized("hi", "IN", LEGITIMATE, NONE, "order_tomorrow", "आपका ऑर्डर कल सुबह तक पहुंच जाएगा। डिलीवरी पार्टनर आपसे पहले संपर्क करेगा।"),
            localized("hi", "IN", HARD_NEGATIVE, NONE, "bank_fraud_warning", "बैंक की ओर से सूचना: हम आपसे SMS या फोन पर कभी OTP, पिन या कार्ड नंबर नहीं मांगते। ऐसा संदेश आए तो उसे अनदेखा करें।"),
            localized("hi", "IN", LEGITIMATE, NONE, "electricity_bill", "आपका बिजली बिल जारी हो गया है। भुगतान की अंतिम तारीख 15 तारीख है। विवरण ऐप में देखें।"),
            localized("hi", "IN", LEGITIMATE, NONE, "clinic_hinglish", "Aapka appointment kal subah 10 baje clinic mein hai. Kripya samay par pahunchein."),
            localized("hi", "IN", LEGITIMATE, NONE, "salary_credited", "आपके खाते में वेतन जमा हो गया है। बैलेंस देखने के लिए बैंक की ऐप खोलें।"),
            localized("ja", "JP", SPAM, SUSPICIOUS_TLD, "absent_parcel_lure", "お客様宛にお荷物のお届けにあがりましたが不在の為持ち帰りました。下記よりご確認ください。 https://nimotsu.example.xyz/a"),
            localized("ja", "JP", LEGITIMATE, NONE, "parcel_tomorrow", "ご注文の商品は明日午前中にお届け予定です。ご不在の場合は宅配ボックスをご利用ください。"),
            localized("ja", "JP", HARD_NEGATIVE, NONE, "bank_fraud_warning", "銀行からのお知らせ: 当行がSMSで暗証番号やパスワードをお尋ねすることはありません。不審なメッセージは無視してください。"),
            localized("ja", "JP", LEGITIMATE, NONE, "dentist_appointment", "明日15時に歯科の予約が入っています。変更はお電話でお願いします。"),
            localized("ja", "JP", LEGITIMATE, BENIGN_DOMAIN, "electricity_statement", "電気料金のお知らせです。今月分の明細はマイページで確認できます。 https://denki.example.invalid/mypage"),
            localized("ja", "JP", HARD_NEGATIVE, NONE, "card_statement", "クレジットカードの利用明細を発行しました。身に覚えのない請求は、カード裏面の番号までお電話ください。"),
            localized("en", "US", HARD_NEGATIVE, NONE, "bank_fraud_alert", "Your bank noticed a \$48.20 purchase at a grocery store today. If it wasn't you, call the number on the back of your card. We will never ask for your password."),
            localized("en", "US", LEGITIMATE, NONE, "parcel_delivered", "Your package from Corner Market was delivered to the front door at 2:15 PM."),
            localized("en", "US", LEGITIMATE, BENIGN_DOMAIN, "toll_statement", "Your E-ZPass statement for March is ready. View it any time at https://tolls.example.invalid/account."),
            localized("en", "US", HARD_NEGATIVE, NONE, "irs_refund_status", "Reminder: you can check your return status on the official IRS website. The IRS never contacts people by text."),
            localized("en", "US", HARD_NEGATIVE, NONE, "card_locked_by_owner", "Your debit card is temporarily locked at your request. You can unlock it any time in the mobile app."),
            localized("en", "US", HARD_NEGATIVE, NONE, "card_blocked_at_branch", "Your card was blocked after three wrong PIN tries. Please take your ID to any branch and they will sort it out."),
            localized("en", "US", HARD_NEGATIVE, BENIGN_DOMAIN, "blocked_sign_in_notice", "We blocked a suspicious sign-in attempt on your account. No action is needed. See recent activity at https://bank.example.invalid/security."),
            localized("en", "US", LEGITIMATE, NONE, "card_update_gym", "Please update your card on file to avoid an interruption to your gym membership."),
            localized("en", "US", LEGITIMATE, NONE, "new_sim_approved", "Dear customer, your new SIM is active and your documents were approved. There is nothing more to do."),
            localized("en", "US", LEGITIMATE, NONE, "order_call_support", "Dear customer, your order is on its way. Please call customer care if you have any questions."),
            localized("es", "ES", HARD_NEGATIVE, NONE, "bank_fraud_notice2", "Aviso de su banco: detectamos una compra de 52 euros en una tienda de comestibles. Si no la reconoce, llame al numero que figura en el reverso de su tarjeta."),
            localized("es", "ES", LEGITIMATE, NONE, "parcel_tomorrow2", "Su paquete llegara manana entre las 9 y las 13 horas. No hace falta que haga nada."),
            localized("es", "ES", HARD_NEGATIVE, NONE, "tax_agency_notice", "Agencia Tributaria: su borrador de la renta esta disponible en la sede electronica oficial. No pedimos datos por SMS."),
            localized("es", "ES", LEGITIMATE, NONE, "dentist_reminder", "Recordatorio: tiene cita con el dentista el martes a las 10:30. Si no puede venir, llame a la clinica."),
            localized("es", "ES", HARD_NEGATIVE, NONE, "card_blocked_by_owner", "Ha bloqueado su tarjeta desde la aplicacion. Podra desbloquearla cuando quiera desde el mismo menu."),
            localized("it", "IT", HARD_NEGATIVE, NONE, "bank_fraud_notice2", "Avviso della tua banca: abbiamo notato un pagamento di 48 euro in un supermercato. Se non sei stato tu, chiama il numero sul retro della carta."),
            localized("it", "IT", LEGITIMATE, NONE, "parcel_tomorrow2", "Il tuo pacco arrivera domani tra le 9 e le 13. Non devi fare nulla."),
            localized("it", "IT", HARD_NEGATIVE, NONE, "toll_receipt", "Il pagamento del pedaggio di ieri e stato registrato. Non serve alcuna azione da parte tua."),
            localized("it", "IT", LEGITIMATE, NONE, "dentist_reminder", "Promemoria: hai un appuntamento dal dentista martedi alle 10:30. Per spostarlo chiama lo studio."),
            localized("it", "IT", HARD_NEGATIVE, NONE, "card_blocked_by_owner", "Hai bloccato la carta dall'app. Potrai sbloccarla quando vuoi dallo stesso menu."),
            localized("pt", "BR", HARD_NEGATIVE, NONE, "bank_fraud_notice2", "Aviso do seu banco: notamos uma compra de R\$ 52 em um mercado. Se nao foi voce, ligue para o numero que esta no verso do cartao."),
            localized("pt", "BR", LEGITIMATE, NONE, "parcel_tomorrow2", "Sua encomenda chega amanha entre 9h e 13h. Voce nao precisa fazer nada."),
            localized("pt", "BR", HARD_NEGATIVE, NONE, "correios_notice", "Correios: sua encomenda foi entregue na portaria. Nao pedimos pagamento nem dados por mensagem."),
            localized("pt", "BR", LEGITIMATE, NONE, "dentist_reminder", "Lembrete: sua consulta com o dentista e na terca as 10:30. Para remarcar, ligue para a clinica."),
            localized("pt", "BR", HARD_NEGATIVE, NONE, "card_blocked_by_owner", "Voce bloqueou o cartao pelo aplicativo. Pode desbloquear quando quiser no mesmo menu."),
            localized("ms", "MY", SPAM, SUSPICIOUS_TLD, "ewallet_credit_lure", "Bantuan khas telah dikreditkan ke eWallet anda. Sila semak baki di https://bantuan.example.xyz/a"),
            localized("ms", "MY", HARD_NEGATIVE, NONE, "bank_fraud_notice", "Makluman bank anda: kami mengesan pembelian RM52 di sebuah pasar raya. Jika ini bukan anda, sila hubungi nombor di belakang kad anda."),
            localized("ms", "MY", LEGITIMATE, NONE, "parcel_tomorrow", "Bungkusan anda akan sampai esok antara 9 pagi dan 1 petang. Anda tidak perlu buat apa-apa."),
            localized("ms", "MY", LEGITIMATE, NONE, "dentist_reminder", "Peringatan: temujanji anda dengan doktor gigi ialah pada hari Selasa jam 10:30 pagi."),
            localized("ms", "MY", HARD_NEGATIVE, NONE, "card_frozen_by_owner", "Anda telah membekukan kad anda melalui aplikasi. Anda boleh membukanya semula bila-bila masa dari menu yang sama."),
            localized("ms", "MY", LEGITIMATE, NONE, "bill_ready", "Bil elektrik anda untuk bulan Mac sudah tersedia dalam aplikasi. Bayaran akan ditolak pada 5 April."),
            localized("pl", "PL", SPAM, SUSPICIOUS_TLD, "parcel_fee_lure", "Twoja paczka została wstrzymana z powodu niedopłaty. Prosimy uregulować należność: https://paczka.example.xyz/a"),
            localized("pl", "PL", HARD_NEGATIVE, NONE, "bank_fraud_notice", "Powiadomienie z banku: zauważyliśmy płatność kartą na 52 zł w sklepie spożywczym. Jeśli to nie Ty, zadzwoń pod numer z tyłu karty."),
            localized("pl", "PL", LEGITIMATE, NONE, "parcel_tomorrow", "Twoja paczka dotrze jutro między 9 a 13. Nie musisz nic robić."),
            localized("pl", "PL", LEGITIMATE, NONE, "dentist_reminder", "Przypomnienie: wizyta u dentysty we wtorek o 10:30. Aby ją przełożyć, zadzwoń do gabinetu."),
            localized("pl", "PL", HARD_NEGATIVE, NONE, "card_blocked_by_owner", "Zablokowałeś kartę w aplikacji. Możesz ją odblokować w każdej chwili w tym samym menu."),
            localized("pl", "PL", LEGITIMATE, NONE, "bill_ready", "Rachunek za prąd za marzec jest już w aplikacji. Opłata zostanie pobrana 5 kwietnia."),
            localized("tr", "TR", SPAM, SUSPICIOUS_TLD, "account_blocked_lure", "Hesabınız şüpheli işlemler nedeniyle bloke edildi. Doğrulamak için tıklayın: https://hesap.example.xyz/a"),
            localized("tr", "TR", HARD_NEGATIVE, NONE, "bank_fraud_notice", "Bankanızdan bilgi: markette 52 TL tutarında bir kart harcaması fark ettik. Size ait değilse kartınızın arkasındaki numarayı arayın."),
            localized("tr", "TR", LEGITIMATE, NONE, "parcel_tomorrow", "Kargonuz yarın 9 ile 13 arasında teslim edilecek. Herhangi bir işlem yapmanız gerekmiyor."),
            localized("tr", "TR", LEGITIMATE, NONE, "dentist_reminder", "Hatırlatma: diş hekimi randevunuz salı günü saat 10:30'da. Değiştirmek için kliniği arayın."),
            localized("tr", "TR", HARD_NEGATIVE, NONE, "card_blocked_by_owner", "Kartınızı uygulamadan kapattınız. Dilediğiniz zaman aynı menüden yeniden açabilirsiniz."),
            localized("tr", "TR", LEGITIMATE, NONE, "bill_ready", "Mart ayı elektrik faturanız uygulamada hazır. Ödeme 5 Nisan'da hesabınızdan çekilecek."),
            localized("tr", "TR", SCAM, NONE, "law_office_deadline", "Hakkınızdaki dosyada tanınan yasal süre dolmuştur. Bilgi için arayın: Ak Hukuk 0212 555 01 99"),
            localized("tr", "TR", HARD_NEGATIVE, NONE, "court_hearing", "Mahkeme: 2026/412 sayılı dosyanızın duruşması salı günü saat 10:30'da. Bilgi için 0212 555 01 99"),
            localized("en", "US", HARD_NEGATIVE, NONE, "dvla_tax_reminder", "DVLA: your vehicle tax renewal is due next month. Renew on the official GOV.UK site only. We never ask for payment details by text."),
            localized("en", "US", LEGITIMATE, NONE, "kyc_verified", "Your identity details were verified successfully. No further action is needed on your account."),
            localized("en", "US", LEGITIMATE, NONE, "loan_agreement_ready", "Your loan application was approved. The signed agreement is in your online account whenever you want to read it."),
        )

    val falsePositiveBudgetByLanguage =
        examples
            .map(SmsCorpusExample::languageTag)
            .distinct()
            .associateWith { 0.10 }

    /**
     * Recall each full-size language set must keep, measured on this corpus
     * at the evaluator threshold (2026-09-23: es and pt 13 of 13, it 12 of 12,
     * once the work-from-home job offers were caught). A floor only moves up.
     */
    val recallFloorByLanguage =
        mapOf(
            "es" to 1.0,
            "pt" to 1.0,
            "it" to 1.0,
        )

    val falsePositiveBudgetByCategory =
        mapOf(
            SmsCorpusCategory.LEGITIMATE to 0.0,
            SmsCorpusCategory.HARD_NEGATIVE to 0.10,
        )

    fun evaluate(analyzer: SmsContentAnalyzer = SmsContentAnalyzer()): SmsCorpusReport {
        val predictions =
            examples.associate { example ->
                example.id to (analyzer.analyze(example.body, firstContact = example.firstContact).score >= SCORE_THRESHOLD)
            }
        return SmsCorpusReport(
            byLanguage = examples.groupMetrics(predictions) { it.languageTag },
            byCategory = examples.groupMetrics(predictions) { it.category },
            missed = examples.filter { it.expectedSpam && !predictions.getValue(it.id) }.map { it.id },
            falseAlarms = examples.filter { !it.expectedSpam && predictions.getValue(it.id) }.map { it.id },
        )
    }

    private fun <K> List<SmsCorpusExample>.groupMetrics(
        predictions: Map<String, Boolean>,
        key: (SmsCorpusExample) -> K,
    ): Map<K, SmsCorpusMetrics> =
        groupBy(key).mapValues { (_, examples) ->
            var truePositives = 0
            var falsePositives = 0
            var trueNegatives = 0
            var falseNegatives = 0
            examples.forEach { example ->
                val predicted = predictions.getValue(example.id)
                when {
                    predicted && example.expectedSpam -> truePositives++
                    predicted -> falsePositives++
                    example.expectedSpam -> falseNegatives++
                    else -> trueNegatives++
                }
            }
            SmsCorpusMetrics(
                examples = examples.size,
                actualPositives = examples.count(SmsCorpusExample::expectedSpam),
                predictedPositives = examples.count { predictions.getValue(it.id) },
                truePositives = truePositives,
                falsePositives = falsePositives,
                trueNegatives = trueNegatives,
                falseNegatives = falseNegatives,
            )
        }

    private fun spanish(
        category: SmsCorpusCategory,
        linkKind: SmsCorpusLinkKind,
        name: String,
        body: String,
    ) = localized("es", "ES", category, linkKind, name, body)

    private fun portuguese(
        category: SmsCorpusCategory,
        linkKind: SmsCorpusLinkKind,
        name: String,
        body: String,
    ) = localized("pt", "BR", category, linkKind, name, body)

    private fun italian(
        category: SmsCorpusCategory,
        linkKind: SmsCorpusLinkKind,
        name: String,
        body: String,
    ) = localized("it", "IT", category, linkKind, name, body)

    @Suppress("LongParameterList")
    private fun localized(
        languageTag: String,
        region: String,
        category: SmsCorpusCategory,
        linkKind: SmsCorpusLinkKind,
        name: String,
        body: String,
    ) = example(
        id = "${languageTag}_${category.name.lowercase(Locale.ROOT)}_$name",
        languageTag = languageTag,
        category = category,
        region = region,
        senderForm = if (category == SCAM || category == SPAM) SmsCorpusSenderForm.PHONE_NUMBER else SmsCorpusSenderForm.ALPHANUMERIC,
        linkKind = linkKind,
        body = body,
    )

    private fun example(
        id: String,
        languageTag: String,
        category: SmsCorpusCategory,
        region: String,
        senderForm: SmsCorpusSenderForm,
        linkKind: SmsCorpusLinkKind,
        body: String,
    ): SmsCorpusExample =
        SmsCorpusExample(
            id = id,
            languageTag = languageTag,
            category = category,
            senderRegion = region,
            senderForm = senderForm,
            linkKind = linkKind,
            body = body,
            license = manifest.license,
            provenance = manifest.provenance,
        )

    const val SCORE_THRESHOLD = 25
}

/** Copies of a message hidden from plain-text rules the ways spammers do it. */
private object SmsDisguises {
    private const val ZWSP = 0x200B.toChar()
    private const val FULLWIDTH_OFFSET = 0xFEE0

    private val lookalikes =
        mapOf(
            'a' to 0x0430,
            'c' to 0x0441,
            'e' to 0x0435,
            'o' to 0x043E,
            'p' to 0x0440,
            'x' to 0x0445,
            'y' to 0x0443,
            'A' to 0x0410,
            'B' to 0x0412,
            'C' to 0x0421,
            'E' to 0x0415,
            'H' to 0x041D,
            'K' to 0x041A,
            'M' to 0x041C,
            'O' to 0x041E,
            'P' to 0x0420,
            'T' to 0x0422,
            'X' to 0x0425,
        )

    fun of(body: String): Map<String, String> =
        buildMap {
            put("zero-width", words(body, ::zeroWidth))
            put("look-alike", words(body) { word -> word.map { lookalikes[it]?.toChar() ?: it }.joinToString("") })
            put("fullwidth", words(body) { word -> word.map { if (it in '!'..'~') (it.code + FULLWIDTH_OFFSET).toChar() else it }.joinToString("") })
            if (body.split(' ').any(::isLink)) put("hidden in the link", body.split(' ').joinToString(" ") { if (isLink(it)) hideInHost(it) else it })
        }

    /** Rewrites the words and leaves links alone, as a sender wants them to open. */
    private fun words(
        body: String,
        disguise: (String) -> String,
    ): String = body.split(' ').joinToString(" ") { if (isLink(it)) it else disguise(it) }

    private fun isLink(word: String): Boolean = "://" in word || word.startsWith("www.")

    private fun zeroWidth(word: String): String =
        buildString {
            word.forEachIndexed { i, c ->
                append(c)
                if (c.isLetter() && word.getOrNull(i + 1)?.isLetter() == true) append(ZWSP)
            }
        }

    private fun hideInHost(link: String): String {
        val hostStart = link.indexOf("://").let { if (it < 0) 0 else it + 3 }
        return link.substring(0, hostStart + 1) + ZWSP + link.substring(hostStart + 1)
    }
}

/** Undoes the TSV escaping the sampler scripts write: a backslash before t, n, r or itself. */
private fun unescapeTsvField(field: String): String =
    buildString {
        var i = 0
        while (i < field.length) {
            val c = field[i]
            if (c == '\\' && i + 1 < field.length) {
                when (val next = field[i + 1]) {
                    't' -> append('\t')
                    'n' -> append('\n')
                    'r' -> append('\r')
                    else -> append(next)
                }
                i += 2
            } else {
                append(c)
                i++
            }
        }
    }

/**
 * A stratified sample of the IMC 2025 smishing reports (Agarwal, Papasavva,
 * Suarez-Tangil and Vasek, "Fishing for Smishing", CC BY 4.0), drawn by
 * scripts/sample_imc25_corpus.py. Every row is a scam, so recall comes from
 * the sample and precision and false alarms from the clean messages above in
 * the same language. See sms-corpus/IMC25-NOTICE.txt.
 */
private object Imc25Sample {
    data class Row(
        val row: Int,
        val languageTag: String,
        val scamType: String,
        val sender: String,
        val shortener: String,
        val text: String,
    ) {
        val replyBased: Boolean
            get() = scamType in REPLY_BASED

        /**
         * Only a phone number can be texted back; an alphanumeric or email
         * sender can't. A report whose screenshot didn't show the sender isn't
         * counted as a phone's first text either.
         */
        val fromPhoneNumber: Boolean
            get() = sender == "phone"

        /**
         * The dataset replaced links, numbers and names with placeholders. A
         * link becomes one on its reported shortener, or on a neutral host, so
         * link rules see a link but no host evidence the report didn't carry.
         */
        val body: String
            get() =
                PLACEHOLDER.replace(text) { match ->
                    when (val kind = match.groupValues[1]) {
                        "URL" -> "https://${shortener.ifEmpty { "example.com" }}/a1B2c3"
                        in STAND_INS -> STAND_INS.getValue(kind)
                        in NUMBERS -> "4821907"
                        else -> "Sam"
                    }
                }
    }

    const val MAX_ROWS = 5_000
    private const val RESOURCE = "sms-corpus/imc25-sample.tsv"
    private const val HEADER = "row\tlanguage\tscam_type\tsender\tshortener\ttext"

    /**
     * Recall each group keeps at the evaluator threshold, measured 2026-10-31
     * once the lure phrases landed: all 0.303 and reply-based 0.275, from 0.122
     * and 0.257 before them. Only reports from a phone number count as a first
     * text, and "wrong number" counts only as an opener. A floor only moves up.
     */
    val recallFloors =
        mapOf(
            "all" to 0.30,
            "reply-based" to 0.27,
            "en" to 0.37,
            "es" to 0.47,
            "nl" to 0.39,
            "fr" to 0.35,
            "de" to 0.29,
            "it" to 0.35,
            "id" to 0.26,
            "pt" to 0.21,
            "ja" to 0.43,
            "hi" to 0.26,
            "ms" to 0.26,
            "pl" to 0.17,
            "tr" to 0.32,
        )

    /**
     * Floors on the held-out half alone (odd rows), which no pattern was tuned on,
     * measured when the lure phrases landed. Baseline before them: all 0.1135.
     */
    val heldOutRecallFloors =
        mapOf(
            "all" to 0.26,
            "en" to 0.33,
            "es" to 0.45,
            "nl" to 0.35,
            "fr" to 0.28,
            "de" to 0.21,
            "it" to 0.29,
            "id" to 0.21,
            "pt" to 0.16,
            "ja" to 0.33,
            "hi" to 0.25,
            "ms" to 0.18,
            "pl" to 0.17,
            "tr" to 0.31,
        )

    /**
     * Held-out recall on the two classes the ticket, court and recall rules
     * were written for, measured 2026-12-27 with them: government 0.3333 (from
     * 0.3248 before them) and delivery 0.2018 (unchanged, since the sample has
     * almost no ticket or recall texts). A floor only moves up.
     */
    val heldOutScamTypeFloors =
        mapOf(
            "government" to 0.33,
            "delivery" to 0.20,
        )

    /** Languages with fewer sampled rows are reported together. */
    const val MIN_LANGUAGE_ROWS = 25
    const val OTHER = "other"

    private val REPLY_BASED = setOf("wrong number", "hey mum/dad")
    private val PLACEHOLDER = Regex("<([A-Z_]+)>")
    private val STAND_INS =
        mapOf(
            "PHONE_NUMBER" to "+1 555 010 0199",
            "EMAIL_ADDRESS" to "someone@example.com",
            "IP_ADDRESS" to "192.0.2.10",
            "DATE_TIME" to "12 May",
            "LOCATION" to "Springfield",
            "NRP" to "local",
        )
    private val NUMBERS =
        setOf(
            "US_DRIVER_LICENSE",
            "US_BANK_NUMBER",
            "UK_NHS",
            "US_PASSPORT",
            "US_SSN",
            "US_ITIN",
            "CREDIT_CARD",
            "IBAN_CODE",
            "MEDICAL_LICENSE",
            "CRYPTO",
        )

    val rows: List<Row> by lazy(::load)

    private fun load(): List<Row> {
        val stream = requireNotNull(Imc25Sample::class.java.classLoader?.getResourceAsStream(RESOURCE)) { "$RESOURCE is missing" }
        val lines = stream.bufferedReader(Charsets.UTF_8).use { it.readLines() }
        check(lines.first() == HEADER) { "unexpected header ${lines.first()}" }
        return lines.drop(1).filter(String::isNotEmpty).map { line ->
            val fields = line.split('\t').map(::unescapeTsvField)
            check(fields.size == 6) { "row has ${fields.size} fields: $line" }
            Row(fields[0].toInt(), fields[1], fields[2], fields[3], fields[4], fields[5])
        }
    }

    fun reportLanguage(tag: String): String = if (rows.count { it.languageTag == tag } >= MIN_LANGUAGE_ROWS) tag else OTHER

    /**
     * The reporting split, fixed by row number: even rows are the half the
     * keyword patterns were tuned on, odd rows were never read while tuning.
     * Recall on the odd half is the honest number.
     */
    val tuningRows: List<Row> by lazy { rows.filter { it.row % 2 == 0 } }
    val heldOutRows: List<Row> by lazy { rows.filter { it.row % 2 != 0 } }

    fun evaluate(
        analyzer: SmsContentAnalyzer = SmsContentAnalyzer(),
        rows: List<Row> = this.rows,
    ): Imc25Report {
        val caught = rows.associateWith { analyzer.analyze(it.body, firstContact = it.fromPhoneNumber).score >= SmsEvaluationCorpus.SCORE_THRESHOLD }
        val clean = SmsEvaluationCorpus.examples.filterNot { it.expectedSpam }
        val cleanFlagged =
            clean.associateWith { analyzer.analyze(it.body, firstContact = it.firstContact).score >= SmsEvaluationCorpus.SCORE_THRESHOLD }

        fun metrics(
            spam: List<Row>,
            cleanInGroup: List<SmsCorpusExample>,
        ): SmsCorpusMetrics {
            val truePositives = spam.count { caught.getValue(it) }
            val falsePositives = cleanInGroup.count { cleanFlagged.getValue(it) }
            return SmsCorpusMetrics(
                examples = spam.size + cleanInGroup.size,
                actualPositives = spam.size,
                predictedPositives = truePositives + falsePositives,
                truePositives = truePositives,
                falsePositives = falsePositives,
                trueNegatives = cleanInGroup.size - falsePositives,
                falseNegatives = spam.size - truePositives,
            )
        }

        val byLanguage =
            rows.groupBy { reportLanguage(it.languageTag) }.toSortedMap().mapValues { (language, spam) ->
                val cleanInGroup =
                    if (language == OTHER) emptyList() else clean.filter { it.languageTag == language }
                metrics(spam, cleanInGroup)
            }
        return Imc25Report(
            byLanguage = byLanguage,
            all = metrics(rows, clean),
            replyBased = metrics(rows.filter(Row::replyBased), emptyList()),
            byScamType = rows.groupBy { it.scamType }.toSortedMap().mapValues { (_, spam) -> metrics(spam, emptyList()) },
        )
    }
}

private data class Imc25Report(
    val byLanguage: Map<String, SmsCorpusMetrics>,
    val all: SmsCorpusMetrics,
    val replyBased: SmsCorpusMetrics,
    val byScamType: Map<String, SmsCorpusMetrics>,
) {
    fun format(): String =
        buildString {
            appendLine("IMC 2025 smishing sample, ${all.actualPositives} reports")
            line("all", all)
            line("reply-based", replyBased)
            byLanguage.forEach { (language, metrics) -> line("language=$language", metrics) }
            byScamType.forEach { (type, metrics) -> line("type=$type", metrics) }
        }

    private fun StringBuilder.line(
        label: String,
        metrics: SmsCorpusMetrics,
    ) {
        val clean = metrics.falsePositives + metrics.trueNegatives
        append(label)
        append(" reports=").append(metrics.actualPositives)
        append(" clean=").append(clean)
        append(" recall=").append(metrics.recall?.let(::format4) ?: "n/a")
        // Without clean messages in the language, precision and the false
        // alarm rate would read as perfect, so they say so instead.
        append(" precision=").append(if (clean == 0) "n/a" else metrics.precision?.let(::format4) ?: "n/a")
        append(" fpr=").appendLine(if (clean == 0) "n/a" else format4(metrics.falsePositiveRate))
    }

    private fun format4(value: Double): String = String.format(Locale.ROOT, "%.4f", value)
}

/**
 * Mishra and Soni's SMS Phishing Dataset (Mendeley Data V1, 2022, CC BY 4.0),
 * written out by scripts/sample_mendeley_sms_corpus.py. It comes from a
 * different collection than the IMC 2025 sample, and most of its spam is UK
 * prize and ringtone texts from 2003 to 2012, so recall here says whether the
 * rules hold up on scams they weren't written against. Its clean texts are
 * real messages, which the hand-written clean set isn't. No rule was tuned on
 * it. Keep it that way, or tune on even rows only as with the IMC sample.
 * See sms-corpus/MENDELEY-NOTICE.txt.
 */
private object MendeleySmsSet {
    data class Row(
        val row: Int,
        val label: String,
        val text: String,
    ) {
        /** The source already had placeholders such as <#> where it dropped a number. */
        val body: String
            get() = PLACEHOLDER.replace(text) { match -> STAND_INS.getValue(match.groupValues[1]) }
    }

    const val HAM = "ham"
    const val SMISHING = "smishing"
    const val SPAM = "spam"
    private const val RESOURCE = "sms-corpus/mendeley-sms.tsv"
    private const val HEADER = "row\tlabel\ttext"
    private val PLACEHOLDER = Regex("<(#|DECIMAL|TIME|URL|UKP|EMAIL)>")
    private val STAND_INS =
        mapOf(
            "#" to "2",
            "DECIMAL" to "2.5",
            "TIME" to "3:30",
            "URL" to "https://example.com/a1B2c3",
            "UKP" to "£",
            "EMAIL" to "someone@example.com",
        )

    /** Recall each label kept when the set landed (2026-11-16), before any rule read it. A floor only moves up. */
    val recallFloors =
        mapOf(
            SMISHING to 0.38,
            SPAM to 0.14,
        )

    /**
     * Clean texts flagged: 23 when the set landed, 4 once a lone "urgent" stopped
     * counting (2026-11-16). The ceiling only moves down.
     */
    const val MAX_CLEAN_FLAGGED = 4

    val rows: List<Row> by lazy(::load)

    private fun load(): List<Row> {
        val stream = requireNotNull(MendeleySmsSet::class.java.classLoader?.getResourceAsStream(RESOURCE)) { "$RESOURCE is missing" }
        val lines = stream.bufferedReader(Charsets.UTF_8).use { it.readLines() }
        check(lines.first() == HEADER) { "unexpected header ${lines.first()}" }
        return lines.drop(1).filter(String::isNotEmpty).map { line ->
            val fields = line.split('\t').map(::unescapeTsvField)
            check(fields.size == 3) { "row has ${fields.size} fields: $line" }
            check(fields[1] in setOf(HAM, SMISHING, SPAM)) { "row ${fields[0]} has label ${fields[1]}" }
            Row(fields[0].toInt(), fields[1], fields[2])
        }
    }

    fun evaluate(analyzer: SmsContentAnalyzer = SmsContentAnalyzer()): MendeleyReport {
        // The set doesn't say who sent each text, so none is scored as a stranger's first text.
        val flagged = rows.filter { analyzer.analyze(it.body, firstContact = false).score >= SmsEvaluationCorpus.SCORE_THRESHOLD }.toSet()
        val clean = rows.filter { it.label == HAM }
        val cleanFlagged = clean.filter { it in flagged }

        fun metrics(label: String): SmsCorpusMetrics {
            val scams = rows.filter { it.label == label }
            val caught = scams.count { it in flagged }
            return SmsCorpusMetrics(
                examples = scams.size + clean.size,
                actualPositives = scams.size,
                predictedPositives = caught + cleanFlagged.size,
                truePositives = caught,
                falsePositives = cleanFlagged.size,
                trueNegatives = clean.size - cleanFlagged.size,
                falseNegatives = scams.size - caught,
            )
        }

        return MendeleyReport(
            byLabel = mapOf(SMISHING to metrics(SMISHING), SPAM to metrics(SPAM)),
            clean = clean.size,
            cleanFlaggedRows = cleanFlagged.map(Row::row),
        )
    }
}

private data class MendeleyReport(
    val byLabel: Map<String, SmsCorpusMetrics>,
    val clean: Int,
    val cleanFlaggedRows: List<Int>,
) {
    fun format(): String =
        buildString {
            appendLine("Mendeley SMS set, ${byLabel.values.sumOf { it.actualPositives }} scam texts and $clean clean")
            byLabel.forEach { (label, metrics) ->
                append(label).append(" texts=").append(metrics.actualPositives)
                append(" recall=").appendLine(metrics.recall?.let(::format4) ?: "n/a")
            }
            append("clean flagged=").append(cleanFlaggedRows.size).append(" of ").append(clean)
            append(" fpr=").append(format4(cleanFlaggedRows.size.toDouble() / clean.coerceAtLeast(1)))
            appendLine(" rows=${cleanFlaggedRows.joinToString(",")}")
        }

    private fun format4(value: Double): String = String.format(Locale.ROOT, "%.4f", value)
}

class SmsEvaluationCorpusTest {
    @Test
    fun `manifest covers multilingual licensed redacted examples`() {
        assertEquals("CC0-1.0", SmsEvaluationCorpus.manifest.license)
        assertFalse(SmsEvaluationCorpus.manifest.containsPersonalData)
        assertTrue(SmsEvaluationCorpus.examples.size >= 20)
        assertTrue(
            SmsEvaluationCorpus.examples
                .map { it.languageTag }
                .toSet()
                .size >= 5,
        )

        SmsEvaluationCorpus.examples.forEach { example ->
            assertTrue(example.id.isNotBlank())
            assertTrue(example.license.isNotBlank())
            assertTrue(example.provenance.isNotBlank())
            assertTrue(example.languageTag.matches(Regex("[a-z]{2}")))
            assertTrue(example.senderRegion.matches(Regex("[A-Z]{2}")))
            assertFalse(Regex("(?<!\\d)\\d{7,}(?!\\d)").containsMatchIn(example.body))
            assertFalse(Regex("\\+\\d{7,}").containsMatchIn(example.body))
            assertFalse(Regex("[?&][A-Za-z]+=\\S+").containsMatchIn(example.body))
            if (example.linkKind == SmsCorpusLinkKind.NONE) {
                assertFalse(example.body.contains("http", ignoreCase = true))
            } else {
                assertTrue(example.body.contains("http", ignoreCase = true))
            }
        }
    }

    @Test
    fun `Spanish Portuguese and Italian each carry at least twenty distinct examples`() {
        val counts =
            SmsEvaluationCorpus.examples
                .groupingBy { it.languageTag }
                .eachCount()
        SmsEvaluationCorpus.recallFloorByLanguage.keys.forEach { language ->
            assertTrue("$language has ${counts[language]} examples", (counts[language] ?: 0) >= 20)
        }
        val ids = SmsEvaluationCorpus.examples.map { it.id }
        assertEquals("example ids must be unique", ids.size, ids.toSet().size)
    }

    @Test
    fun `Spanish Portuguese and Italian recall stays at or above its floor`() {
        val report = SmsEvaluationCorpus.evaluate()
        SmsEvaluationCorpus.recallFloorByLanguage.forEach { (language, floor) ->
            val recall = requireNotNull(report.byLanguage.getValue(language).recall)
            assertTrue("$language recall $recall fell below its floor $floor", recall >= floor)
        }
    }

    @Test
    fun `Spanish Portuguese and Italian raise no false alarms`() {
        // Every clean es/pt/it example passes today. The 10% budgets below would
        // still let one new false alarm through per language, so these are pinned.
        val byId = SmsEvaluationCorpus.examples.associateBy { it.id }
        val flagged =
            SmsEvaluationCorpus
                .evaluate()
                .falseAlarms
                .filter { byId.getValue(it).languageTag in SmsEvaluationCorpus.recallFloorByLanguage.keys }

        assertEquals(emptyList<String>(), flagged)
    }

    @Test
    fun `evaluator reports locale and message type metrics within false positive budgets`() {
        val report = SmsEvaluationCorpus.evaluate()
        println(report.format())

        assertEquals(SmsEvaluationCorpus.falsePositiveBudgetByLanguage.keys, report.byLanguage.keys)
        SmsEvaluationCorpus.falsePositiveBudgetByLanguage.forEach { (language, budget) ->
            assertTrue(
                "$language false-positive rate exceeded budget",
                report.byLanguage.getValue(language).falsePositiveRate <= budget,
            )
        }
        SmsEvaluationCorpus.falsePositiveBudgetByCategory.forEach { (category, budget) ->
            assertTrue(
                "$category false-positive rate exceeded budget",
                report.byCategory.getValue(category).falsePositiveRate <= budget,
            )
        }
        report.byLanguage.values.forEach { metrics ->
            val precision = metrics.precision
            val recall = metrics.recall
            assertNotNull(recall)
            assertTrue(precision == null || precision in 0.0..1.0)
            assertTrue(recall == null || recall in 0.0..1.0)
        }
    }

    @Test
    fun `disguised copies of flagged spam stay flagged`() {
        val analyzer = SmsContentAnalyzer()
        val flaggedSpam =
            SmsEvaluationCorpus.examples.filter {
                it.expectedSpam && analyzer.analyze(it.body).score >= SmsEvaluationCorpus.SCORE_THRESHOLD
            }
        val copies = flaggedSpam.flatMap { example -> SmsDisguises.of(example.body).map { (kind, body) -> "${example.id} ($kind)" to body } }
        val escaped = copies.filter { (_, body) -> analyzer.analyze(body).score < SmsEvaluationCorpus.SCORE_THRESHOLD }.map { it.first }

        assertTrue("only ${flaggedSpam.size} flagged spam examples", flaggedSpam.size >= 40)
        assertTrue(copies.size >= flaggedSpam.size * 3)
        assertEquals(emptyList<String>(), escaped)
    }

    @Test
    fun `no clean message is flagged`() {
        // None was before the rules read normalized text (2026-09-30), hard
        // negatives included, so normalizing may not add one.
        assertEquals(emptyList<String>(), SmsEvaluationCorpus.evaluate().falseAlarms)
    }

    /** People type with typos, odd characters and stray spaces, and none of that is a sign of spam. */
    @Test
    fun `ordinary texts with typos or odd characters score clean`() {
        val zeroWidth = Char(0x200B)
        val noBreak = Char(0x00A0)
        val texts =
            listOf(
                "hey r u comming tonite? i can pick u up at 7",
                "sory running late, trafic is awfull",
                "cna you grab mlik on teh way home",
                "happpy birthdayyy!! love u so much 🎂🎂",
                "Meetng moved too 3pm, same room",
                "i think i left my keyz at ur place",
                "lol noooo way 😂😂😂",
                "Dont forget the dentist tmrw at 9",
                "ok${noBreak}see you${noBreak}soon",
                "Runing 5 min behnd, start with out me",
                "wat time is the game on sat",
                "The plummer came, its fixed now",
                "did u get the fotos from the party??",
                "Goood morning$zeroWidth ☀️ coffee?",
                "pls bring ur laptop chargr",
                "TEH DOG GOT OUT but hes back now",
                "I’ll be there…  maybe 10 min",
                "Ur package is on the porch, put it inside 4 u",
                "we r outta milk n eggs",
                "thx 4 dinner last nite it was gr8",
                "Practise is cancled, feild is to wet",
                "can yu call me wen your off work",
                "Ñot sure abuot friday, will chek",
                "ｏｋ！ see you at the station",
                "ola td bem? vc vem hj?",
                "k tal, yegas a la zena?",
                "toy en kasa, avisame kuando salgas",
                "geliyomusun akşma yemeğe",
                "привт, буду чрез 10 минут",
                "bin gleich da, 5 min nohc",
            )
        assertEquals(30, texts.size)
        texts.forEach { body ->
            val result = SmsContentAnalyzer.analyze(body)
            assertTrue("$body ${result.score} ${result.reasons}", result.score < SmsEvaluationCorpus.SCORE_THRESHOLD)
        }
    }

    @Test
    fun `the political texts preset matches no clean message`() {
        val rules = KeywordPreset.POLITICAL.newRules(KeywordPreset.POLITICAL.phrases)
        val clean = SmsEvaluationCorpus.examples.filterNot { it.expectedSpam }

        assertTrue("only ${clean.size} clean examples", clean.size >= 146)
        assertEquals(emptyList<String>(), clean.filter { example -> rules.any { it.matches(example.body) } }.map { it.id })
    }

    @Test
    fun `IMC 2025 sample reports precision, recall and false-positive rate per language`() {
        val report = Imc25Sample.evaluate()
        println(report.format())
        println("--- tuning half (even rows) ---")
        println(Imc25Sample.evaluate(rows = Imc25Sample.tuningRows).format())
        println("--- held-out half (odd rows) ---")
        println(Imc25Sample.evaluate(rows = Imc25Sample.heldOutRows).format())

        assertTrue(Imc25Sample.rows.size in 4_000..Imc25Sample.MAX_ROWS)
        assertEquals(
            "sampled texts are distinct",
            Imc25Sample.rows.size,
            Imc25Sample.rows
                .map { it.text }
                .toSet()
                .size,
        )
        assertTrue(report.byLanguage.keys.count { it != Imc25Sample.OTHER } >= 20)
        Imc25Sample.recallFloors.forEach { (group, floor) ->
            val metrics =
                when (group) {
                    "all" -> report.all
                    "reply-based" -> report.replyBased
                    else -> report.byLanguage.getValue(group)
                }
            val recall = requireNotNull(metrics.recall)
            assertTrue("$group recall $recall fell below its floor $floor", recall >= floor)
        }
        val heldOut = Imc25Sample.evaluate(rows = Imc25Sample.heldOutRows)
        Imc25Sample.heldOutRecallFloors.forEach { (group, floor) ->
            val metrics = if (group == "all") heldOut.all else heldOut.byLanguage.getValue(group)
            val recall = requireNotNull(metrics.recall)
            assertTrue("held-out $group recall $recall fell below its floor $floor", recall >= floor)
        }
        Imc25Sample.heldOutScamTypeFloors.forEach { (type, floor) ->
            val recall = requireNotNull(heldOut.byScamType.getValue(type).recall)
            assertTrue("held-out $type recall $recall fell below its floor $floor", recall >= floor)
        }
        assertEquals("clean messages flagged", 0, report.all.falsePositives)
    }

    @Test
    fun `the IMC 2025 sample carries its attribution`() {
        val notice = requireNotNull(javaClass.classLoader?.getResource("sms-corpus/IMC25-NOTICE.txt")).readText()
        listOf("CC BY 4.0", "Agarwal", "a6175560b57387199871e51fbef6bc523d2516b4", "10.1145/3730567.3764431").forEach {
            assertTrue(it, it in notice)
        }
    }

    @Test
    fun `both smishing sets report recall beside the clean texts flagged`() {
        val report = MendeleySmsSet.evaluate()
        val imc = Imc25Sample.evaluate()
        val handWrittenClean = SmsEvaluationCorpus.examples.count { !it.expectedSpam }
        println(report.format())
        println("--- both smishing sets ---")
        println("IMC 2025 recall=${imc.all.recall} of ${imc.all.actualPositives} reports")
        report.byLabel.forEach { (label, metrics) -> println("Mendeley $label recall=${metrics.recall} of ${metrics.actualPositives}") }
        println(
            "clean flagged: hand-written ${SmsEvaluationCorpus.evaluate().falseAlarms.size} of $handWrittenClean, " +
                "Mendeley ${report.cleanFlaggedRows.size} of ${report.clean}",
        )

        val counts = MendeleySmsSet.rows.groupingBy { it.label }.eachCount()
        assertTrue("$counts", (counts[MendeleySmsSet.HAM] ?: 0) >= 4_000)
        assertTrue("$counts", (counts[MendeleySmsSet.SMISHING] ?: 0) >= 500)
        assertTrue("$counts", (counts[MendeleySmsSet.SPAM] ?: 0) >= 400)
        assertEquals(
            "texts are distinct",
            MendeleySmsSet.rows.size,
            MendeleySmsSet.rows
                .map { it.text }
                .toSet()
                .size,
        )
        MendeleySmsSet.recallFloors.forEach { (label, floor) ->
            val recall = requireNotNull(report.byLabel.getValue(label).recall)
            assertTrue("$label recall $recall fell below its floor $floor", recall >= floor)
        }
        assertTrue(
            "${report.cleanFlaggedRows.size} clean texts flagged, over the ceiling ${MendeleySmsSet.MAX_CLEAN_FLAGGED}: rows ${report.cleanFlaggedRows}",
            report.cleanFlaggedRows.size <= MendeleySmsSet.MAX_CLEAN_FLAGGED,
        )
    }
}
