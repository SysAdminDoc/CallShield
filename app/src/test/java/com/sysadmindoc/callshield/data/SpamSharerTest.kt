package com.sysadmindoc.callshield.data

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class SpamSharerTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `text added after a sentence or a label keeps the space before it`() {
        SpamSharer.share(app, "+12125550150", "robocall")

        val chooser = shadowOf(app).nextStartedActivity
        val text = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!.getStringExtra(Intent.EXTRA_TEXT)!!
        // Android trims a resource's leading space unless the value is quoted.
        assertTrue(text, text.contains("spam number. Type: "))
        assertEquals(" (Ohio)", app.getString(R.string.share_spam_warning_location, "Ohio"))
        assertEquals(" (75%)", app.getString(R.string.confidence_suffix, 75))
    }
}
