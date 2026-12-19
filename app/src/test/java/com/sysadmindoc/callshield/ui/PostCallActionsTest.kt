package com.sysadmindoc.callshield.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.ContactsContract
import android.telecom.TelecomManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #59: the post-call screen closes its whole task once an action starts, and
 * the dialer and the new-contact form opened inside that task closed with it.
 * Call back left an empty dialer and Add to contacts left whatever was under
 * the screen, such as CallShield's Blocklist.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class PostCallActionsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture

    @Before
    fun setUp() {
        fixture = IsolatedRepositoryFixture(context)
        SpamRepository.replaceInstanceForTests(fixture.repository)
        // The screen's content waits for the saved setting; these tests only need its actions.
        SpamRepository.cachePostCallScreenEnabled(context, false)
    }

    @After
    fun tearDown() {
        shadowOf(Looper.getMainLooper()).idle()
        SpamRepository.replaceInstanceForTests(null)
        fixture.close()
    }

    @Test
    fun `Call back opens the dialer in its own task with the number filled in`() {
        val activity = postCall()

        invoke(activity, "callBack")

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_DIAL, started.action)
        assertEquals("+12125550123", started.data?.schemeSpecificPart)
        assertNotEquals("outlives the post-call screen's task", 0, started.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    @Test
    fun `Add to contacts opens a new contact in its own task with the number filled in`() {
        val activity = postCall()

        invoke(activity, "addContact")

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(ContactsContract.Intents.Insert.ACTION, started.action)
        assertEquals(ContactsContract.RawContacts.CONTENT_TYPE, started.type)
        assertEquals("+12125550123", started.getStringExtra(ContactsContract.Intents.Insert.PHONE))
        assertNotEquals("outlives the post-call screen's task", 0, started.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun postCall(): PostCallActivity =
        Robolectric
            .buildActivity(
                PostCallActivity::class.java,
                Intent(TelecomManager.ACTION_POST_CALL)
                    .setClass(context, PostCallActivity::class.java)
                    .putExtra(TelecomManager.EXTRA_HANDLE, Uri.parse("tel:+12125550123")),
            ).create()
            .get()

    private fun invoke(
        activity: PostCallActivity,
        action: String,
    ) {
        PostCallActivity::class.java
            .getDeclaredMethod(action)
            .apply { isAccessible = true }
            .invoke(activity)
    }
}
