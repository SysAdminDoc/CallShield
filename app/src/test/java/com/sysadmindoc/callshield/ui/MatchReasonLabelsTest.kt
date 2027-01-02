package com.sysadmindoc.callshield.ui

import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MatchReasonLabelsTest {
    @Test
    fun `every production checker has a dedicated localized label`() {
        val productionCheckerNames =
            listOf(
                "manual_whitelist",
                "contact_whitelist",
                "contacts_only",
                "stir_shaken_trusted",
                "stir_shaken_failed",
                "temporary_allow",
                "system_block_list",
                "user_blocklist",
                "database",
                "db_prefix_expansion",
                "prefix",
                "regulatory_prefix",
                "regulatory_allow",
                "wildcard",
                "hash_wildcard",
                "recently_dialed",
                "answered_caller",
                "emergency_callback",
                "repeated_urgent",
                "caller_name",
                "region_block",
                "international",
                "campaign_recorder",
                "time_block",
                "frequency",
                "heuristic",
                "campaign_burst",
                "ml_scorer",
                "meeting_mode",
                "sms_context",
                "sms_burst",
                "keyword",
                "sms_content",
                "push_alert",
            )

        productionCheckerNames.forEach { name ->
            assertNotEquals(name, R.string.lookup_checker_other, pipelineCheckerLabelRes(name))
        }
    }

    @Test
    fun `unknown checker uses a neutral label rather than exposing its token`() {
        assertEquals(R.string.lookup_checker_other, pipelineCheckerLabelRes("experimental_checker_v2"))
    }

    @Test
    fun `all spam types produced by the checker chain have labels`() {
        val productionTypes =
            listOf(
                "spam",
                "robocall",
                "spoofed",
                "user_blocked",
                "caller_name",
                "out_of_region",
                "international",
                "premium_scam",
                "wangiri_scam",
                "sms_spam",
                "phishing",
                "suspicious",
            )

        productionTypes.forEach { type ->
            assertNotEquals(type, null, spamTypeLabelRes(type))
        }
    }

    @Test
    fun `type mapping is case and whitespace tolerant`() {
        assertEquals(R.string.spam_type_robocall, spamTypeLabelRes("  ROBOCALL "))
    }

    @Test
    fun `every persisted reason has a plain spoken sentence`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val jargon = listOf("attestation", "stir", "shaken", "rcs", "heuristic", " ml ", "layer")

        BlockReasonCode.entries.forEach { reasonCode ->
            val sentence = context.getString(blockReasonAccessibilityLabelRes(reasonCode))
            assertTrue(reasonCode.wireValue, sentence.endsWith('.'))
            assertFalse(
                "${reasonCode.wireValue}: $sentence",
                jargon.any { token -> sentence.lowercase().contains(token) },
            )
        }
    }

    @Test
    fun `only a reason that lets something through is read as allowed`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val allows =
            setOf(
                BlockReasonCode.EMERGENCY_FLOOR,
                BlockReasonCode.OTP_FLOOR,
                BlockReasonCode.EMERGENCY_CONTACT,
                BlockReasonCode.MANUAL_WHITELIST,
                BlockReasonCode.CONTACT_WHITELIST,
                BlockReasonCode.STIR_SHAKEN_TRUSTED,
                BlockReasonCode.TEMPORARY_ALLOW,
                BlockReasonCode.EXPECTING_CALL,
                BlockReasonCode.PUSH_ALERT,
                BlockReasonCode.REGULATORY_ALLOW,
                BlockReasonCode.RECENTLY_DIALED,
                BlockReasonCode.ANSWERED_CALLER,
                BlockReasonCode.EMERGENCY_CALLBACK,
                BlockReasonCode.REPEATED_URGENT,
                BlockReasonCode.SMS_CONTEXT,
                BlockReasonCode.PIPELINE_DIAGNOSTIC,
            )

        val read = BlockReasonCode.entries.filter { "allowed" in context.getString(blockReasonAccessibilityLabelRes(it)) }

        assertEquals(allows, read.toSet())
        assertNotEquals(
            blockReasonAccessibilityLabelRes(BlockReasonCode.PREFIX),
            blockReasonAccessibilityLabelRes(BlockReasonCode.REGION_BLOCK),
        )
    }

    @Test
    fun `a text row never says the text was blocked`() {
        // A text still reaches the messaging app, so its row is flagged. TalkBack
        // read "This item was blocked because it is in the spam database".
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val blocked = Regex("""\bblocked\b""", RegexOption.IGNORE_CASE)

        BlockReasonCode.entries.forEach { reasonCode ->
            val sentence = context.getString(blockReasonAccessibilityLabelRes(reasonCode, isCall = false))
            assertFalse("${reasonCode.wireValue}: $sentence", blocked.containsMatchIn(sentence))
            assertTrue(reasonCode.wireValue, sentence.endsWith('.'))
        }
        assertEquals(
            context.getString(blockReasonAccessibilityLabelRes(BlockReasonCode.DATABASE)),
            context.getString(blockReasonAccessibilityLabelRes(BlockReasonCode.DATABASE, isCall = true)),
        )
    }
}
