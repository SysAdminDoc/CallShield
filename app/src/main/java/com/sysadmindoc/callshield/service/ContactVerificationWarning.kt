package com.sysadmindoc.callshield.service

import android.content.Context
import com.sysadmindoc.callshield.data.CallerDisplayName
import com.sysadmindoc.callshield.data.StirShakenSemantics

/**
 * Contacts ring before the STIR/SHAKEN check on purpose, because relatives on
 * old VoIP lines fail it, so a faked contact number used to ring with no sign.
 * When the carrier says a contact's caller ID failed its check, a notice says
 * so while the call rings; the call itself is untouched. Passed and not
 * verified say nothing, since most networks don't sign every call.
 */
internal object ContactVerificationWarning {
    private const val CONTACT_MATCH = "contact_whitelist"

    fun shouldWarn(
        matchSource: String,
        verificationStatus: Int?,
        enabled: Boolean,
    ): Boolean = enabled && matchSource == CONTACT_MATCH && verificationStatus == StirShakenSemantics.VERIFICATION_STATUS_FAILED

    /** Looks the contact's name up (a content query, so off the main thread) and posts the notice. */
    fun warn(
        context: Context,
        number: String,
    ) {
        NotificationHelper.notifyContactCallUnverified(context, CallerDisplayName.contactName(context, number) ?: number)
    }
}
