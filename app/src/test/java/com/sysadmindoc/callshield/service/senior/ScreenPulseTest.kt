package com.sysadmindoc.callshield.service.senior

import android.animation.ValueAnimator
import android.app.Application
import android.os.Looper
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.service.SHOW_OVER_LOCKED_CALL
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowValueAnimator

/** #53: the pulsing frame takes no touches, beats once a second and goes when the ring does. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ScreenPulseTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() = ShadowSettings.setCanDrawOverlays(false)

    @Test
    fun `without display over other apps nothing shows`() {
        ShadowSettings.setCanDrawOverlays(false)
        val pulse = ScreenPulse(context)

        pulse.start()

        assertNull(pulse.shownForTests)
        pulse.stop()
    }

    @Test
    fun `the frame lets every touch through to the call screen and fades once a second`() {
        ShadowSettings.setCanDrawOverlays(true)
        val pulse = ScreenPulse(context)

        pulse.start()

        val params = pulse.shownForTests!!.layoutParams as WindowManager.LayoutParams
        assertTrue("takes no touches", params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        assertTrue("takes no focus", params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, params.type)
        assertTrue("under Android's limit for touches passing through", params.alpha <= ScreenPulse.MAX_WINDOW_ALPHA)
        val animator = pulse.animatorForTests!!
        assertEquals("in and out: one cycle a second", 1_000L, animator.duration * 2)
        assertEquals(ValueAnimator.REVERSE, animator.repeatMode)
        // Robolectric plays an endless animator once; its shadow keeps the count that was asked for.
        assertEquals(ValueAnimator.INFINITE, Shadow.extract<ShadowValueAnimator>(animator).actualRepeatCount)
        pulse.stop()
    }

    @Test
    fun `stopping takes the frame down and stops the fade`() {
        ShadowSettings.setCanDrawOverlays(true)
        val pulse = ScreenPulse(context)
        pulse.start()
        val animator = pulse.animatorForTests!!
        assertNotNull(pulse.shownForTests)

        pulse.stop()
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(pulse.shownForTests)
        assertNull(pulse.animatorForTests)
        assertFalse(animator.isRunning)
        pulse.stop()
    }

    @Test
    fun `the frame shows over the call screen of a locked phone`() {
        ShadowSettings.setCanDrawOverlays(true)
        val pulse = ScreenPulse(context)

        pulse.start()

        val params = pulse.shownForTests!!.layoutParams as WindowManager.LayoutParams
        assertTrue(params.flags and SHOW_OVER_LOCKED_CALL != 0)
        pulse.stop()
    }
}
