package com.sysadmindoc.callshield.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
                startActivitySafely(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
            } else {
                Toast.makeText(applicationContext, R.string.call_time_limit_hang_up_first, Toast.LENGTH_LONG).show()
            }
        }
        finish()
    }

    companion object {
        const val EXTRA_NUMBER = "number"
    }
}
