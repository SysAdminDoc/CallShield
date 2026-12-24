package com.sysadmindoc.callshield.data

/**
 * Apps that let someone else see or control the phone, the ones a phone
 * scammer talks people into installing. [NAMES] maps each package to the name
 * a warning uses. The app can only look up packages its manifest names, so
 * every one here is also in `<queries>` (ManifestQueriesTest keeps them equal).
 *
 * The list started from Linklow/coachguard (Apache-2.0). Each package here was
 * then checked against its maker's own site or source, in December 2026.
 */
object RemoteControlApps {
    val NAMES: Map<String, String> =
        linkedMapOf(
            "com.anydesk.anydeskandroid" to "AnyDesk",
            "com.anydesk.adcontrol.ad1" to "AnyDesk control plugin",
            "com.teamviewer.quicksupport.market" to "TeamViewer QuickSupport",
            "com.teamviewer.host.market" to "TeamViewer Host",
            "com.carriez.flutter_hbb" to "RustDesk",
            "com.sand.airdroid" to "AirDroid",
            "com.sand.airdroidbiz" to "AirDroid Business",
            "com.sand.aircast" to "AirDroid Cast",
            "com.zoho.assist.agent" to "Zoho Assist",
            "com.splashtop.sos" to "Splashtop SOS",
            "com.splashtop.streamer.addon.knox" to "Splashtop add-on for Samsung",
            "com.realvnc.server" to "RealVNC Server",
        )
}
