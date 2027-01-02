package com.sysadmindoc.callshield.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.service.CallTimeLimit
import com.sysadmindoc.callshield.util.startActivitySafely

/**
 * "Call <name> instead" on the call time limit's warning. It hangs up the call
 * and opens the dialer with the trusted person's number, so the user places
 * that call themselves. It never shows a screen of its own, and it needs no
 * call permission beyond the one that ends calls.
 *
 * The dialer only opens once the call is over: calling with it still up puts
 * it on hold (#64). When it can't be ended, a toast says to hang up first.
 */
class CallInsteadActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val number = intent.getStringExtra(EXTRA_NUMBER)
        if (!number.isNullOrBlank()) {
            if (CallTimeLimit.endForCallInstead(this)) {
                dialerOpenedAt = SystemClock.elapsedRealtime()
                startActivitySafely(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
            } else {
                Toast.makeText(applicationContext, R.string.call_time_limit_hang_up_first, Toast.LENGTH_LONG).show()
            }
        }
        finish()
    }

    companion object {
        const val EXTRA_NUMBER = "number"

        /** Android opens the after-call screen well under a second after the call ends. */
        private const val AFTER_CALL_SCREEN_MS = 10_000L

        @Volatile private var dialerOpenedAt: Long? = null

        /**
         * True once for the call this just ended to open the dialer.
         * [PostCallActivity] stays away then: it would open on top of the
         * dialer, and the trusted person's number is gone behind it.
         */
        internal fun takeDialerJustOpened(): Boolean {
            val at = dialerOpenedAt ?: return false
            dialerOpenedAt = null
            return SystemClock.elapsedRealtime() - at <= AFTER_CALL_SCREEN_MS
        }
    }
}
