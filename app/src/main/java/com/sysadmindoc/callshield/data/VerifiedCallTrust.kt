package com.sysadmindoc.callshield.data

import androidx.datastore.preferences.core.Preferences

/** Whether a call the network verified rings past weaker signals, an old database row among them. */
internal object VerifiedCallTrust {
    /**
     * Anatel requires call authentication from the companies placing over
     * 500,000 calls a month (Acórdão 201/2025), so a verified call in Brazil
     * is more likely a mass caller than a neighbor.
     */
    private const val BRAZIL = "BR"

    /** The person's own setting, or else on everywhere but Brazil. [homeRegions] has the country of every SIM. */
    fun isOn(
        prefs: Preferences,
        homeRegions: () -> Collection<String?>,
    ): Boolean = prefs[SpamRepository.KEY_STIR_TRUSTED_ALLOW] ?: (BRAZIL !in homeRegions())
}
