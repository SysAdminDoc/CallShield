package com.sysadmindoc.callshield.data

import android.content.Context
import android.content.Intent

/**
 * Where "Report spam" goes on an Indian phone. TRAI, India's telecom
 * regulator, wants a report to reach the person's own operator, through its
 * DND app or 1909, and doesn't let a call app collect reports in its place.
 * So there a report only blocks the number on this phone and says how to
 * report it. Nothing is sent, queued or remembered for sending later.
 */
object OperatorReporting {
    /** TRAI's own DND app, listed in the manifest's queries. */
    const val TRAI_DND_PACKAGE = "trai.gov.in.dnd"

    private const val INDIA = "IN"

    fun appliesTo(homeRegionIso: String?): Boolean = homeRegionIso == INDIA

    fun appliesTo(context: Context): Boolean = appliesTo(PhoneIdentityCanonicalizer.cachedFromContext(context).homeRegionIso)

    /** Opens TRAI's DND app, or null when it isn't on this phone. */
    fun openAppIntent(context: Context): Intent? = context.packageManager.getLaunchIntentForPackage(TRAI_DND_PACKAGE)
}
