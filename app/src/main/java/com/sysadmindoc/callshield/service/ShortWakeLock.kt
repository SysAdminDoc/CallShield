package com.sysadmindoc.callshield.service

import android.content.Context
import android.os.PowerManager
import android.util.Log

/**
 * Keeps the processor on for a few seconds of work whose broadcast is already
 * let go. Android hands an app one broadcast at a time, so work that holds one
 * open to stay awake also keeps the next call's ring from reaching CallShield.
 */
internal class ShortWakeLock private constructor(
    private val lock: PowerManager.WakeLock?,
) {
    fun release() {
        if (lock?.isHeld == true) lock.release()
    }

    companion object {
        private const val TAG = "ShortWakeLock"

        /** Held until [release], and for [maxMs] at the longest. */
        fun hold(
            context: Context,
            what: String,
            maxMs: Long,
        ): ShortWakeLock =
            ShortWakeLock(
                try {
                    context.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CallShield:$what")?.apply {
                        setReferenceCounted(false)
                        acquire(maxMs)
                    }
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Couldn't keep the phone awake", e)
                    null
                },
            )
    }
}
