package com.sysadmindoc.callshield.service

import android.content.Context
import android.util.Log
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer

/**
 * Blocking a number while its call rings, or is answered, ends that call too
 * (#59): a block only kept the next call out, so the one that prompted it
 * rang on. Only that number's call, never another: with the in-call service
 * the calls can be told apart ([LiveCalls]); without it, only a call ringing
 * on its own can be, so an answered call or a second call is left alone.
 */
internal object BlockedCallEnder {
    private const val TAG = "BlockedCallEnder"

    /** Call after a block went in. True when a call from [number] was ended. Never throws. */
    fun afterBlock(
        context: Context,
        number: String,
    ): Boolean =
        try {
            LiveCalls.endCallsFrom(number, PhoneIdentityCanonicalizer.cachedHomeRegions(context))?.let { it > 0 }
                ?: CallTimeLimit.endRingingCallFrom(context.applicationContext, number)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't end the blocked number's call", e)
            false
        }
}
