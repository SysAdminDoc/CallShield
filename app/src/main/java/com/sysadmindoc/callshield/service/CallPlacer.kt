package com.sysadmindoc.callshield.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import android.util.Log
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.util.startActivitySafely

/**
 * Calls a number because the person tapped a button that says so: Call back on
 * the missed-call card (#78), and the emergency contacts on the lock screen
 * (#80). Nothing else in CallShield places a call.
 *
 * It needs Android's phone-call permission, which is asked for only where one
 * of those is turned on. Without it the dialer opens with the number typed in.
 */
internal object CallPlacer {
    private const val TAG = "CallPlacer"

    fun canPlace(context: Context): Boolean = CallShieldPermissions.isPermissionGranted(context, Manifest.permission.CALL_PHONE)

    /** Hands the call to the phone app, which works on a locked phone too. False when Android didn't take it. */
    @SuppressLint("MissingPermission")
    fun place(
        context: Context,
        number: String,
    ): Boolean {
        if (number.isBlank() || !canPlace(context)) return false
        return try {
            val telecom = context.getSystemService(TelecomManager::class.java) ?: return false
            telecom.placeCall(Uri.fromParts("tel", number, null), Bundle())
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "Android refused the call", e)
            false
        }
    }

    /** Calls [number], or opens the dialer with it when CallShield may not call by itself. */
    fun placeOrDial(
        context: Context,
        number: String,
    ) {
        if (place(context, number)) return
        context.startActivitySafely(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
