package com.sysadmindoc.callshield.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.sysadmindoc.callshield.R

/** A tap on an emergency contact's button on the lock screen (#80), or that notification swiped away. Not exported. */
class LockScreenCallReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val app = context.applicationContext
        when (intent.action) {
            LockScreenCall.ACTION_RESTORE -> {
                LockScreenCall.refresh(app)
            }

            LockScreenCall.ACTION_CALL -> {
                val number = intent.getStringExtra(LockScreenCall.EXTRA_NUMBER) ?: return
                if (!LockScreenCall.call(app, number)) {
                    Toast.makeText(app, app.getString(R.string.lock_screen_call_failed), Toast.LENGTH_LONG).show()
                    // Without the permission the buttons have to open the phone app instead.
                    LockScreenCall.refresh(app)
                }
            }
        }
    }
}
