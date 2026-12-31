package com.sysadmindoc.callshield.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.sysadmindoc.callshield.service.senior.MissedCallReminders
import com.sysadmindoc.callshield.util.startActivitySafely

/**
 * A tap on a missed-call reminder's notification (#78): the reminder is done
 * with, and the dialer opens with the number typed in. It never shows a screen
 * of its own.
 */
class CallBackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val number = intent.getStringExtra(EXTRA_NUMBER)
        if (!number.isNullOrBlank()) {
            MissedCallReminders.dismissed(applicationContext, number)
            startActivitySafely(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
        }
        finish()
    }

    companion object {
        const val EXTRA_NUMBER = "number"
    }
}
