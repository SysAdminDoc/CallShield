package com.sysadmindoc.callshield.ui.screens.more

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #59: the Protection test's results go on the clipboard as plain text. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class ProtectionTestCopyTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val results =
        listOf(
            TestResult("Spam database", passed = true, detail = "1,204 numbers loaded"),
            TestResult(
                "Call screening",
                passed = false,
                detail = "CallShield isn't the call screening app",
                recoveryHint = "Set CallShield as the call screening app",
            ),
            TestResult(
                "Background sync",
                passed = false,
                detail = "Stopped twice for battery",
                priority = TestPriority.Recommended,
                recoveryHint = "Let CallShield run in the background",
            ),
            TestResult("Caller name", passed = true, detail = "Not available", priority = TestPriority.Informational),
        )

    @Test
    fun `the copied text lists every check, fixes first, with what to do`() {
        val report = protectionTestReport(context, results, deviceLine = "CallShield 9.9.9 on Android 10 (API 29), HUAWEI ELE-L29")

        assertEquals(
            """
            CallShield protection test
            CallShield 9.9.9 on Android 10 (API 29), HUAWEI ELE-L29
            2 of 4 passed

            Action needed
            [Fix] Call screening: CallShield isn't the call screening app
                To fix: Set CallShield as the call screening app
            [Review] Background sync: Stopped twice for battery
                To fix: Let CallShield run in the background

            Working as expected
            [OK] Spam database: 1,204 numbers loaded
            [OK] Caller name: Not available
            """.trimIndent(),
            report,
        )
    }

    @Test
    fun `the device line names the app and Android versions and the phone model only`() {
        val line = protectionTestDeviceLine(context)

        assertEquals(true, line.startsWith("CallShield "))
        assertEquals(true, line.contains("(API 34)"))
        // No phone number or account: only digits from versions and the model.
        assertFalse(Regex("[0-9]{7,}").containsMatchIn(line))
    }

    @Test
    fun `Copy results puts the whole test on the clipboard`() {
        composeRule.setContent { CallShieldTheme { ProtectionTestScreen(runChecks = { results }) } }

        composeRule.onNodeWithText(context.getString(R.string.protection_test_run_all)).performScrollTo().performClick()
        composeRule.waitUntil(WAIT_MS) {
            composeRule.onAllNodes(hasTestTag(PROTECTION_TEST_COPY_TAG)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Copy results").assertExists()
        composeRule.onNodeWithTag(PROTECTION_TEST_COPY_TAG).performScrollTo().performClick()

        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
        assertEquals("CallShield protection test", clip?.description?.label?.toString())
        assertEquals(protectionTestReport(context, results), clip?.getItemAt(0)?.text?.toString())
    }

    private companion object {
        const val WAIT_MS = 20_000L
    }
}
