package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.data.model.ListNumberPlan
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/**
 * Unit tests for SmsContentAnalyzer — SMS spam content analysis.
 */
class SmsContentAnalyzerTest {
    @After
    fun tearDown() {
        SmsContentAnalyzer.updateSpamDomains(emptyList())
    }

    // ── Blank / empty body ───────────────────────────────────────────────

    @Test
    fun `analyze returns zero score for blank body`() {
        val result = SmsContentAnalyzer.analyze("")
        assertEquals(0, result.score)
        assertTrue(result.reasons.isEmpty())
    }

    @Test
    fun `analyze returns zero score for whitespace-only body`() {
        val result = SmsContentAnalyzer.analyze("   \n\t  ")
        assertEquals(0, result.score)
    }

    @Test
    fun `analyze returns zero for normal text`() {
        val result = SmsContentAnalyzer.analyze("Hey, are you coming to dinner tonight?")
        assertEquals(0, result.score)
    }

    @Test
    fun `everyday words inside the loan and gambling patterns score nothing`() {
        assertEquals(0, SmsContentAnalyzer.analyze("Dana is online now, she wanted to ask about Saturday").score)
        assertEquals(0, SmsContentAnalyzer.analyze("Your delivery slot is 2pm, driver 10 min away").score)
        assertTrue(SmsContentAnalyzer.analyze("Slot gacor hari ini, deposit 10rb bonus 100%").score > 0)
        assertTrue(SmsContentAnalyzer.analyze("Pinjaman online cepat cair tanpa jaminan, hub WA kami").score > 0)
    }

    @Test
    fun `verification message requires an explicit phrase and code`() {
        assertTrue(SmsContentAnalyzer.isVerificationMessage("Your verification code is 482913."))
        assertTrue(SmsContentAnalyzer.isVerificationMessage("Use OTP 4829 to finish signing in."))
        assertFalse(SmsContentAnalyzer.isVerificationMessage("Please verify your account immediately."))
        assertFalse(SmsContentAnalyzer.isVerificationMessage("Your order number is 482913."))
    }

    @Test
    fun `one-time on its own isn't a code, so an opt-out token can't pass for one`() {
        // #69: Stop2End reads as an alphanumeric code; "one-time" was the phrase.
        assertFalse(SmsContentAnalyzer.isVerificationMessage("Chip in a one-time \$10 gift before midnight! End2End"))
        assertFalse(SmsContentAnalyzer.isVerificationMessage("This one time offer ends 12/31. Reply Stop2End"))
        assertTrue(SmsContentAnalyzer.isVerificationMessage("Your one-time passcode is 482913."))
        assertTrue(SmsContentAnalyzer.isVerificationMessage("Use 482913 as your one-time use code."))
        assertTrue(SmsContentAnalyzer.isVerificationMessage("Your one time PIN: 4829"))
        assertTrue(SmsContentAnalyzer.isVerificationMessage("OTP 482913, valid for 10 minutes"))
    }

    @Test
    fun `verification floor rejects unbounded message bodies`() {
        val body = "Your verification code is 482913. " + "x".repeat(1_025)
        assertFalse(SmsContentAnalyzer.isVerificationMessage(body))
    }

    // ── DoS guard: oversized bodies are truncated before regex sweep ────

    @Test
    fun `analyze does not hang on pathologically large body`() {
        // 1 MB body — without the length guard the regex sweep could pin
        // the 5-second screening deadline. With the guard, analysis is
        // bounded; the call must return well under that. Generous JVM
        // warm-up budget here so the test isn't flaky on a cold CI runner.
        val giant = "X".repeat(1_000_000)
        SmsContentAnalyzer.analyze("warmup")
        val start = System.nanoTime()
        val result = SmsContentAnalyzer.analyze(giant)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertTrue(
            "analysis took too long: ${elapsedMs}ms — regex DoS guard regressed",
            elapsedMs < 3_000,
        )
        assertTrue("oversized_body reason should be reported", "oversized_body" in result.reasons)
    }

    @Test
    fun `analyze bounds URL matching across an oversized domain label`() {
        val giantLabel =
            "X".repeat(SmsContentAnalyzer.MAX_ANALYSIS_LENGTH - 9) +
                ".com/path" +
                "Z".repeat(1_000_000)
        SmsContentAnalyzer.analyze("https://example.com/warmup")
        val start = System.nanoTime()
        val result = SmsContentAnalyzer.analyze(giantLabel)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertTrue(
            "analysis took too long: ${elapsedMs}ms — URL label bound regressed",
            elapsedMs < 3_000,
        )
        assertTrue("oversized_body reason should be reported", "oversized_body" in result.reasons)
    }

    @Test
    fun `analyze keeps detecting spam inside the truncation window`() {
        // Spam keyword appears in the first KB; even with a giant tail,
        // the analyser must still flag it.
        val malicious = "Your package is delayed. Verify your account: " + "X".repeat(50_000)
        val result = SmsContentAnalyzer.analyze(malicious)
        assertTrue(result.score > 0)
    }

    // ── URL detection ────────────────────────────────────────────────────

    @Test
    fun `analyze detects http URL`() {
        val result = SmsContentAnalyzer.analyze("Check this out http://example.com/page")
        // Short message with URL = 20 points
        assertTrue(result.score > 0)
    }

    @Test
    fun `analyze detects https URL`() {
        val result = SmsContentAnalyzer.analyze("Visit https://example.com/offer now")
        assertTrue(result.score > 0)
    }

    @Test
    fun `short message with URL adds 20 points`() {
        val result = SmsContentAnalyzer.analyze("Click https://safe.com/x")
        assertTrue(result.reasons.contains("short_msg_with_url"))
    }

    @Test
    fun `long message with URL does not trigger short_msg_with_url`() {
        val longMsg =
            "This is a longer message that contains a lot of regular text and information. " +
                "Visit https://example.com for more details about the event."
        val result = SmsContentAnalyzer.analyze(longMsg)
        assertFalse(result.reasons.contains("short_msg_with_url"))
    }

    // ── URL shorteners ───────────────────────────────────────────────────

    @Test
    fun `analyze detects bit_ly shortened URL`() {
        val result = SmsContentAnalyzer.analyze("Click here: https://bit.ly/abc123")
        assertTrue(result.reasons.contains("shortened_url"))
        assertTrue(result.score >= 35)
    }

    @Test
    fun `analyze detects tinyurl shortened URL`() {
        val result = SmsContentAnalyzer.analyze("Go to https://tinyurl.com/abc123 now")
        assertTrue(result.reasons.contains("shortened_url"))
    }

    @Test
    fun `analyze detects t_co shortened URL`() {
        val result = SmsContentAnalyzer.analyze("Link: https://t.co/abc123")
        assertTrue(result.reasons.contains("shortened_url"))
    }

    @Test
    fun `analyze does not flag legitimate domains containing shortener substrings`() {
        // "microsoft.com" / "reddit.com" / "target.com" all CONTAIN "t.co" but
        // are not the t.co shortener — a substring match was flagging them.
        for (url in listOf("https://microsoft.com/deal", "https://reddit.com/r/x", "https://target.com/p")) {
            val result = SmsContentAnalyzer.analyze("Check $url")
            assertFalse("$url must not be a shortened_url", result.reasons.contains("shortened_url"))
        }
    }

