package com.sysadmindoc.callshield.service

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.FakeFieldCipher
import com.sysadmindoc.callshield.data.PrivateText
import com.sysadmindoc.callshield.data.remote.StrictOffline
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

/**
 * #55: senior care's Hide block buttons covers the caller ID popup too, and a
 * trusted name this phone can't open never leaves the popup with a blank
 * where the name was.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallerIdOverlayHiddenBlockTest {
    private val application: Application = ApplicationProvider.getApplicationContext()
    private lateinit var controller: ServiceController<CallerIdOverlayService>
    private var startId = 0

    @Before
    fun setUp() {
        ShadowSettings.setCanDrawOverlays(true)
        PrivateText.useCipherForTest(FakeFieldCipher())
        controller = Robolectric.buildService(CallerIdOverlayService::class.java).create()
    }

    @After
    fun tearDown() {
        controller.destroy()
        StrictOffline.resetForTest()
        PrivateText.useCipherForTest(null)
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

    @Test
    fun `the popup shows over the call screen of a locked phone`() {
        CallerIdOverlayService.startIncoming(application, CALLER, 40, "invalid_format")
        deliverNextStart()

        val params = overlayViews().single().layoutParams as WindowManager.LayoutParams
        assertTrue(params.flags and SHOW_OVER_LOCKED_CALL != 0)
    }

    /** #62: Search opens a web page about the caller. */
    @Test
    fun `strict offline takes Search off the popup and leaves Block`() {
        CallerIdOverlayService.startIncoming(application, CALLER, 40, "invalid_format")
        deliverNextStart()
        assertEquals(View.VISIBLE, button(SEARCH).visibility)

        // A higher score, since the same one keeps the popup that's already up.
        StrictOffline.set(true)
        CallerIdOverlayService.startIncoming(application, CALLER, 60, "invalid_format")
        deliverNextStart()

        assertEquals(View.GONE, button(SEARCH).visibility)
        assertEquals(View.VISIBLE, button(BLOCK).visibility)
    }

    @Test
    fun `a trusted name that opens shows on the popup`() {
        CallerIdOverlayService.startIncoming(application, CALLER, 0, "", identity = CallerOverlayIdentity(name = PrivateText.seal("Rosa")))
        deliverNextStart()

        assertTrue(texts().toString(), "Rosa" in texts())
    }

    @Test
    fun `a name this phone can't open, with nothing else to show, opens no popup`() {
        CallerIdOverlayService.startIncoming(application, CALLER, 0, "", identity = CallerOverlayIdentity(name = sealedElsewhere("Rosa")))
        deliverNextStart()

        assertTrue(overlayViews().isEmpty())
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
    }

    @Test
    fun `a name this phone can't open leaves the popup an untrusted caller gets`() {
        CallerIdOverlayService.startIncoming(application, CALLER, 0, PLACE)
        deliverNextStart()
        val untrusted = texts()
        assertTrue(untrusted.toString(), untrusted.any { "0142" in it } && PLACE in untrusted.joinToString())
        controller.destroy()
        assertTrue(overlayViews().isEmpty())

        controller = Robolectric.buildService(CallerIdOverlayService::class.java).create()
        CallerIdOverlayService.startIncoming(application, CALLER, 0, PLACE, identity = CallerOverlayIdentity(name = sealedElsewhere("Rosa")))
        deliverNextStart()

        assertEquals(untrusted, texts())
    }

    /** A name sealed under another phone's key, as a restored backup carries it. */
    private fun sealedElsewhere(name: String): String {
        PrivateText.useCipherForTest(FakeFieldCipher(key = 0x11))
        val sealed = PrivateText.seal(name)
        PrivateText.useCipherForTest(FakeFieldCipher())
        assertTrue(PrivateText.isSealed(sealed))
        assertEquals("", PrivateText.open(sealed))
        return sealed
    }

    private fun deliverNextStart() {
        val intent = shadowOf(application).nextStartedService ?: error("no service start was sent")
        controller.get().onStartCommand(intent, 0, ++startId)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun overlayViews(): List<View> = Shadow.extract<ShadowWindowManagerImpl>(controller.get().getSystemService(WindowManager::class.java)).views

    private fun buttons(): List<Button> = overlayViews().flatMap { viewsIn(it) }.filterIsInstance<Button>()

    private fun button(label: String): Button = buttons().single { it.text.toString() == label }

    /** Every line of text the popup shows, buttons included. */
    private fun texts(): List<String> =
        overlayViews()
            .flatMap { viewsIn(it, visibleOnly = true) }
            .filterIsInstance<TextView>()
            .map { it.text.toString() }

    private fun viewsIn(
        view: View,
        visibleOnly: Boolean = false,
    ): List<View> =
        when {
            visibleOnly && view.visibility != View.VISIBLE -> emptyList()
            view is ViewGroup -> listOf(view) + (0 until view.childCount).flatMap { viewsIn(view.getChildAt(it), visibleOnly) }
            else -> listOf(view)
        }

    private companion object {
        const val CALLER = "+12025550142"
        const val PLACE = "Washington, DC"
        const val BLOCK = "Block"
        const val SEARCH = "Search"
        const val SHOW = "Show block buttons"
    }
}
