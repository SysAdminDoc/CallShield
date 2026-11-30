package com.sysadmindoc.callshield.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import com.sysadmindoc.callshield.CallShieldApp
import com.sysadmindoc.callshield.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The call time limit's alarms (warning, hang-up) and the warning's Extend button. Not exported. */
class CallTimeLimitReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val appContext = context.applicationContext
        when (intent.action) {
            CallTimeLimit.ACTION_EXTEND -> {
                if (CallTimeLimit.extend(appContext)) {
                    Toast.makeText(appContext, R.string.call_time_limit_extended, Toast.LENGTH_SHORT).show()
                }
            }

            CallTimeLimit.ACTION_WARN -> {
                runAsync(goAsync()) { CallTimeLimit.warn(appContext) }
            }

            CallTimeLimit.ACTION_END -> {
                runAsync(goAsync()) { CallTimeLimit.end(appContext) }
            }
        }
    }

    companion object {
        private const val TAG = "CallTimeLimit"

        /** Where [runAsync] runs; tests that use a bare Application replace it. */
        internal var scope: () -> CoroutineScope = { CallShieldApp.appScope }

        /**
         * Runs [work] past onReceive on the process-wide scope, which has no
         * exception handler, so a failure is logged here instead of ending the
         * process. [pendingResult] is null when onReceive is called directly.
         */
        internal fun runAsync(
            pendingResult: BroadcastReceiver.PendingResult?,
            work: suspend () -> Unit,
        ) {
            scope().launch {
                try {
                    work()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Call time limit step failed", e)
                } finally {
                    pendingResult?.finish()
                }
            }
        }
    }
}