    @Test
    fun `analyze does not flag suspicious TLD for a path segment`() {
        // ".info" appears in the path, not the host — must not trip suspicious_tld.
        val result = SmsContentAnalyzer.analyze("Open https://example.com/file.info please")
        assertFalse(result.reasons.contains("suspicious_tld"))
    }

    // ── Suspicious TLDs ──────────────────────────────────────────────────

    @Test
    fun `analyze detects suspicious xyz TLD`() {
        val result = SmsContentAnalyzer.analyze("Visit https://spamsite.xyz/offer now!")
        assertTrue(result.reasons.contains("suspicious_tld"))
    }

    @Test
    fun `analyze detects suspicious tk TLD`() {
        val result = SmsContentAnalyzer.analyze("Go to https://free-stuff.tk/claim")
        assertTrue(result.reasons.contains("suspicious_tld"))
    }

    @Test
    fun `analyze detects suspicious club TLD`() {
        val result = SmsContentAnalyzer.analyze("Join https://winners.club/prize today")
        assertTrue(result.reasons.contains("suspicious_tld"))
    }

    @Test
    fun `analyze does not flag safe TLD com`() {
        val result = SmsContentAnalyzer.analyze("Visit https://google.com for info about our upcoming meeting and schedule details")
        assertFalse(result.reasons.contains("suspicious_tld"))
    }

    // ── Spam domain blocklist ────────────────────────────────────────────

    @Test
    fun `analyze detects spam domain from blocklist`() {
        SmsContentAnalyzer.updateSpamDomains(listOf("evil-spam.com"))
        val result = SmsContentAnalyzer.analyze("Check https://evil-spam.com/offer")
        assertTrue(result.reasons.contains("spam_domain"))
        assertTrue(result.score >= 50)
    }

    @Test
    fun `analyze detects spam subdomain from parent blocklist`() {
        SmsContentAnalyzer.updateSpamDomains(listOf("evil-spam.com"))
        val result =
            SmsContentAnalyzer.analyze(
                "Claim at https://login.evil-spam.com/private?recipient=5551234&token=secret",
            )
        assertTrue(result.reasons.contains("spam_domain"))
        assertTrue(result.score >= 50)
    }

    @Test
    fun `analyze does not flag domain not in blocklist`() {
        SmsContentAnalyzer.updateSpamDomains(listOf("evil-spam.com"))
        val result = SmsContentAnalyzer.analyze("Visit https://legitimate-business.com/page for more info and details about the product")
        assertFalse(result.reasons.contains("spam_domain"))
    }

    @Test
    fun `report indicators contain domains and URL flags without paths`() {
        val result =
            SmsContentAnalyzer.extractReportableIndicators(
                "Claim at https://bad.example/private?token=secret or https://bit.ly/a1",
            )

        assertEquals(listOf("bad.example", "bit.ly"), result.domains)
        assertTrue(result.urlIndicators.contains("url_present"))
        assertTrue(result.urlIndicators.contains("shortener"))
    }

    @Test
    fun `report indicators flag spam parent domain for tokenized subdomain URLs`() {
        SmsContentAnalyzer.updateSpamDomains(listOf("evil-spam.com"))

        val result =
            SmsContentAnalyzer.extractReportableIndicators(
                "Claim at https://login.evil-spam.com/private?recipient=5551234&token=secret#frag",
            )

        assertEquals(listOf("login.evil-spam.com"), result.domains)
        assertTrue(result.urlIndicators.contains("known_spam_domain"))
        assertFalse(result.domains.any { "/" in it || "token" in it || "#" in it })
    }

    @Test
    fun `report indicators cap domain count`() {
        val body = (0..20).joinToString(" ") { "https://spam$it.example/path/$it" }
        val result = SmsContentAnalyzer.extractReportableIndicators(body)

        assertEquals(SmsContentAnalyzer.MAX_REPORT_DOMAINS, result.domains.size)
        assertFalse(result.domains.any { "/" in it || "path" in it })
    }

    @Test
    fun `spam domain check skipped when blocklist empty`() {
        SmsContentAnalyzer.updateSpamDomains(emptyList())
        val result = SmsContentAnalyzer.analyze("Visit https://evil-spam.com/offer for more details and information about the product")
        assertFalse(result.reasons.contains("spam_domain"))
    }

    // ── Spam keyword patterns (urgency phrases) ──────────────────────────

