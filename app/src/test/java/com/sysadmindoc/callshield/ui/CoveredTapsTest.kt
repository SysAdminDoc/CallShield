package com.sysadmindoc.callshield.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.SettingsPin
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * Android flags a touch that reached CallShield through another app's window.
 * The Settings PIN's button never acts on one with the window right over it,
 * and warns first when the window is elsewhere on the screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CoveredTapsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var tried = 0
    private lateinit var view: View

    private fun show() {
        composeRule.setContent {
            view = LocalView.current
            CallShieldTheme {
                SettingsPinEntry(
                    title = "PIN",
                    check = {
                        tried++
                        SettingsPin.Check.Accepted
                    },
                    lockedUntil = { 0L },
                    onUnlocked = {},
                )
            }
        }
        composeRule.onNodeWithTag(PIN_ENTRY_FIELD_TAG).performTextInput("2468")
        composeRule.waitForIdle()
    }

    @Test
    fun `a tap with another app's window over the button does nothing and says why`() {
        show()

        repeat(2) { tap(MotionEvent.FLAG_WINDOW_IS_OBSCURED) }

        assertEquals(0, tried)
        assertEquals(context.getString(R.string.covered_tap_refused), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `a tap with another app's window elsewhere warns, and the next one goes through`() {
        show()

        tap(MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)
        assertEquals(0, tried)
        assertEquals(context.getString(R.string.covered_tap_again), ShadowToast.getTextOfLatestToast())

        tap(MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)
        assertEquals(1, tried)
    }

    @Test
    fun `a clear tap goes through at once`() {
        show()

        tap(0)

        assertEquals(1, tried)
    }

    /** A real touch on the button, with the [flags] Android's input service sets. */
    private fun tap(flags: Int) {
        val center =
            composeRule
                .onNodeWithTag(PIN_ENTRY_SUBMIT_TAG)
                .fetchSemanticsNode()
                .boundsInRoot.center
        composeRule.runOnUiThread {
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val pointer =
                    MotionEvent.PointerProperties().apply {
                        id = 0
                        toolType = MotionEvent.TOOL_TYPE_FINGER
                    }
                val spot =
                    MotionEvent.PointerCoords().apply {
                        x = center.x
                        y = center.y
                        pressure = 1f
                        size = 1f
                    }
                val event = MotionEvent.obtain(down, down + action * 50L, action, 1, arrayOf(pointer), arrayOf(spot), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, flags)
                view.dispatchTouchEvent(event)
                event.recycle()
            }
        }
        composeRule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()
    }
}
