package com.sysadmindoc.callshield.data

import java.util.Locale

/**
 * Apps that let someone else see or control the phone, the ones a phone
 * scammer talks people into installing. [NAMES] maps each package to the name
 * a warning uses. The app can only look up packages its manifest names, so
 * every one here is also in `<queries>` (ManifestQueriesTest keeps them equal).
 *
 * The list started from Linklow/coachguard (Apache-2.0). Each package here was
 * then checked against its maker's own site or source, in December 2026 and
 * January 2027.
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
            "it.nanosystems.Supremo" to "Supremo",
            "com.hoptodesk.app" to "HopToDesk",
            "me.getscreen.agent" to "Getscreen.me",
        )

    // ── Texts that ask for one of them ──
    // Read without accents and in lowercase, so the patterns are plain ASCII
    // (and Chinese) and the JVM's and Android's regex engines agree on them.

    private const val START = "(?<![a-z0-9])"
    private const val END = "(?![a-z0-9])"

    private const val APP =
        "$START(?:any ?desk|team ?viewer|rust ?desk|air ?droid|hop ?to ?desk|getscreen(?:\\.me)?|zoho assist|splashtop|realvnc|vnc (?:viewer|server))$END"

    // Install, download or open it, in the app's five languages and Italian, French and German.
    private const val VERB =
        "(?:$START(?:(?:re)?instal|download|open|descarg|baj(?:a|e|ar)$END|baix|descarreg|abr(?:a|e|ir)$END|scaric|apri$END|telecharg" +
            "|ouvr|herunterlad|yukle(?!mey)|indir(?!mey)|kur(?:un|unuz|maniz|manizi)$END)|安装|下载|打开)"

    // "Send me your AnyDesk code" is the next message.
    private const val CODE = "$START(?:id|code|codes|codigo|codice|kod[a-z]*|pin)$END"

    private const val NEAR = "[^.!?\\n]{0,50}?"

    // "Supremo" is an everyday word in Spanish, Portuguese and Italian (a supreme court), so the verb has to sit right on it.
    private val asks =
        Regex(
            "$VERB$NEAR$APP|$APP$NEAR(?:$VERB|$CODE)|$CODE$NEAR$APP" +
                "|$START(?:(?:re)?instal|download|descarg|baix|scaric)[a-z]*(?: (?:the|el|la|lo|o|a|il|app|aplicativo|aplicacion|aplicacao|programa|software)){0,3} supremo$END",
        )

    // A bank's own warning: "we'll never ask you to install AnyDesk", "AnyDesk yüklemenizi istemeyiz".
    private val warnsBefore =
        Regex("(?:$START(?:never|not|don.?t|won.?t|nunca|jamas|jamais|nao|no|mai|non|nicht|nie|niemals|kein[a-z]*|asla|pas)$END|不要|请勿|切勿|不会)[^.!?\\n]*$")
    private val warnsAfter = Regex("^[^.!?\\n]{0,40}istem(?:ez|ey)")
    private const val WARNING_BEFORE = 60

    /**
     * True when [text] asks the reader to install or open one of these apps, or
     * to hand over the code it shows. Family and real support desks write that
     * too, so it scores under the default bar on its own
     * ([SmsContentAnalyzer.REMOTE_APP_SCORE]).
     */
    fun isAskedForIn(text: String): Boolean {
        val plain = SmsTextNormalizer.foldAccents(text).lowercase(Locale.ROOT)
        return asks.findAll(plain).any { ask ->
            !warnsBefore.containsMatchIn(plain.substring(maxOf(0, ask.range.first - WARNING_BEFORE), ask.range.first)) &&
                !warnsAfter.containsMatchIn(plain.substring(ask.range.last + 1))
        }
    }
}