    @Test
    fun `analyze detects you have won pattern`() {
        val result = SmsContentAnalyzer.analyze("Congratulations! You have won a free gift card worth \$500!")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `the first keyword adds 25, each one after adds 15, and a fourth adds nothing`() {
        val one = SmsContentAnalyzer.analyze("this is your final notice")
        val two = SmsContentAnalyzer.analyze("final notice about your debt relief")
        val three = SmsContentAnalyzer.analyze("final notice about your debt relief, you are pre-approved")
        val four = SmsContentAnalyzer.analyze("final notice about your debt relief, you are pre-approved for a miracle cure")

        assertEquals(listOf("spam_keywords"), one.reasons)
        assertEquals(25, one.score)
        assertEquals(40, two.score)
        assertEquals(55, three.score)
        assertEquals(55, four.score)
        assertEquals(listOf("spam_keywords"), four.reasons)
    }

    @Test
    fun `analyze detects act now urgency`() {
        val result = SmsContentAnalyzer.analyze("Act now! Limited time offer expires today. Don't miss out on this deal!")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `analyze detects account suspended`() {
        val result = SmsContentAnalyzer.analyze("Your account suspended. Verify your identity immediately to restore access.")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `a lone urgent in a personal text is not a spam keyword`() {
        // On its own this used to clear aggressive mode's bar of 25.
        for (body in listOf(
            "Can't talk now, stuck in an urgent meeting. I'll ring you after",
            "Message me if it's urgent, I'm driving",
            "Es urgente, llámame cuando puedas",
        )) {
            assertFalse(body, SmsContentAnalyzer.analyze(body).reasons.contains("spam_keywords"))
        }
    }

    @Test
    fun `urgent still counts next to a link, a number, money, an account or a new number`() {
        for (body in listOf(
            "Urgent: see the details at https://example.com/a1B2c3",
            "Urgent, ring 212 555 0199 before 5",
            "Urgent, send \$200 today",
            "URGENT. Your card ending 4417 is on hold",
            "Urgente: su cuenta será cerrada hoy",
            "Hi mum, this is my new number, message me on WhatsApp it's urgent",
        )) {
            assertTrue(body, SmsContentAnalyzer.analyze(body).reasons.contains("spam_keywords"))
        }
    }

    @Test
    fun `urgent beside account suspended counts once, as it always did`() {
        val both = SmsContentAnalyzer.analyze("Urgent, account suspended until you sign in again")
        val alone = SmsContentAnalyzer.analyze("Your account suspended until you sign in again")
        assertEquals(alone.score, both.score)
    }

    @Test
    fun `analyze detects final notice`() {
        val result = SmsContentAnalyzer.analyze("FINAL NOTICE: Your payment is overdue. Contact us immediately to avoid collection.")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `analyze detects free gift spam`() {
        val result = SmsContentAnalyzer.analyze("Claim your free iPhone now! Text YES to receive your reward today.")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `multiple pattern hits increase score`() {
        // Triggers: "you have won", "claim your prize", "act now"
        val result =
            SmsContentAnalyzer.analyze(
                "You have won! Claim your prize now. Act now before it expires today!",
            )
        // First hit = 25, second = 15, third = 15 = 55 (capped at 3 patterns)
        assertTrue(result.score >= 40)
    }

    @Test
    fun `pattern hits capped at 3`() {
        // Even with many pattern matches, only 3 contribute
        val result =
            SmsContentAnalyzer.analyze(
                "You have won! Claim your prize. Act now! Final notice. " +
                    "Free gift card. Account suspended. Verify your identity.",
            )
        // Max from patterns: 25 + 15 + 15 = 55
        // Other signals may add but pattern contribution is capped
        assertTrue(result.score <= 100)
    }

    // ── Excessive caps ───────────────────────────────────────────────────

    @Test
    fun `analyze detects excessive caps`() {
        val result = SmsContentAnalyzer.analyze("FREE MONEY ACT NOW CLAIM YOUR PRIZE TODAY")
        assertTrue(result.reasons.contains("excessive_caps"))
    }

    @Test
    fun `analyze does not flag normal casing`() {
        val result = SmsContentAnalyzer.analyze("Hey, can you pick up some groceries on your way home?")
        assertFalse(result.reasons.contains("excessive_caps"))
    }

    @Test
    fun `excessive caps not triggered for short messages`() {
        // Less than 10 alpha chars
        val result = SmsContentAnalyzer.analyze("OK SURE")
        assertFalse(result.reasons.contains("excessive_caps"))
    }

    // ── Callback number in body ──────────────────────────────────────────

    @Test
    fun `analyze detects callback number`() {
        val result = SmsContentAnalyzer.analyze("You have a package waiting. Call us at +1-800-555-1234 to schedule delivery.")
        assertTrue(result.reasons.contains("callback_number"))
    }

    @Test
    fun `analyze detects dial number`() {
        val result = SmsContentAnalyzer.analyze("To claim your prize, dial 1-888-555-9999 now and provide your code.")
        assertTrue(result.reasons.contains("callback_number"))
    }

    // ── Special character ratio ──────────────────────────────────────────

    @Test
    fun `analyze detects excessive special characters`() {
        val result = SmsContentAnalyzer.analyze("!!! *** FREE $$$ MONEY !!! *** Click >>> here <<< NOW!!!")
        assertTrue(result.reasons.contains("special_chars"))
    }

    @Test
    fun `normal text does not trigger special chars`() {
        val result = SmsContentAnalyzer.analyze("Meeting tomorrow at 3pm. Let me know if you can make it.")
        assertFalse(result.reasons.contains("special_chars"))
    }

    @Test
    fun `special chars not triggered for short messages`() {
        // body.length <= 20
        val result = SmsContentAnalyzer.analyze("!@#\$%^&*()")
        assertFalse(result.reasons.contains("special_chars"))
    }

    // ── Score capping ────────────────────────────────────────────────────

    @Test
    fun `score is capped at 100`() {
        // Combine many spam signals to try to exceed 100
        SmsContentAnalyzer.updateSpamDomains(listOf("evil.com"))
        val result =
            SmsContentAnalyzer.analyze(
                "YOU HAVE WON! ACT NOW! FINAL NOTICE! Free gift! " +
                    "Click https://evil.com/x or https://bit.ly/abc " +
                    "Call us at 1-800-555-1234. !!! \$\$\$ *** !!!",
            )
        assertTrue(result.score <= 100)
    }

    // ── SmsAnalysisResult structure ──────────────────────────────────────

    @Test
    fun `result contains correct reasons list`() {
        val result = SmsContentAnalyzer.analyze("Click https://bit.ly/abc123")
        assertTrue(result.reasons.isNotEmpty())
    }

    @Test
    fun `updateSpamDomains replaces previous set`() {
        SmsContentAnalyzer.updateSpamDomains(listOf("first.com"))
        SmsContentAnalyzer.updateSpamDomains(listOf("second.com"))

        val r1 = SmsContentAnalyzer.analyze("Visit https://first.com/x for more info and details about the product and services")
        val r2 = SmsContentAnalyzer.analyze("Visit https://second.com/x for more info and details about the product and services")
        assertFalse(r1.reasons.contains("spam_domain"))
        assertTrue(r2.reasons.contains("spam_domain"))
    }

    @Test
    fun `updateSpamDomains normalizes feed URLs before matching`() {
        SmsContentAnalyzer.updateSpamDomains(listOf(" HTTPS://www.Evil-Spam.com/path?token=secret#frag "))

        val result = SmsContentAnalyzer.analyze("Visit https://login.evil-spam.com/x for more details today")

        assertTrue(result.reasons.contains("spam_domain"))
    }

    @Test
    fun `a link host ending in the root's dot still matches the spam list`() {
        SmsContentAnalyzer.updateSpamDomains(listOf("evil.com"))

        listOf(
            "https://evil.com./login",
            "HTTPS://EVIL.COM./LOGIN",
            "https://evil.com.:8443/login",
            "https://paypal.com@evil.com./login",
            "https://user:secret@pay.evil.com./login",
        ).forEach { assertTrue(it, SmsContentAnalyzer.isKnownSpamDomainUrl(it)) }
        assertFalse(SmsContentAnalyzer.isKnownSpamDomainUrl("https://evil.com.au./login"))
        assertFalse("user info names no host", SmsContentAnalyzer.isKnownSpamDomainUrl("https://evil.com@example.org./login"))
    }

    @Test
    fun `a trailing dot doesn't hide a shortener`() {
        assertTrue(SmsContentAnalyzer.analyze("Click https://bit.ly./abc123").reasons.contains("shortened_url"))
    }

    // ── Lookalike hostnames ─────────────────────────────────────────────

    @Test
    fun `lookalike toll and delivery hosts are flagged`() {
        assertTrue(SmsContentAnalyzer.isLookalikeHost("usps.gov-notice.com"))
        assertTrue(SmsContentAnalyzer.isLookalikeHost("ezpass-gov.xyz"))
        assertTrue(SmsContentAnalyzer.isLookalikeHost("sunpass.gov-pay.top"))
        assertTrue(SmsContentAnalyzer.isLookalikeHost("fastrak.gov-toll.com"))
        assertTrue(SmsContentAnalyzer.isLookalikeHost("txtag.gov-renewal.com"))
        assertTrue(SmsContentAnalyzer.isLookalikeHost("gov-usps.claim-notice.xyz"))
    }

    @Test
    fun `real brand domains are not flagged as lookalikes`() {
        assertFalse(SmsContentAnalyzer.isLookalikeHost("usps.com"))
        assertFalse(SmsContentAnalyzer.isLookalikeHost("tracking.usps.com"))
        assertFalse(SmsContentAnalyzer.isLookalikeHost("sunpass.com"))
        assertFalse(SmsContentAnalyzer.isLookalikeHost("bayareafastrak.org"))
        assertFalse(SmsContentAnalyzer.isLookalikeHost("txtag.org"))
    }

    @Test
    fun `hosts without gov-like labels are not flagged`() {
        assertFalse(SmsContentAnalyzer.isLookalikeHost("usps-tracking.com"))
        assertFalse(SmsContentAnalyzer.isLookalikeHost("ezpass.claim.com"))
    }

    @Test
    fun `lookalike host scores as phishing in analyze`() {
        val result = SmsContentAnalyzer.analyze("Your toll is unpaid. Pay now: https://ezpass.gov-pay.xyz/pay")
        assertTrue(result.reasons.contains("lookalike_host"))
        assertTrue(result.score >= 45)
    }

    // ── Spanish patterns ────────────────────────────────────────────────

    @Test
    fun `Spanish prize scam is detected`() {
        val result = SmsContentAnalyzer.analyze("Has ganado un premio de 5000 USD. Reclama tu regalo ahora.")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `Spanish account lock scam is detected`() {
        val result = SmsContentAnalyzer.analyze("Su cuenta ha sido suspendida. Verifica tu identidad inmediatamente.")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `Spanish package scam is detected`() {
        val result = SmsContentAnalyzer.analyze("Su paquete esta retenido en la aduana. Pague el impuesto para liberar.")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `Spanish bank scam is detected`() {
        val result = SmsContentAnalyzer.analyze("Su tarjeta de credito ha sido bloqueado. Verificar su cuenta ahora.")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `normal Spanish text is not flagged`() {
        assertEquals(0, SmsContentAnalyzer.analyze("Hola, te espero a las 3 para el almuerzo.").score)
        assertEquals(0, SmsContentAnalyzer.analyze("Tu cita con el doctor es a las 10 de la manana.").score)
    }

    // ── Portuguese patterns ─────────────────────────────────────────────

    @Test
    fun `Portuguese prize scam is detected`() {
        val result = SmsContentAnalyzer.analyze("Parabens! Voce ganhou um premio especial. Resgate seu presente agora.")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `Portuguese account lock scam is detected`() {
        val result = SmsContentAnalyzer.analyze("Sua conta foi suspensa. Verificar sua identidade para restaurar.")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `Portuguese package scam is detected`() {
        val result = SmsContentAnalyzer.analyze("Sua encomenda esta retido na alfandega. Pague a taxa para liberar.")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `Portuguese Pix scam is detected`() {
        val result = SmsContentAnalyzer.analyze("Deposito via Pix urgente de R$ 2.500. Confirme agora.")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `normal Portuguese text is not flagged`() {
        assertEquals(0, SmsContentAnalyzer.analyze("Oi, tudo bem? Vamos nos encontrar amanha?").score)
        assertEquals(0, SmsContentAnalyzer.analyze("Seu pedido foi enviado e chegara em 3 dias.").score)
    }

    @Test
    fun `a Portuguese purchase you never made that says to call is flagged, and its number is kept`() {
        val brazil = ListNumberPlan("BR", "55", "0", listOf(10, 11))
        val portugal = ListNumberPlan("PT", "351", "", listOf(9))
        listOf(
            Triple("Registamos um debito direto 630,50 EUR na Worten-mobile 2026-12-11 contacte nossa linha de apoio 304-555-019 caso nao reconheca.", portugal, "+351304555019"),
            Triple("O seu cartão foi adicionado a uma carteira digital. Caso não reconheça esta operação, contacte-nos em: 304555019", portugal, "+351304555019"),
            Triple("Compra em analise hoje pelo APP no valor de R$4.899,99 Para cancelar ou obter mais informacoes ligue: 08005550199", brazil, "+558005550199"),
            Triple("PIX AGENDADO no valor de R$ 3.670,44 pelo seu celular. Caso nao reconheca contate nossa central 0800 555 0199", brazil, "+558005550199"),
        ).forEach { (body, plan, line) ->
            val result = SmsContentAnalyzer.analyze(body)
            assertTrue("$body ${result.score}", result.score >= 50)
            assertTrue("$body ${result.reasons}", "call_lure" in result.reasons)
            assertEquals(body, listOf(line), SmsContentAnalyzer.extractCallbackNumbers(body, nanpHome = false) { plan.toInternational(it) })
        }
    }

    @Test
    fun `a Portuguese receipt or bank alert with real details is not a call lure`() {
        listOf(
            "Compra aprovada de R$ 58,90 no cartão final 4821. Não reconhece? Ligue 4004 0001.",
            "Compra aprovada de R$ 1.958,90 no cartão final 4821. Dúvidas ou cancelamento, ligue 0800 555 0199.",
            "Sua compra foi aprovada e chega amanhã. Dúvidas? Ligue 0800 555 0199.",
            "Pagamento de R$ 89,90 confirmado. Dúvidas? Ligue 0800 555 0199.",
            "Para cancelar a sua consulta de terça, ligue 21 3555 0199.",
        ).forEach { assertFalse(it, "call_lure" in SmsContentAnalyzer.analyze(it).reasons) }
    }

    // ── Russian scripts (#75) ───────────────────────────────────────────

    @Test
    fun `a Russian break-in alarm with the scammer's own number is flagged, and its number is kept`() {
        val russia = ListNumberPlan("RU", "7", "8", listOf(10))
        listOf(
            "Зафиксирован вход в личный кабинет Госуслуг с нового устройства (г. Москва). Если это не вы, срочно позвоните по номеру: 8 (916) 555-01-99",
            "ГОСУСЛУГИ: выполнен вход в аккаунт. Не вы? Звоните 8 916 555-01-99",
            "Выгружена справка 2-НДФЛ на портале Госуслуг. Если Вы не запрашивали документ, свяжитесь со специалистом: +79165550199",
            "Ваша карта заблокирована. Инфо по тел. 8 916 555-01-99",
            // Latin look-alikes inside the Russian words.
            "Baшa кaртa зaблoкирoвaнa. Инфo пo тел. 8 916 555-01-99",
        ).forEach { body ->
            val result = SmsContentAnalyzer.analyze(body)
            assertTrue("$body ${result.score} ${result.reasons}", result.score >= 50 && "call_lure" in result.reasons)
            assertEquals(
                body,
                listOf("+79165550199"),
                SmsContentAnalyzer.extractCallbackNumbers(body, nanpHome = false) { russia.toInternational(it) },
            )
        }
    }

    @Test
    fun `Russian SIM, loan, safe account, central bank and parcel scripts are flagged`() {
        listOf(
            "Уважаемый абонент! Срок действия вашего договора связи истекает сегодня. Продлите его в личном кабинете или назовите код из СМС",
            "Истекает срок действия Вашей сим-карты. Для продления перезвоните: 8 916 555 01 99",
            "Заявка на перенос номера к другому оператору принята. Код отмены: 5190",
            "Попытка списания 45 000 руб. Перевод приостановлен. Код отмены операции: 9012",
            "Заявка на кредит на сумму 350 000 руб. одобрена. Код подтверждения: 7741. Если вы не подавали заявку, срочно свяжитесь с поддержкой.",
            "Для сохранности средств переведите их на безопасный счёт по указанию специалиста",
            "Центробанк РФ: зафиксирована попытка несанкционированного доступа к вашим счетам.",
            "Ваша учетная запись Госуслуг заблокирована. Для разблокировки перейдите по ссылке: https://gosuslugi-vhod.example.com/a",
            "Почта России: ваша посылка ожидает уточнения адреса. Подтвердите данные: pochta-dostavka.example.com/x1",
            "Уведомление от ФССП: у вас задолженность. Оплатите во избежание ареста счетов: fssp-oplata.example.net",
        ).forEach {
            val result = SmsContentAnalyzer.analyze(it)
            assertTrue("$it ${result.score} ${result.reasons}", result.score >= 50 && "scam_wording" in result.reasons)
            assertFalse("$it isn't a code to let through", SmsContentAnalyzer.isVerificationMessage(it))
        }
    }

    @Test
    fun `what Russian banks, carriers, shops and families really send stays clean`() {
        listOf(
            "Код подтверждения для входа на Госуслуги: 482910. Никому не сообщайте этот код.",
            "Госуслуги: выполнен вход 02.01.2027 в 10:20. Если это не вы, смените пароль на gosuslugi.ru или позвоните 8 800 100-70-10",
            "Вход в приложение банка с нового устройства. Если это не вы, позвоните 900.",
            "Операция приостановлена. Если вы не совершали перевод, позвоните 8 800 555-01-99",
            "Карта *4821 заблокирована. Подробнее по тел. 8 916 555-01-99",
            "Личный кабинет заблокирован за неуплату. Пополните баланс, вопросы: 8 916 555-01-99",
            "Осторожно, мошенники! Они пишут, что срок действия договора связи истекает, и просят продлить его по коду.",
            "Банк никогда не просит перевести деньги на безопасный счет. Положите трубку.",
            "ФНС: у вас есть задолженность по налогам. Оплатить можно в личном кабинете lkfl2.nalog.ru",
            "Срок действия вашего полиса ОСАГО истекает 12.01. Продлите его или позвоните 8 916 555-01-99",
            "Уважаемый абонент! Истекает срок поверки счетчика воды. Запишитесь по тел. 8 916 555-01-99",
            "Для получения заказа назовите код 4821. Пункт выдачи: ул. Ленина, 5",
            "Ваш кредит одобрен. Если вы не подавали заявку, срочно позвоните 900.",
            "Мам, я карту потеряла, перезвони мне на 8 916 555-01-99",
        ).forEach {
            val result = SmsContentAnalyzer.analyze(it)
            assertTrue("$it ${result.score} ${result.reasons}", result.score < 25)
        }
    }

    @Test
    fun `a real Russian one-time code is let through, a promo or a pickup code isn't`() {
        listOf(
            "Код подтверждения для входа на Госуслуги: 482910. Никому не сообщайте этот код.",
            "482913 — код для входа в приложение банка. Никому его не говорите.",
            "Ваш проверочный код 4829",
            "Одноразовый пароль: 482913",
        ).forEach { assertTrue(it, SmsContentAnalyzer.isVerificationMessage(it)) }
        listOf(
            "Код 2027 для входа на закрытую распродажу, скидка 50%",
            "Для получения заказа назовите код 4821",
            "Не сообщайте никому пароль от почты.",
        ).forEach { assertFalse(it, SmsContentAnalyzer.isVerificationMessage(it)) }
    }

    @Test
    fun `a Russian order or contract number isn't a line to call`() {
        val russia = ListNumberPlan("RU", "7", "8", listOf(10))
        listOf("Позвоните нам по договору 4955550199", "Свяжитесь с курьером, заказ 4955550199").forEach { body ->
            assertEquals(body, emptyList<String>(), SmsContentAnalyzer.extractCallbackNumbers(body, nanpHome = false) { russia.toInternational(it) })
        }
    }

    // ── Turkish call-the-law-office texts ───────────────────────────────

    @Test
    fun `a Turkish law office that wants a call about your file is flagged`() {
        listOf(
            "Sayın Ali Veli, adınıza açılan icra dosyasında tanınan süre bugün doluyor. Ak Hukuk Bürosu: 0212 555 01 99",
            "Hakkınızdaki soruşturma dosyası karar aşamasına geldi. Zarar görmemek için bizi arayın 0850 555 01 99",
            "E-tebligatınızın yasal süresi dolmuştur, hemen irtibata geçiniz. Av. Yılmaz 0312 555 01 99",
            "UZLAŞMA DOSYANIZDA SON GÜN. HACİZ İŞLEMİ BAŞLATILMADAN ARAYIN: 0212 555 01 99",
            "Ceza dosyaniz isleme alindi, magdur olmamak icin ulasin. Demir Hukuk 0216 555 01 99",
        ).forEach {
            val result = SmsContentAnalyzer.analyze(it)
            assertTrue("$it ${result.score} ${result.reasons}", result.score >= 50)
            assertTrue("$it ${result.reasons}", "call_lure" in result.reasons)
        }
    }

    @Test
    fun `Turkish court, bank and courier notices stay clean`() {
        listOf(
            "UYAP: 2026/412 Esas sayılı dosyanızın duruşması 12.02.2027 günü saat 10:30'da yapılacaktır.",
            "Arabuluculuk Bürosu: 2026/1234 numaralı dosyanız için arabulucu atandı. Görüşmek için arayın: 0212 555 01 99",
            "Adınıza gelen tebligat muhtarlığa bırakıldı. Teslim almak için PTT şubesine başvurunuz.",
            "Kredi kartı borcunuzun son ödeme günü 15 Ocak. Bilgi için 0850 555 01 99.",
            "Kargonuz dağıtıma çıktı. Evde yoksanız bizi arayın: 0850 555 01 99",
        ).forEach {
            val result = SmsContentAnalyzer.analyze(it)
            assertTrue("$it ${result.score} ${result.reasons}", result.score < 25)
        }
    }

    // ── Texts that ask for a remote-control app ─────────────────────────

    @Test
    fun `a text asking for a remote-control app is flagged`() {
        listOf(
            "Your bank account needs a security check. Install AnyDesk so our agent can help you.",
            "Please download HopToDesk and keep the phone near you.",
            "Instale o aplicativo Supremo para o técnico proteger sua conta.",
            "Para proteger su cuenta descargue la app Supremo",
            "Scarica GetScreen.me e resta in linea",
            "Me envia o código do AnyDesk que aparece na tela",
            "Hesabınızı korumak için AnyDesk uygulamasını yükleyin",
            "请安装AnyDesk，客服会帮您处理",
        ).forEach {
            val result = SmsContentAnalyzer.analyze(it)
            assertTrue("$it ${result.reasons}", "remote_app" in result.reasons)
            assertTrue("$it ${result.score}", result.score >= 25)
        }
        assertTrue(
            "on its own it stays under the default bar",
            SmsContentAnalyzer.analyze("Install AnyDesk when you're home and I'll fix your phone, love Dana").score < 50,
        )
    }

    @Test
    fun `a bank's warning about remote-control apps, and a supreme court, are not`() {
        listOf(
            "Maple Bank: we'll never ask you to install AnyDesk or TeamViewer. Hang up if a caller does.",
            "Seu banco nunca pede para instalar o AnyDesk.",
            "Nunca le pediremos que instale apps como TeamViewer.",
            "Bankanız sizden asla AnyDesk yüklemenizi istemez.",
            "O Supremo Tribunal Federal decidiu hoje sobre a instalação do novo sistema.",
            "El Supremo anula la instalación de la antena en el edificio.",
            "Download the new screen protector guide, it's on the get screen page.",
            "TeamViewer meeting moved to Tuesday.",
        ).forEach { assertFalse(it, "remote_app" in SmsContentAnalyzer.analyze(it).reasons) }
    }

    // ── Italian patterns ────────────────────────────────────────────────

    @Test
    fun `Italian prize scam is detected`() {
        val result = SmsContentAnalyzer.analyze("Congratulazioni! Hai vinto un premio di 1000 EUR. Riscuoti il tuo regalo.")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `Italian account lock scam is detected`() {
        val result = SmsContentAnalyzer.analyze("Il tuo conto e stato sospeso. Verifica la tua identita per riattivarlo.")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `Italian package scam is detected`() {
        val result = SmsContentAnalyzer.analyze("Il tuo pacco e stato trattenuto alla dogana. Paga la tassa di sdoganamento.")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `Italian bank scam is detected`() {
        val result = SmsContentAnalyzer.analyze("La tua carta di credito e stata bloccato. Verificare il tuo conto.")
        assertTrue(result.reasons.contains("spam_keywords"))
    }

    @Test
    fun `normal Italian text is not flagged`() {
        assertEquals(0, SmsContentAnalyzer.analyze("Ciao, ci vediamo alle 15 per il pranzo.").score)
        assertEquals(0, SmsContentAnalyzer.analyze("Il tuo appuntamento dal medico e alle 10.").score)
    }

    // ── Gender agreement and look-alike legitimate texts ────────────────
    // A card (tarjeta, carta) and a parcel (encomenda, spedizione) are
    // feminine, so the scam says bloqueada, bloccata, retida, trattenuta.

    @Test
    fun `feminine blocked and held forms are detected`() {
        listOf(
            "Su tarjeta ha sido bloqueada por seguridad. Llame hoy mismo.",
            "Sua encomenda está retida na alfândega. Pague a taxa para liberar.",
            "La tua carta è stata bloccata per motivi di sicurezza.",
            "La spedizione è stata trattenuta in dogana. Paga le spese per riceverla.",
        ).forEach { body ->
            assertTrue(body, SmsContentAnalyzer.analyze(body).reasons.contains("spam_keywords"))
        }
    }

    @Test
    fun `payment wording still flags a pending parcel`() {
        listOf(
            "Su envío está pendiente de pago. Abone las tasas hoy.",
            "Sua encomenda está pendente de pagamento da taxa de importação.",
            "Parabéns! Você foi sorteado para receber um prêmio.",
        ).forEach { body ->
            assertTrue(body, SmsContentAnalyzer.analyze(body).reasons.contains("spam_keywords"))
        }
    }

    @Test
    fun `ordinary delivery birthday and insurance texts are not spam keywords`() {
        listOf(
            "Su paquete está pendiente de entrega. El repartidor pasará mañana.",
            "Sua entrega está pendente: o entregador tentará novamente amanhã.",
            "Parabéns pelo seu aniversário! Aproveite 10% de desconto na loja.",
            "Il premio della tua polizza auto scade il 15. Puoi pagarlo dall'app.",
        ).forEach { body ->
            assertFalse(body, SmsContentAnalyzer.analyze(body).reasons.contains("spam_keywords"))
        }
    }

    @Test
    fun `formal Spanish wins and selections count only with a prize`() {
        listOf(
            "Su candidatura ha sido seleccionada para la segunda fase del proceso.",
            "Enhorabuena, ha ganado 50 puntos en su tarjeta de cliente.",
            "El Real Madrid ha ganado 2-1 al Sevilla en el último minuto.",
        ).forEach { body ->
            assertFalse(body, SmsContentAnalyzer.analyze(body).reasons.contains("spam_keywords"))
        }
        listOf(
            "Enhorabuena, le ha tocado un premio de 500 EUR. Llame hoy para recibirlo.",
            "Usted ha ganado un iPhone 15. Confirme sus datos para el envío.",
            "Ha sido seleccionado para recibir un cheque de 300 euros.",
        ).forEach { body ->
            assertTrue(body, SmsContentAnalyzer.analyze(body).reasons.contains("spam_keywords"))
        }
    }

    @Test
    fun `informal Spanish wins count only with a prize or an amount`() {
        listOf(
            "Te ha tocado el turno de noche del sábado. Avísame si quieres cambiarlo.",
            "¡Has ganado 50 puntos en tu tarjeta! Consulta tu saldo en la app.",
            "Ganaste el partido de pádel, enhorabuena.",
        ).forEach { body ->
            assertFalse(body, SmsContentAnalyzer.analyze(body).reasons.contains("spam_keywords"))
        }
        listOf(
            "¡Te ha tocado la lotería! Llama hoy para cobrarla.",
            "Ganaste 500 euros en nuestro sorteo semanal.",
            "Has ganado un viaje a Cancún para dos personas.",
        ).forEach { body ->
            assertTrue(body, SmsContentAnalyzer.analyze(body).reasons.contains("spam_keywords"))
        }
    }

    @Test
    fun `an Italian premium waiting for payment is not a prize`() {
        assertFalse(SmsContentAnalyzer.analyze("Il premio è in attesa di pagamento. Puoi saldarlo dall'app.").reasons.contains("spam_keywords"))
        assertTrue(SmsContentAnalyzer.analyze("Il tuo premio è in attesa di essere ritirato. Rispondi entro oggi.").reasons.contains("spam_keywords"))
    }

    @Test
    fun `an Italian prize without a link is still a prize scam`() {
        listOf(
            "Il tuo premio ti aspetta! Ritiralo entro oggi.",
            "Hai un premio da ritirare: rispondi con il tuo nome e indirizzo.",
        ).forEach { body ->
            assertTrue(body, SmsContentAnalyzer.analyze(body).reasons.contains("spam_keywords"))
        }
    }

    // ── Work-from-home job offers ───────────────────────────────────────

    @Test
    fun `work-from-home job offers are detected in four languages`() {
        listOf(
            "Make \$250 per day working from home, no experience needed. Message us to apply.",
            "Get paid 40 USD hourly for liking videos on your phone at home.",
            "Gana 200 euros al día desde casa dando me gusta a vídeos. Escríbenos por WhatsApp.",
            "Trabajo desde casa: ganarás 300 euros diarios con tu móvil.",
            "Ganhe R$ 300 por dia em casa assistindo vídeos. Chame no WhatsApp.",
            "Guadagna 150 euro al giorno da casa mettendo like ai video.",
            "Earn \$300 a day just by liking YouTube videos.",
            "Earn \$300 a day from the comfort of your home.",
            "Start earning \$300 a day working from home.",
            "We pay \$300 per day for liking videos from home.",
            "Gana 300 € al día desde tu celular.",
            "Estoy ganando 300 euros al día desde casa, escríbeme.",
            "Guadagna 15 €/h da casa.",
            "Gana 20 euros la hora desde casa.",
        ).forEach { body ->
            assertTrue(body, SmsContentAnalyzer.analyze(body).reasons.contains("spam_keywords"))
        }
    }

    @Test
    fun `a no-break space before the currency matches the same way on every engine`() {
        // Formatted amounts often carry U+00A0. Android's ICU \s matches it and
        // the JVM's doesn't, so the pattern spells the space out itself.
        val body = "Guadagna 300" + Char(0x00A0) + "€ al giorno da casa."

        assertTrue(SmsContentAnalyzer.analyze(body).reasons.contains("spam_keywords"))
    }

    @Test
    fun `a job offer with a shortened link is blocked at the default setting`() {
        val result = SmsContentAnalyzer.analyze("Earn \$300 a day from home, apply here: https://bit.ly/jobs")

        assertTrue(result.reasons.contains("spam_keywords"))
        assertTrue("default SMS threshold is 50", result.score >= 50)
    }

    @Test
    fun `a pay rate or home work alone is not a job offer scam`() {
        listOf(
            // A rate with no home work: an employer's shift and pay notices.
            "Shift update: you'll earn 18 USD an hour for Sunday shifts at the store from next month.",
            "A partir de octubre ganará 12 EUR por hora en el turno de noche.",
            // Home or remote work with no pay rate.
            "The office is closed tomorrow for maintenance, so please work from home.",
            "Hoy estoy en casa, llámame cuando salgas del trabajo.",
            "Chego em casa por volta das 19h, pode ir jantando.",
            "Domani lavoro da casa, ci sentiamo per telefono.",
            // A discount per day is not pay.
            "Ganhe 10% de desconto por dia de compra. Aproveite em casa!",
            // Part-time work with an hourly rate is an ordinary job.
            "HR update: starting Oct 1, all part-time associates will earn \$16 an hour.",
            // Cleaning houses, not working from home.
            "Limpieza de casas en Madrid: ganará 12 euros por hora, llame al despacho.",
            "Vaga de faxina em casas de família: ganhar R$ 150 por dia, fale com a agência.",
            // "per ora" is "for now", and a cashback or bonus amount isn't pay.
            "Ricevi 50 euro di bonus: per ora l'offerta vale solo da casa.",
            "Ganhe R$ 10 de cashback por semana sem sair de casa!",
        ).forEach { body ->
            assertFalse(body, SmsContentAnalyzer.analyze(body).reasons.contains("spam_keywords"))
        }
    }

    @Test
    fun `a staffing text with a pay rate stays under the default block threshold`() {
        // Its reply and opt-out lines add 30 once any pattern matches, so a
        // job-offer hit on the pay rate would push it to 55, a block by default.
        val result =
            SmsContentAnalyzer.analyze(
                "Hi, this is Dana from Acme Staffing. Part-time front desk role in Tampa, you'd make \$17/hr. " +
                    "Reply YES if interested. Reply STOP to opt out.",
            )

        assertTrue(result.score.toString(), result.score < 50)
    }

    @Test
    fun `answer and opt-out wording alone stays under the aggressive bar when the text names its sender`() {
        listOf(
            "Lakeside Family Clinic: your visit is Tue at 3:40 PM. Reply Y to confirm or N to cancel. Reply STOP to opt out.",
            "Main Street Pharmacy: your refill is ready for pickup. Text STOP to unsubscribe, HELP for help.",
            "Corner Market: your order is out for delivery. Reply STOP to opt out.",
            "Rosa's Kitchen: thanks for visiting! Reply 1 if you loved it, 2 if not. Reply STOP to unsubscribe.",
            "Maple Elementary: text YES to get school closing alerts. Msg & data rates may apply.",
            "Hi Sam, this is Dana from Maple Street Dental. Your cleaning is Tuesday at 3. Reply STOP to opt out.",
        ).forEach { body ->
            val result = SmsContentAnalyzer.analyze(body, firstContact = true)
            assertTrue("$body scored ${result.score} ${result.reasons}", result.score < 25)
            assertFalse(body, "spam_keywords" in result.reasons)
        }
    }

    @Test
    fun `a footer on a text that doesn't say who sent it still counts`() {
        // Scams paste the footer onto a chatty opener.
        val opener = SmsContentAnalyzer.analyze("Hey Sam, are you free Saturday? Can we grab coffee? Reply STOP to unsubscribe.")
        assertEquals(40, opener.score)
        assertEquals(listOf("spam_keywords"), opener.reasons)
        // A greeting or a link before the colon doesn't name anyone.
        assertEquals(40, SmsContentAnalyzer.analyze("Hello: are you free this weekend? Reply STOP to unsubscribe.").score)
        assertEquals(40, SmsContentAnalyzer.analyze("Dear customer: we miss you. Reply STOP to unsubscribe.").score)
        assertEquals(25, SmsContentAnalyzer.analyze("unsubscribe").score)
    }

    @Test
    fun `a backslash ends a link's host the way a browser reads it`() {
        SmsContentAnalyzer.updateSpamDomains(listOf("evil.com"))
        try {
            assertTrue(SmsContentAnalyzer.isKnownSpamDomainUrl("https://evil.com\\@paypal.com/login"))
            assertTrue(SmsContentAnalyzer.isKnownSpamDomainUrl("https://evil.com\\login"))
        } finally {
            SmsContentAnalyzer.updateSpamDomains(emptyList())
        }
    }

    @Test
    fun `answer and opt-out wording still adds weight to a lure`() {
        val lure = "Final notice: your vehicle warranty is about to lapse."
        val alone = SmsContentAnalyzer.analyze(lure)
        val footed = SmsContentAnalyzer.analyze("$lure Reply YES to renew. Reply STOP to opt out.")

        assertEquals(25, alone.score)
        // Two more pattern hits at 15 each, enough to block by default.
        assertEquals(55, footed.score)
        assertEquals(listOf("spam_keywords"), footed.reasons)
    }

    @Test
    fun `any other signal brings a named sender's footer back`() {
        // A brand name up front doesn't make a link or a callback lure safe.
        listOf(
            "USPS: your parcel is on hold. Reschedule at https://usps-parcel.top/r" to 85,
            "Lakeside Clinic: confirm your visit at https://bit.ly/3xYz" to 75,
            "CVS: YOUR PRESCRIPTION IS READY FOR PICKUP TODAY" to 55,
            "Lakeside Clinic: call 800-555-0100 about your visit." to 50,
        ).forEach { (lure, expected) ->
            val footed = SmsContentAnalyzer.analyze("$lure Reply STOP to opt out.")
            assertEquals(lure, expected, footed.score)
            assertTrue(lure, "spam_keywords" in footed.reasons)
        }
    }

    @Test
    fun `a time, a link or a notice word before a colon doesn't name a sender`() {
        listOf(
            "Are you free Saturday at 3:30? Reply STOP to unsubscribe.",
            // Capitalized and short, but the colon sits inside a time.
            "Saturday 3:30 works for me? Reply STOP to unsubscribe.",
            "Meet me at 5:30 by the fountain. Reply STOP to unsubscribe.",
            "Look at these pics https://photos.example.com/abc Reply STOP to unsubscribe.",
            "tel:8005551234 is our new line. Reply STOP to opt out.",
            "Valued customer: we miss you. Reply STOP to unsubscribe.",
            "Valued Customer: we miss you. Reply STOP to unsubscribe.",
            "Hiya: long time no see! Reply STOP to unsubscribe.",
            "Greetings: we have news for you. Reply STOP to unsubscribe.",
            "Quick question: are you free this week? Reply STOP to unsubscribe.",
            "Hi Sam: are you free this week? Reply STOP to unsubscribe.",
            "[1/2] Hey, are you free? Reply STOP to unsubscribe.",
            // A sentence isn't a name: lowercase words, or more than five.
            "are you around tonight: text me back. Reply STOP to unsubscribe.",
            "We Want You Back At The Gym: Reply STOP to unsubscribe.",
        ).forEach { body ->
            assertEquals(body, 40, SmsContentAnalyzer.analyze(body).score)
        }
        assertEquals(25, SmsContentAnalyzer.analyze("Alert: your parcel is waiting. Reply Y to confirm.").score)
        assertEquals(25, SmsContentAnalyzer.analyze("Notice: your package is at the depot. Reply 1 for help.").score)
    }

    @Test
    fun `a business named with digits, connectors or brackets is a sender`() {
        listOf(
            "7-Eleven: your order is ready for pickup. Reply STOP to opt out.",
            "24 Hour Fitness: your class starts at 6 PM. Reply STOP to opt out.",
            "Smith & Sons Plumbing: we're on our way. Reply STOP to opt out.",
            "[Lakeside Clinic] Your visit is tomorrow at 9:00. Reply Y to confirm.",
        ).forEach { body ->
            assertEquals(body, 0, SmsContentAnalyzer.analyze(body).score)
        }
    }

    @Test
    fun `a long run of spaces can't stall the sender check`() {
        // The first version of the "this is Dana from" rule let spaces sit
        // inside and around the name, and 16,000 of them took over a minute.
        listOf(
            "this is" + " ".repeat(16_000) + "x",
            "this is Dana" + " ".repeat(16_000) + "from",
            "this is " + "a ".repeat(8_000),
            "[" + " ".repeat(16_000),
            "Lakeside" + " ".repeat(16_000) + ":",
        ).forEach { body ->
            val started = System.nanoTime()
            SmsContentAnalyzer.analyze(body)
            val millis = (System.nanoTime() - started) / 1_000_000
            assertTrue("${body.take(12).trim()}... took $millis ms", millis < 2_000)
        }
    }

    @Test
    fun `interview and payslip texts stay clean`() {
        listOf(
            "Reminder: your job interview is tomorrow at 10:00 at our Main Street office. Please bring a photo ID.",
            "Your payslip for September is now available in the employee portal.",
            "Recordatorio: su entrevista de trabajo es mañana a las 10:00 en nuestras oficinas.",
            "Seu holerite de setembro já está disponível no portal do colaborador.",
            "La tua busta paga di settembre è disponibile nel portale dipendenti.",
        ).forEach { body ->
            assertEquals(body, 0, SmsContentAnalyzer.analyze(body).score)
        }
    }

    @Test
    fun `you won't is not you won`() {
        listOf(
            "You won't believe how long the queue was at the post office",
            "Don't fret. I'll send them to you. You wont get them til like march.",
            "Congrats on the new job, you won't regret it",
            "Ha, you won${Char(0x2019)}t feel bad when I take you out to dinner",
            "If you won't be home by 6 I'll leave the key under the mat",
            "Congrats! You won't regret it, confirm the time when you can",
            "You won't believe the cash I found in my old coat",
        ).forEach { body ->
            assertEquals(body, 0, SmsContentAnalyzer.analyze(body).score)
        }
        listOf(
            "You won a free iPhone! Claim your prize at https://prize-desk.example.invalid/a1",
            "Congratulations! You have won a cash prize. Tap https://claim.example.invalid/a1 to claim",
            "You've won tickets to the final. Reply YES to claim them",
            "Congrats, you won! Tap https://claim.example.invalid/a1 to claim",
        ).forEach { body ->
            assertTrue(body, SmsContentAnalyzer.analyze(body).reasons.contains("spam_keywords"))
        }
    }

    @Test
    fun `ticket, court and recall lures need a link or a push to pay, so a friend's ticket stays clean`() {
        listOf(
            "You have an unpaid parking ticket. Pay online at https://citypay.example.com/ticket",
            "Court hearing set for your traffic violation. Scan the QR code to pay the fine before 12 May.",
            "Your car seat has been recalled. Claim your refund now: https://recall-refund.example.com",
            "Tiene una multa de tráfico pendiente. Evite el recargo en https://multas.example.com",
            "Você possui multa de trânsito em aberto. Regularize em https://multas.example.com",
            "Vous avez une contravention à payer. Réglez-la via : https://amendes.example.com",
        ).forEach { lure -> assertTrue(lure, "spam_keywords" in SmsContentAnalyzer.analyze(lure).reasons) }
        listOf(
            "Got a parking ticket outside the gym, ugh. Have to pay it by Friday",
            "Reminder: your court date is Tuesday at 9am, Courtroom 4. Bring your summons.",
            "The library recalled my book, can you drop it off for me?",
            "J'ai pris une amende en sortant du parking, quelle journée",
        ).forEach { clean -> assertEquals(clean, 0, SmsContentAnalyzer.analyze(clean).score) }
    }

    @Test
    fun `a blocked account lure needs a link, and a broken phone needs a new number`() {
        listOf(
            "BMO has suspended your account for security reasons. Visit : https://bmo-secure.example.invalid/a1 to reactivate",
            "We have detected an issue and blocked your Internet Banking. Please visit https://nab-secure.example.invalid/a1 to confirm your details",
            "Please review and update your account to avoid suspension",
            "Hallo Mama, mein Handy ist kaputt. Das ist meine neue Nummer, schreib mir auf WhatsApp",
            "Dear customer your SIM documents has been pending, your service will stop soon",
            "Dear customer your bank account has been locked, please call customer care immediately",
        ).forEach { body ->
            assertTrue(body, SmsContentAnalyzer.analyze(body).score > 0)
        }
        listOf(
            "We blocked a suspicious sign-in attempt on your account. No action is needed.",
            "Please update your card on file to avoid an interruption to your gym membership.",
            "Die Waschmaschine ist kaputt, der Techniker kommt morgen frueh.",
            "Mein Handy ist kaputt, ich bin bis Freitag nur per E-Mail erreichbar.",
            "Dear customer, your new SIM is active and your documents were approved.",
            "Dear customer, your order is on its way. Please call customer care if you have any questions.",
        ).forEach { body ->
            assertEquals(body, 0, SmsContentAnalyzer.analyze(body).score)
        }
    }
}
