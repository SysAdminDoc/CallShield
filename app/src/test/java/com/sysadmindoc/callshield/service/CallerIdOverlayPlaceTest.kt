package com.sysadmindoc.callshield.service

import android.app.Application
import android.os.Looper
import android.telephony.TelephonyManager
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.areacodes.AreaCodeLookup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/**
 * The popup for a clean caller names where the number is. It opens with the
 * area code table's place and then shows the bundled place data's finer one,
 * read off the main thread after the popup is up.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallerIdOverlayPlaceTest {
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val phone = application.getSystemService(TelephonyManager::class.java)
    private lateinit var controller: ServiceController<CallerIdOverlayService>
    private var startId = 0

    @Before
    fun setUp() {
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(phone).setSimCountryIso("us")
        PhoneIdentityCanonicalizer.resetCacheForTests()
        controller = Robolectric.buildService(CallerIdOverlayService::class.java).create()
    }

    @After
    fun tearDown() {
        controller.destroy()
        shadowOf(phone).setSimCountryIso("")
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    @Test
    fun `a clean caller's area code gives way to the city inside it`() {
        val areaCodePlace = AreaCodeLookup.lookup(FORT_LEE, "US")
        assertEquals("Jersey City, NJ", areaCodePlace)

        open(FORT_LEE, 0, areaCodePlace.orEmpty())

        assertTrue(awaitText("Fort Lee, NJ"))
        assertFalse(texts().contains("Jersey City, NJ"))
    }

    private fun open(
        number: String,
        confidence: Int,
        reason: String,
    ) {
        CallerIdOverlayService.startIncoming(application, number, confidence, reason)
        val intent = shadowOf(application).nextStartedService ?: error("no service start was sent")
        controller.get().onStartCommand(intent, 0, ++startId)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, overlayViews().size)
    }

    /** Runs the main looper until a line reads [text] or a few seconds of real time pass. */
    private fun awaitText(text: String): Boolean {
        repeat((WAIT_MS / POLL_MS).toInt()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (text in texts()) return true
            Thread.sleep(POLL_MS)
        }
        return false
    }

    private fun texts(): List<String> = overlayViews().flatMap { collectTexts(it) }

    private fun collectTexts(view: View): List<String> =
        when (view) {
            is TextView -> listOf(view.text.toString())
            is ViewGroup -> (0 until view.childCount).flatMap { collectTexts(view.getChildAt(it)) }
            else -> emptyList()
        }

    private fun overlayViews(): List<View> = Shadow.extract<ShadowWindowManagerImpl>(controller.get().getSystemService(WindowManager::class.java)).views

    private companion object {
        const val FORT_LEE = "+12012241234"
        const val WAIT_MS = 5_000L
        const val POLL_MS = 20L
    }
}
