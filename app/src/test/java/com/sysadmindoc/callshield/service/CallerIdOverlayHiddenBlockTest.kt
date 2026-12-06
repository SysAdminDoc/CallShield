package com.sysadmindoc.callshield.service

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl

/** #55: senior care's Hide block buttons covers the caller ID popup too. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallerIdOverlayHiddenBlockTest {
    private val application: Application = ApplicationProvider.getApplicationContext()
    private lateinit var controller: ServiceController<CallerIdOverlayService>
    private var startId = 0

    @Before
    fun setUp() {
        ShadowSettings.setCanDrawOverlays(true)
        controller = Robolectric.buildService(CallerIdOverlayService::class.java).create()
    }

    @After
    fun tearDown() {
        controller.destroy()
    }

    @Test
    fun `with Hide block buttons on, the popup offers Show block buttons in Block's place`() {
        CallerIdOverlayService.startIncoming(application, CALLER, 40, "invalid_format", hideBlock = true)
        deliverNextStart()

        val block = button(BLOCK)
        val show = button(SHOW)
        assertEquals(View.GONE, block.visibility)
        assertEquals(View.VISIBLE, show.visibility)

        show.performClick()

        assertEquals(View.VISIBLE, block.visibility)
        assertEquals(View.GONE, show.visibility)
    }

    @Test
    fun `without the setting the popup keeps Block and adds nothing`() {
        CallerIdOverlayService.startIncoming(application, CALLER, 40, "invalid_format")
        deliverNextStart()

        assertEquals(View.VISIBLE, button(BLOCK).visibility)
        assertTrue(buttons().none { it.text.toString() == SHOW })
    }

    private fun deliverNextStart() {
        val intent = shadowOf(application).nextStartedService ?: error("no service start was sent")
        controller.get().onStartCommand(intent, 0, ++startId)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun overlayViews(): List<View> = Shadow.extract<ShadowWindowManagerImpl>(controller.get().getSystemService(WindowManager::class.java)).views

    private fun buttons(): List<Button> = overlayViews().flatMap { viewsIn(it) }.filterIsInstance<Button>()

    private fun button(label: String): Button = buttons().single { it.text.toString() == label }

    private fun viewsIn(view: View): List<View> =
        when (view) {
            is ViewGroup -> listOf(view) + (0 until view.childCount).flatMap { viewsIn(view.getChildAt(it)) }
            else -> listOf(view)
        }

    private companion object {
        const val CALLER = "+12025550142"
        const val BLOCK = "Block"
        const val SHOW = "Show block buttons"
    }
}
