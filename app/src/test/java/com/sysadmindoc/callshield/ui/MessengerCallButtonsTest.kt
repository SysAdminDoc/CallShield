package com.sysadmindoc.callshield.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Looper
import android.provider.CallLog
import android.telecom.DisconnectCause
import android.telecom.TelecomManager
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.MessengerApp
import com.sysadmindoc.callshield.ui.screens.details.NumberReportActions
import com.sysadmindoc.callshield.ui.screens.recent.RecentCall
import com.sysadmindoc.callshield.ui.screens.recent.RecentCallItem
import com.sysadmindoc.callshield.ui.screens.settings.MESSENGER_SWITCH_TAG_PREFIX
import com.sysadmindoc.callshield.ui.screens.settings.MessengerCallsSheet
import com.sysadmindoc.callshield.ui.screens.settings.messengerSwitches
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * #57: call buttons for WhatsApp, Telegram and MAX beside Call on a number's
 * page, in Recent and after a call. Call stays first unless the number is
 * set to call in a messenger, and a button that can't open says so.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class MessengerCallButtonsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val application = context as Application
    private val whatsapp = MessengerCallOption(MessengerApp.WHATSAPP, "WhatsApp", null)
    private val telegram = MessengerCallOption(MessengerApp.TELEGRAM, "Telegram", null)
    private val taps = mutableListOf<String>()

    @Test
    fun `buttons list the installed apps that are switched on, with the phone's labels`() {
        install(WHATSAPP, "WhatsApp")
        install(TELEGRAM, "Telegram")

        assertEquals(listOf("WhatsApp", "Telegram"), messengerCallOptions(context.packageManager, emptySet()).map { it.label })
        assertEquals(listOf(MessengerApp.WHATSAPP), messengerCallOptions(context.packageManager, setOf(TELEGRAM)).map { it.app })
        assertEquals(listOf(telegram, whatsapp), listOf(whatsapp, telegram).preferredFirst(TELEGRAM))
        assertEquals(listOf(whatsapp, telegram), listOf(whatsapp, telegram).preferredFirst(MAX))
    }

    @Test
    fun `Telegram from its own site is the same app under another package name`() {
        install("$TELEGRAM.web", "Telegram")

        assertEquals(listOf(MessengerApp.TELEGRAM), messengerCallOptions(context.packageManager, emptySet()).map { it.app })
        assertEquals(listOf(MessengerApp.TELEGRAM), messengerSwitches(context.packageManager).filter { it.installed }.map { it.app })
        assertTrue(startCall(MessengerApp.TELEGRAM, "Telegram"))
        assertEquals("$TELEGRAM.web", shadowOf(application).nextStartedActivity.`package`)
    }

    @Test
    fun `without contacts access a WhatsApp button opens a chat with the number`() {
        val started = startCall(MessengerApp.WHATSAPP, "WhatsApp")

        assertTrue(started)
        val intent = shadowOf(application).nextStartedActivity
        assertEquals("https://wa.me/12125550123", intent.dataString)
        assertEquals(WHATSAPP, intent.`package`)
        assertNull(ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `a button whose app won't open says so`() {
        shadowOf(application).checkActivities(true)

        val started = startCall(MessengerApp.TELEGRAM, "Telegram")

        assertFalse(started)
        assertEquals("Couldn't open Telegram.", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `MAX that isn't there says so instead of opening nothing`() {
        val started = startCall(MessengerApp.MAX, "MAX")

        assertFalse(started)
        assertNull(shadowOf(application).nextStartedActivity)
        assertEquals("Couldn't open MAX.", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `the number page keeps Call first until a messenger is chosen for the number`() {
        var preferred by mutableStateOf<String?>(null)
        val chosen = mutableListOf<String?>()
        composeRule.setContent {
            CallShieldTheme {
                Column {
                    NumberReportActions(
                        note = null,
                        onReport = {},
                        onCall = { taps += "call" },
                        onReportOnGitHub = {},
                        messengers = listOf(whatsapp, telegram),
                        preferredMessenger = preferred,
                        onMessengerCall = { taps += it.label },
                        onChooseDefault = { chosen += it },
                    )
                }
            }
        }
        assertTrue(before(composeRule.onNodeWithText("Call"), button(WHATSAPP)))
        composeRule.onNodeWithText("Use by default: Phone").assertExists()

        button(WHATSAPP).performClick()
        composeRule.onNodeWithText("Call").performClick()
        assertEquals(listOf("WhatsApp", "call"), taps)

        composeRule.onNodeWithTag(MESSENGER_DEFAULT_CHOOSER_TAG).performClick()
        composeRule.onNodeWithTag(MESSENGER_DEFAULT_CHOICE_TAG_PREFIX + MESSENGER_DEFAULT_PHONE).assertIsSelected()
        composeRule.onNodeWithTag(MESSENGER_DEFAULT_CHOICE_TAG_PREFIX + TELEGRAM).performClick()
        assertEquals(listOf<String?>(TELEGRAM), chosen)

        preferred = TELEGRAM
        composeRule.waitForIdle()
        assertTrue(before(button(TELEGRAM), composeRule.onNodeWithText("Call")))
        composeRule.onNodeWithText("Use by default: Telegram").assertExists()

        composeRule.onNodeWithTag(MESSENGER_DEFAULT_CHOOSER_TAG).performClick()
        composeRule.onNodeWithTag(MESSENGER_DEFAULT_CHOICE_TAG_PREFIX + TELEGRAM).assertIsSelected()
        composeRule.onNodeWithTag(MESSENGER_DEFAULT_CHOICE_TAG_PREFIX + MESSENGER_DEFAULT_PHONE).performClick()
        assertEquals(listOf(TELEGRAM, null), chosen)
    }

    @Test
    fun `a Recent row gets Call and the messengers, Call opening the dialer`() {
        var preferred by mutableStateOf<String?>(null)
        composeRule.setContent {
            CallShieldTheme {
                Column {
                    RecentCallItem(
                        call = RecentCall(NUMBER, CallLog.Calls.INCOMING_TYPE, 1_000L, 30),
                        onOpenDetail = {},
                        onTemporaryAllow = {},
                        onTemporaryBlock = {},
                        messengers = listOf(whatsapp, telegram),
                        preferredMessenger = preferred,
                        onMessengerCall = { taps += it.label },
                    )
                }
            }
        }
        composeRule.onNodeWithContentDescription("Expand details").performClick()
        assertTrue(before(composeRule.onNodeWithText("Call"), button(WHATSAPP)))

        button(TELEGRAM).performClick()
        assertEquals(listOf("Telegram"), taps)
        composeRule.onNodeWithText("Call").performClick()
        val dial = shadowOf(application).nextStartedActivity
        assertEquals(Intent.ACTION_DIAL, dial.action)
        assertEquals(NUMBER, dial.data?.schemeSpecificPart)

        preferred = TELEGRAM
        composeRule.waitForIdle()
        assertTrue(before(button(TELEGRAM), composeRule.onNodeWithText("Call")))
    }

    @Test
    fun `after a call the messengers follow Call back, the number's choice ahead of it`() {
        var preferred by mutableStateOf<String?>(null)
        composeRule.setContent {
            CallShieldTheme {
                PostCallScreen(
                    details = PostCallDetails(NUMBER, TelecomManager.DURATION_SHORT, DisconnectCause.REMOTE),
                    onMarkSpam = {},
                    onCallBack = { taps += "call back" },
                    onAddContact = {},
                    onDismiss = {},
                    messengers = listOf(whatsapp),
                    preferredMessenger = preferred,
                    onMessengerCall = { taps += it.label },
                )
            }
        }
        assertTrue(before(composeRule.onNodeWithText("Call back"), button(WHATSAPP)))

        button(WHATSAPP).performClick()
        assertEquals(listOf("WhatsApp"), taps)

        preferred = WHATSAPP
        composeRule.waitForIdle()
        assertTrue(before(button(WHATSAPP), composeRule.onNodeWithText("Call back")))
    }

    @Test
    fun `the settings sheet switches installed apps and locks the rest off`() {
        install(WHATSAPP, "WhatsApp")
        val toggles = mutableListOf<Pair<String, Boolean>>()
        composeRule.setContent {
            CallShieldTheme {
                MessengerCallsSheet(switchedOff = emptySet(), onToggle = { pkg, on -> toggles += pkg to on }, onDismiss = {})
            }
        }
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag(MESSENGER_SWITCH_TAG_PREFIX + MAX)).fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag(MESSENGER_SWITCH_TAG_PREFIX + WHATSAPP).assertIsOn()
        composeRule.onNodeWithTag(MESSENGER_SWITCH_TAG_PREFIX + TELEGRAM).assertIsOff().assertIsNotEnabled()
        composeRule.onNodeWithTag(MESSENGER_SWITCH_TAG_PREFIX + MAX).assertIsOff().assertIsNotEnabled()

        composeRule.onNodeWithTag(MESSENGER_SWITCH_TAG_PREFIX + WHATSAPP).performClick()
        composeRule.onNodeWithTag(MESSENGER_SWITCH_TAG_PREFIX + TELEGRAM).performClick()
        assertEquals(listOf(WHATSAPP to false), toggles)
    }

    private fun button(packageName: String): SemanticsNodeInteraction = composeRule.onNodeWithTag(MESSENGER_CALL_TAG_PREFIX + packageName)

    /** Whether [first] reads before [second]: higher up, or further left on the same line. */
    private fun before(
        first: SemanticsNodeInteraction,
        second: SemanticsNodeInteraction,
    ): Boolean {
        val a: Offset = first.fetchSemanticsNode().positionInRoot
        val b: Offset = second.fetchSemanticsNode().positionInRoot
        return a.y < b.y || (a.y == b.y && a.x < b.x)
    }

    private fun install(
        packageName: String,
        label: String,
    ) {
        shadowOf(context.packageManager).installPackage(
            PackageInfo().apply {
                this.packageName = packageName
                applicationInfo =
                    ApplicationInfo().apply {
                        this.packageName = packageName
                        name = label
                        nonLocalizedLabel = label
                    }
            },
        )
    }

    /** Runs startMessengerCall on the main thread to the end and says whether something opened. */
    private fun startCall(
        app: MessengerApp,
        label: String,
    ): Boolean {
        var started = false
        val job = SupervisorJob()
        context.startMessengerCall(CoroutineScope(job + Dispatchers.Main), app, label, NUMBER) { started = true }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        do {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.currentTimeMillis() < deadline) { "the call never finished" }
            Thread.sleep(SPIN_MS)
        } while (job.children.any { it.isActive })
        shadowOf(Looper.getMainLooper()).idle()
        return started
    }

    private companion object {
        const val NUMBER = "+12125550123"
        const val WHATSAPP = "com.whatsapp"
        const val TELEGRAM = "org.telegram.messenger"
        const val MAX = "ru.oneme.app"
        const val TIMEOUT_MS = 10_000L
        const val SPIN_MS = 5L
    }
}
