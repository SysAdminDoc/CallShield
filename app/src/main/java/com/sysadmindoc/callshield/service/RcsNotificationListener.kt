package com.sysadmindoc.callshield.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.Person
import android.content.ComponentName
import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.datastore.preferences.core.Preferences
import com.sysadmindoc.callshield.data.CallForwardingCode
import com.sysadmindoc.callshield.data.MeetingModeRegistry
import com.sysadmindoc.callshield.data.MessageCapabilityDetector
import com.sysadmindoc.callshield.data.NotificationScreeningCategory
import com.sysadmindoc.callshield.data.NotificationScreeningSource
import com.sysadmindoc.callshield.data.NotificationScreeningSources
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.PushAlertRegistry
import com.sysadmindoc.callshield.data.SmsContentAnalyzer
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.UnknownCallWindow
import com.sysadmindoc.callshield.data.remote.UrlSafetyChecker
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import com.sysadmindoc.callshield.domain.usecase.CheckSpamSmsUseCase
import com.sysadmindoc.callshield.i18n.LanguageFileResourcesSlot
import com.sysadmindoc.callshield.service.senior.SeniorCare
import com.sysadmindoc.callshield.ui.joinSignalLabels
import com.sysadmindoc.callshield.ui.reasonCodeLabelRes
import com.sysadmindoc.callshield.ui.signalLabel
import com.sysadmindoc.callshield.ui.urlThreatLabels
import com.sysadmindoc.callshield.util.filterAsciiDigits
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * RCS Message Spam Filter — NotificationListenerService
 *
 * Screens notifications from the explicitly enabled messaging and email
 * sources. Numeric SMS/RCS senders use CallShield's SMS rules; private
 * messenger and email sources receive non-destructive content warnings.
 *
 * IMPORTANT LIMITATIONS:
 *  - Cannot prevent message delivery to the source app
 *  - Message content is read from the notification text, which may be truncated
 *  - Requires user to grant Notification Access in Settings → Apps
 *
 * WHAT IT DOES:
 *  - If a numeric SMS/RCS sender matches blocking rules → cancel the notification
 *  - If private-messenger/email content matches → keep the original and warn
 *  - If SMS blocking is disabled → skips spam classification/removal while
 *    retaining malicious-URL warnings
 *  - Checks links in RCS messages against the optional threat feeds
 *  - With "Hide codes during calls" on, snoozes a one-time code's notification
 *    while a stranger is on the line ([CodeHiding])
 *  - Logs blocked RCS to the CallShield blocked log (visible in Blocked tab)
 *
 * Google and Samsung Messages are the only screening defaults. Every other
 * screening source is opt-in, and unselected screening sources are rejected
 * before classification. Push-alert capture is governed by its own
 * allowlist/opt-out (PushAlertRegistry), independent of screening opt-ins.
 */
class RcsNotificationListener : NotificationListenerService() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val languageFileResources = LanguageFileResourcesSlot()

    override fun getResources(): Resources = languageFileResources.wrap(super.getResources())

    // A3 toggle state, observed off the hot path so onNotificationPosted
    // can read it without suspending. `true` until the DataStore observer
    // first delivers — matches the feature's "on by default" contract and
    // avoids a race where the first notification after boot arrives before
    // the collector fires.
    @Volatile private var pushAlertEnabled: Boolean = true

    @Volatile
    private var enabledScreeningPackages: Set<String> = NotificationScreeningSources.defaultEnabledPackages

    // Screening acts destructively (cancelNotification), so unlike the
    // push-alert defaults above it must NOT run on the default package set
    // while the user's real allowlist is still loading — a source the user
    // disabled would be classified and its notification cancelled in that
    // window. False until the DataStore collector first delivers.
    @Volatile
    private var screeningPackagesLoaded: Boolean = false

    override fun onCreate() {
        super.onCreate()
        val repo = SpamRepository.getInstance(applicationContext)
        // Also clear the registry when the feature is turned off so stale
        // alerts captured under the previous setting don't inform the
        // pipeline after a toggle flip.
        // Every collector is guarded: DataStore surfaces file corruption as
        // an IOException out of the flow, and an uncaught throw here would
        // crash-loop the listener process on every rebind. Degrading to the
        // defaults (and retrying on the next service creation) is safer.
        collectSafely {
            repo.pushAlertEnabled.collectLatest { enabled ->
                pushAlertEnabled = enabled
                if (!enabled) PushAlertRegistry.clear()
            }
        }
        // A3 allowlist editor: push the user's opt-outs into the registry
        // so the hot-path filter is lock-free. Prune cached alerts for
        // newly-disabled packages BEFORE publishing the new set — calling
        // applyOptOuts ensures a concurrent screening verdict can't
        // consume stale alerts from a just-disabled source.
        collectSafely {
            repo.pushAlertDisabledPackages.collectLatest { disabled ->
                PushAlertRegistry.applyOptOuts(disabled)
            }
        }
        collectSafely {
            repo.notificationScreeningPackages.collectLatest { enabled ->
                enabledScreeningPackages = enabled
                screeningPackagesLoaded = true
            }
        }
    }

    private fun collectSafely(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (_: Exception) {
                // Keep the in-memory defaults; a fresh collector runs on the
                // next listener creation/rebind.
            }
        }
    }

    @Suppress("ReturnCount")
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // Meeting mode reads exactly the ongoing notifications skipped below:
        // a meeting or VoIP call holds one for as long as it lasts, marked as a
        // call by its category or its call style.
        MeetingModeRegistry.onPosted(
            sbn.key,
            sbn.packageName,
            sbn.isOngoing,
            sbn.notification?.category,
            sbn.id,
            sbn.notification?.extras?.getString(Notification.EXTRA_TEMPLATE),
        )
        // A ringing WhatsApp, Telegram or Signal call is an ongoing notification too.
        try {
            SeniorCare.onCallNotification(this, sbn)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Senior care couldn't read a call notification", e)
        }
        // So is the phone app's own, and only there does Android show the caller's name.
        CallerNameBlock.onNotificationPosted(this, sbn, scope)
        if (sbn.isOngoing) return // skip ongoing (media controls, etc.)

        // A3: Feed the push-alert registry for any allowlisted source app the
        // user hasn't opted out of — BEFORE the screening allowlist check.
        // Three packages (Google/Samsung Messages, AOSP MMS) sit in both
        // catalogs; gating capture on the screening opt-in silently killed
        // documented push-alert sources. A capture racing an opt-out still being
        // loaded is pruned when applyOptOuts fires.
        if (pushAlertEnabled && PushAlertRegistry.isAllowedSource(sbn.packageName)) {
            captureAlert(sbn)
        }

        val screeningSource = NotificationScreeningSources.sourceFor(sbn.packageName) ?: return
        // Fail-safe until the user's screening allowlist first loads: skip
        // classification (the notification simply stays) rather than act on
        // the default set and possibly cancel a disabled source's message.
        if (!screeningPackagesLoaded) return
        if (!NotificationScreeningSources.shouldReadPackage(sbn.packageName, enabledScreeningPackages)) {
            return
        }
        // With two or more chats unread, Google Messages' summary repeats their texts, codes included.
        val isSummary = (sbn.notification?.flags ?: 0) and Notification.FLAG_GROUP_SUMMARY != 0

        scope.launch {
            try {
                processNotification(sbn, screeningSource, isSummary)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Extract title + body from a notification and push it into the
     * in-memory registry. Runs synchronously — no coroutine — because
     * [PushAlertRegistry.record] is trivial and we want the alert
     * available before any subsequent call-screening coroutine runs.
     */
    private fun captureAlert(sbn: StatusBarNotification) {
        val notification = sbn.notification ?: return
        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isBlank() && body.isBlank()) return
        // A hidden code's title is only the app's name, so it says nothing about a caller.
        if (isHiddenCodePlaceholder(body, Build.VERSION.SDK_INT, systemHiddenCodePlaceholder())) return
        PushAlertRegistry.record(
            PushAlertRegistry.Alert(
                packageName = sbn.packageName,
                title = title,
                body = body,
                senderIdentity = extractAlertSenderIdentity(notification, title),
                timestamp = sbn.postTime.takeIf { it > 0 } ?: System.currentTimeMillis(),
            ),
        )
    }

    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    private suspend fun processNotification(
        sbn: StatusBarNotification,
        source: NotificationScreeningSource,
        isSummary: Boolean,
    ) {
        val repo = SpamRepository.getInstance(applicationContext)
        val checkSpamSms = CheckSpamSmsUseCase(SpamRepositoryAdapter(repo))
        val prefs = repo.readPrefsSnapshot()
        // First, so the code is on screen as briefly as possible. It has its own switch, off by default.
        if (prefs[SpamRepository.KEY_HIDE_CODES_DURING_CALLS] == true && showsCode(sbn.notification)) {
            // Android snoozes a summary's chats along with it, so they're read before it goes.
            val chats = if (isSummary) chatsUnder(sbn, runCatching { activeNotifications }.getOrNull()) else emptyList()
            CodeHiding.onCodePosted(applicationContext, sbn.key, hiddenWithIt = chats) { key, forMillis -> snoozer(this, key, forMillis) }
        }
        // A summary only restates its children, so it's never screened, logged or counted.
        if (isSummary) return
        val stripUrlQuery = prefs[SpamRepository.KEY_URL_STRIP_QUERY] ?: true
        val remoteUrlLookupEnabled = prefs[SpamRepository.KEY_REMOTE_URL_LOOKUP] ?: false

        // Notification screening owns content access; the Block SMS toggle
        // controls only spam classification/removal. URL warnings intentionally
        // remain active, matching the direct-SMS receiver's safety contract.
        if (!isNotificationScreeningEnabled(prefs)) return
        val spamBlockingEnabled = isSpamBlockingEnabled(prefs)

        val observedAtMillis = System.currentTimeMillis()
        val extras = sbn.notification.extras
        if (extras == null) {
            repo.recordMessageCapability(
                MessageCapabilityDetector.classifyNotification(
                    apiLevel = Build.VERSION.SDK_INT,
                    notificationAccessGranted = true,
                    senderPresent = false,
                    bodyPresent = false,
                    redactionSuspected = false,
                    latencyMillis =
                        MessageCapabilityDetector.latencyMillis(
                            sourceTimestampMillis = sbn.postTime,
                            observedAtMillis = observedAtMillis,
                        ),
                    observedAtMillis = observedAtMillis,
                ),
            )
            return
        }

        val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val body = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val hiddenCode = isHiddenCodePlaceholder(body, Build.VERSION.SDK_INT, systemHiddenCodePlaceholder())
        val effectiveBody = bodyForAnalysis(body).takeUnless { hiddenCode }
        val bodyAvailable = effectiveBody != null
        repo.recordMessageCapability(
            MessageCapabilityDetector.classifyNotification(
                apiLevel = Build.VERSION.SDK_INT,
                notificationAccessGranted = true,
                senderPresent = sender.isNotBlank(),
                bodyPresent = bodyAvailable,
                redactionSuspected = body.isNotBlank() && effectiveBody == null,
                latencyMillis =
                    MessageCapabilityDetector.latencyMillis(
                        sourceTimestampMillis = sbn.postTime,
                        observedAtMillis = observedAtMillis,
                    ),
                observedAtMillis = observedAtMillis,
            ),
        )

        if (hiddenCode) {
            // Android judged it a one-time code. There's nothing to screen, and
            // removing the notification could take a real code away.
            CodeDuringCallWarning.onMessage(applicationContext, body, isCode = true)
            return
        }

        // The same text also reaches the SMS receiver; the call window warns once.
        effectiveBody?.let { CodeDuringCallWarning.onMessage(applicationContext, it) }

        if (sender.isEmpty()) return
        // A warning, not a verdict, so it runs whether or not messages are
        // screened. The SMS receiver reads a text too; the alert posts once.
        effectiveBody
            ?.let { CallForwardingCode.inMessage(it) }
            ?.let { NotificationHelper.notifyCallForwardingCode(applicationContext, sender, it) }

        val senderNumber = senderNumber(sender)
        // E2EE graceful degradation: when the body is empty or an encrypted
        // placeholder, fall back to sender-number-only analysis (database +
        // heuristics, no content rules). GSMA UP 3.0/4.0 MLS encryption
        // will progressively make RCS notification bodies opaque.
        val result =
            senderNumber
                .takeIf { spamBlockingEnabled && filterAsciiDigits(it).length >= 7 }
                ?.let { number -> checkSpamSms(number, effectiveBody.orEmpty(), prefsSnapshot = prefs, fromSmsInbox = false) }
                // A short code, a business or a contact's name can't be screened
                // as a number, but the user's own keyword rules still read the text.
                ?: effectiveBody?.takeIf { spamBlockingEnabled }?.let { repo.checkKeywordRules(it) }
        val contentVerdict =
            effectiveBody?.takeIf { spamBlockingEnabled && result == null }?.let { bodyText ->
                contentVerdict(
                    body = bodyText,
                    enabled = prefs[SpamRepository.KEY_SMS_CONTENT] ?: true,
                    aggressive = prefs[SpamRepository.KEY_AGGRESSIVE_MODE] ?: false,
                )
            }
        val isSpam = result?.isSpam == true || contentVerdict?.isSpam == true
        val confidence = maxOf(result?.confidence ?: 0, contentVerdict?.confidence ?: 0)
        val reason = screenedMessageReason(applicationContext, result, contentVerdict)

        if (isSpam && source.category == NotificationScreeningCategory.RCS && result?.isSpam == true) {
            cancelNotification(sbn.key)
            logFlaggedNotification(
                repo = repo,
                // A sender with no digits is logged by name, as a lettered SMS sender is.
                senderNumber = senderNumber.ifEmpty { sender },
                body = effectiveBody,
                matchSource = result.matchSource,
                confidence = confidence,
                ruleId = result.ruleId,
                pipelineDiagnostic = result.screeningDiagnostics?.toWireValue(),
            )
        } else if (source.category == NotificationScreeningCategory.RCS && result?.screeningDiagnostics?.hasIssues == true) {
            // A diagnostic row keeps the text, so a chat or email message never writes one.
            repo.logScreeningDiagnostic(
                number = senderNumber,
                isCall = false,
                smsBody = effectiveBody,
                pipelineDiagnostic = result.screeningDiagnostics.toWireValue().orEmpty(),
            )
        } else if (isSpam) {
            // No log row here, so the numbers it asks the reader to call are kept on their own.
            repo.rememberCallbackNumbers(senderNumber.ifEmpty { sender }, effectiveBody)
            NotificationHelper.notifyScreenedMessage(
                context = applicationContext,
                sourceName = source.stableName,
                sender = sender,
                confidence = confidence,
                reason = reason,
            )
        } else if (effectiveBody != null) {
            launchUrlSafetyWarning(
                effectiveBody,
                sender,
                source,
                stripUrlQuery,
                remoteUrlLookupEnabled,
            )
        }
    }

    private fun launchUrlSafetyWarning(
        body: String,
        sender: String,
        source: NotificationScreeningSource,
        stripQuery: Boolean,
        allowRemoteLookup: Boolean,
    ) {
        if (body.isBlank()) return
        scope.launch {
            // Best-effort, as in SmsReceiver. This scope has no exception
            // handler, so a throw here would take the whole app down.
            try {
                // Chat and email links are matched only against lists on the phone.
                val onDeviceOnly = source.category != NotificationScreeningCategory.RCS
                val malicious = urlCheck(body, stripQuery, allowRemoteLookup, onDeviceOnly)
                if (malicious.isNotEmpty()) {
                    // A texted number gets the SMS alert that opens its screen; any other sender gets one naming the app.
                    val isText = source.category == NotificationScreeningCategory.RCS
                    val isTextedNumber = isText && filterAsciiDigits(sender).length >= 7
                    NotificationHelper.notifyPhishingUrl(
                        applicationContext,
                        sender,
                        urlThreatLabels(applicationContext, malicious),
                        links = if (isText) malicious.map { it.url } else emptyList(),
                        sourceName = source.stableName.takeUnless { isTextedNumber },
                    )
                }
            } catch (_: Exception) {
                // URL check is best-effort
            }
        }
    }

    /**
     * The OS unbinds this listener on low memory, app update, or an OEM
     * process kill. Without an explicit rebind the service stays dead —
     * all RCS filtering and push-alert capture silently stop until the
     * next reboot or a manual Settings → Notification Access toggle. Ask
     * the framework to rebind so protection self-heals.
     */
    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        MeetingModeRegistry.onRemoved(sbn.key)
        try {
            SeniorCare.onCallNotificationRemoved(this, sbn.key)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Senior care couldn't end a call ring", e)
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        // No removal callbacks arrive while disconnected; a meeting remembered
        // from before would keep silencing calls after it ended.
        MeetingModeRegistry.clear()
        CodeHiding.onListenerChanged(this)
        endSeniorCareRing()
        // If the user or Android took notification access away, say so now, not at the next 6 h check.
        ProtectionHealthWorker.checkNow(applicationContext)
        try {
            requestRebind(ComponentName(this, RcsNotificationListener::class.java))
        } catch (_: Exception) {
            // requestRebind can throw if notification access was revoked;
            // nothing more we can do from here — user must re-grant.
        }
    }

    /**
     * After a (re)bind, meeting mode is rebuilt from what is on screen now: a
     * meeting that started while the listener was down is still in progress.
     * The push-alert registry needs no priming; it rebuilds from live posts.
     */
    override fun onListenerConnected() {
        super.onListenerConnected()
        CodeHiding.onListenerChanged(this)
        // Access may be back after a loss notice: the check clears it.
        ProtectionHealthWorker.checkNow(applicationContext)
        val active =
            try {
                activeNotifications.orEmpty()
            } catch (_: RuntimeException) {
                // Access revoked between the bind and this call.
                emptyArray<StatusBarNotification>()
            }
        MeetingModeRegistry.replaceAll(
            active.map {
                MeetingModeRegistry.ActiveNotification(
                    it.key,
                    it.packageName,
                    it.isOngoing,
                    it.notification?.category,
                    it.id,
                    it.notification?.extras?.getString(Notification.EXTRA_TEMPLATE),
                )
            },
        )
    }

    override fun onDestroy() {
        MeetingModeRegistry.clear()
        CodeHiding.onListenerChanged(this)
        endSeniorCareRing()
        scope.cancel()
        super.onDestroy()
    }

    /** A VoIP ring's end can't reach senior care once the listener is gone. */
    private fun endSeniorCareRing() {
        try {
            SeniorCare.onListenerDisconnected(this)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Senior care couldn't end a call ring", e)
        }
    }

    companion object {
        /** The link check behind the URL warning. Tests replace it to make it throw or to see how it was asked. */
        internal var urlCheck: suspend (
            body: String,
            stripQuery: Boolean,
            allowRemoteLookup: Boolean,
            onDeviceOnly: Boolean,
        ) -> List<UrlSafetyChecker.UrlCheckResult> =
            { body, stripQuery, allowRemoteLookup, onDeviceOnly ->
                UrlSafetyChecker.checkSmsBody(body, stripQuery, allowRemoteLookup, onDeviceOnly)
            }

        /** Takes a notification off the screen for a while. Tests replace it: Robolectric's listener isn't bound, so a snooze does nothing there. */
        internal var snoozer: (listener: NotificationListenerService, key: String, forMillis: Long) -> Unit =
            { listener, key, forMillis -> listener.snoozeNotification(key, forMillis) }

        /**
         * Whether [notification] has a one-time code on it, or Android's
         * stand-in for one, in any text it shows. A chat keeps its earlier
         * messages, so a code stays readable after a newer message arrives.
         */
        @Suppress("DEPRECATION")
        internal fun showsCode(notification: Notification?): Boolean {
            val extras = notification?.extras ?: return false
            val messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES).orEmpty()
            val isSummary = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0
            val lines =
                extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty().map { line ->
                    if (isSummary && line != null) withoutNumberSender(line.toString()) else line
                }
            val texts =
                buildList<CharSequence?> {
                    add(extras.getCharSequence(Notification.EXTRA_TEXT))
                    add(extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
                    addAll(lines)
                    messages.forEach { add((it as? Bundle)?.getCharSequence("text")) }
                }.mapNotNull { it?.toString() }
            val placeholder = systemHiddenCodePlaceholder()
            return texts.any {
                UnknownCallWindow.looksLikeOneTimeCode(it) || isHiddenCodePlaceholder(it, Build.VERSION.SDK_INT, placeholder)
            }
        }

        /** The keys of the other notifications on screen in [summary]'s group: the chats it sums up. */
        internal fun chatsUnder(
            summary: StatusBarNotification,
            active: Array<StatusBarNotification>?,
        ): List<String> = active.orEmpty().filter { it.groupKey == summary.groupKey && it.key != summary.key }.map { it.key }

        /**
         * A group summary's line without the number it starts with. Google
         * Messages writes each line as the sender, two spaces, then the text
         * ("22395  Use promo code SAVE20"), and a short code's digits next to
         * a word like "code" read as a code. A name stays: it adds no digits.
         */
        internal fun withoutNumberSender(line: String): String {
            val gap = line.indexOf(SUMMARY_SENDER_GAP)
            if (gap !in 1..MAX_SUMMARY_SENDER_LENGTH) return line
            val sender = line.substring(0, gap)
            val isNumber = sender.any(Char::isDigit) && sender.all { it.isDigit() || it in SENDER_NUMBER_PUNCTUATION }
            return if (isNumber) line.substring(gap + SUMMARY_SENDER_GAP.length) else line
        }

        /**
         * Logs a message this listener flagged. The SMS receiver has usually
         * logged an SMS already, and [SpamRepository.logFlaggedText] logs only
         * what it didn't see: RCS, or a broadcast it missed. The reason keeps
         * an `rcs_` prefix so the log shows which path saw the message.
         */
        internal suspend fun logFlaggedNotification(
            repo: SpamRepository,
            senderNumber: String,
            body: String?,
            matchSource: String,
            confidence: Int,
            ruleId: Long?,
            pipelineDiagnostic: String?,
        ): Boolean = repo.logFlaggedText(senderNumber, body, "rcs_$matchSource", confidence, ruleId, pipelineDiagnostic)

        /**
         * The number in a notification's sender, digits only but with its
         * leading "+" kept. Without the "+", a +44 sender read as a national
         * number: the spam check looked up the wrong line, and the text the SMS
         * receiver had already logged under +44 was logged again. Empty for a name
         * or an email address, whatever digits it holds.
         */
        internal fun senderNumber(sender: String): String {
            if (!PhoneIdentityCanonicalizer.isPhoneSender(sender)) return ""
            val digits = filterAsciiDigits(sender)
            val international = sender.firstOrNull { it == '+' || it in '0'..'9' } == '+'
            return if (international && digits.isNotEmpty()) "+$digits" else digits
        }

        /**
         * Prefer the structured conversation sender URI (normally `tel:`)
         * over display text. Titles remain a conservative fallback for
         * messaging implementations that omit MessagingStyle metadata.
         */
        @Suppress("DEPRECATION")
        internal fun extractAlertSenderIdentity(
            notification: Notification,
            fallbackTitle: String,
        ): String {
            // MessagingStyle serializes each Message into EXTRA_MESSAGES.
            // `sender_person` carries the conversation address on modern
            // messaging apps; `sender` is the compatible display fallback.
            val latestMessage =
                notification.extras
                    .getParcelableArray(Notification.EXTRA_MESSAGES)
                    ?.lastOrNull() as? Bundle
            val person = latestMessage?.getParcelable<Person>("sender_person")
            return person?.uri?.takeIf { it.isNotBlank() }
                ?: person?.name?.toString()?.takeIf { it.isNotBlank() }
                ?: latestMessage?.getCharSequence("sender")?.toString()?.takeIf { it.isNotBlank() }
                ?: fallbackTitle
        }

        internal fun isNotificationScreeningEnabled(
            prefs: Preferences,
        ): Boolean = prefs[SpamRepository.KEY_RCS_FILTER] ?: true

        internal fun isSpamBlockingEnabled(
            prefs: Preferences,
        ): Boolean = prefs[SpamRepository.KEY_BLOCK_SMS] ?: true

        internal data class ContentVerdict(
            val isSpam: Boolean,
            val confidence: Int,
            /** Raw signal tokens; the notification labels them in the app language. */
            val signals: List<String>,
        )

        internal fun contentVerdict(
            body: String,
            enabled: Boolean,
            aggressive: Boolean,
        ): ContentVerdict {
            if (!enabled) return ContentVerdict(false, 0, emptyList())
            val analysis = SmsContentAnalyzer.analyze(body)
            val threshold = if (aggressive) AGGRESSIVE_CONTENT_THRESHOLD else DEFAULT_CONTENT_THRESHOLD
            return ContentVerdict(
                isSpam = analysis.score >= threshold,
                confidence = analysis.score,
                signals = analysis.reasons,
            )
        }

        /**
         * The "why" line of a screened-message notification, in the app
         * language: the deciding check's label, or the content signals.
         * Both used to reach the notification as internal tokens
         * ("heuristic", "spam keywords, shortened url"). A forwarding code
         * is named outright, since it says what the message wants done.
         */
        internal fun screenedMessageReason(
            context: Context,
            result: SpamCheckResult?,
            contentVerdict: ContentVerdict?,
        ): String {
            val signals = result?.takeIf { it.isSpam }?.signals.orEmpty() + contentVerdict?.signals.orEmpty()
            if (CallForwardingCode.SIGNAL in signals) return signalLabel(context, CallForwardingCode.SIGNAL)
            return result
                ?.takeIf { it.isSpam }
                ?.let { context.getString(reasonCodeLabelRes(it.reasonCode)) }
                ?: contentVerdict
                    ?.signals
                    ?.map { signalLabel(context, it) }
                    ?.joinSignalLabels(context)
                    .orEmpty()
        }

        /** Return real content only; encrypted/empty placeholders stay sender-only. */
        internal fun bodyForAnalysis(body: String): String? = body.takeIf { it.isNotBlank() && !isEncryptedPlaceholder(it) }

        /** The framework's English text, for a build whose own string can't be read. */
        internal const val HIDDEN_CODE_PLACEHOLDER = "Sensitive notification content hidden"

        /**
         * Android 15 and later hide a one-time code from a listener it doesn't
         * trust with one: the text becomes this placeholder, and the title goes
         * empty on a MessagingStyle notification and to the app's name on any
         * other. Read from the phone itself, so it matches in any language.
         */
        @SuppressLint("DiscouragedApi")
        internal fun systemHiddenCodePlaceholder(): String? {
            val resources = Resources.getSystem()
            val id = resources.getIdentifier("redacted_notification_message", "string", "android")
            return if (id == 0) null else resources.getString(id)
        }

        internal fun isHiddenCodePlaceholder(
            body: String,
            apiLevel: Int,
            systemPlaceholder: String?,
        ): Boolean {
            if (apiLevel < MessageCapabilityDetector.ANDROID_15_API) return false
            val text = body.trim()
            return text.isNotEmpty() && (text == systemPlaceholder?.trim() || text.equals(HIDDEN_CODE_PLACEHOLDER, ignoreCase = true))
        }

        /** Longest body still treated as a possible encryption placeholder. */
        private const val TAG = "RcsNotificationListener"
        private const val MAX_PLACEHOLDER_LEN = 48
        private const val SUMMARY_SENDER_GAP = "  "

        /** Longest "+1 (555) 010-4477"-style sender a summary line starts with. */
        private const val MAX_SUMMARY_SENDER_LENGTH = 24
        private const val SENDER_NUMBER_PUNCTUATION = "+()-. "
        private const val AGGRESSIVE_CONTENT_THRESHOLD = 25
        private const val DEFAULT_CONTENT_THRESHOLD = 50

        /**
         * Encryption-keyword roots across the languages CallShield ships or
         * screens texts in. Placeholder detection is keyword-anchored AND
         * length-bounded so it can't swallow real short spam like
         * "You won! bit.ly/x", which carries a URL/offer rather than an
         * encryption keyword. Left out on purpose: a bare Turkish "şifre" is a
         * password, and a bare Chinese 加密 starts the word for cryptocurrency.
         */
        private val ENCRYPTION_KEYWORD_ROOTS =
            listOf(
                "encrypt", // en (encrypted / encryption)
                "cifrad", // es / pt (cifrado / cifrada)
                "chiffr", // fr (chiffré / chiffre)
                "verschlüsselt", // de
                "crittograf", // it (crittografato)
                "versleuteld", // nl
                "criptograf", // pt-BR (criptografada / criptografia)
                "encriptad", // es / pt-PT
                "зашифрован", // ru / uk
                "şifrelen", // tr (şifrelendi / şifrelenmiş)
                "şifreli mesaj", // tr
                "zaszyfrowan", // pl
                "已加密", // zh-CN
                "加密消息", // zh-CN
                "加密信息", // zh-CN
                "加密訊息", // zh-TW
                "端到端加密", // zh-CN
                "端對端加密", // zh-TW
            )

        /**
         * True when the RCS notification body is an E2EE placeholder rather
         * than real content. Matching is locale-tolerant: exact known English
         * phrasings, plus any short body built around an encryption keyword.
         * A false positive here is safe — it only downgrades to sender-only
         * analysis (no content rules), never a block.
         */
        internal fun isEncryptedPlaceholder(body: String): Boolean {
            val lower = body.lowercase().trim().trim('"', '.', ' ')
            if (lower.isEmpty()) return true
            if (lower == "encrypted message" ||
                lower == "message encrypted" ||
                lower == "encrypted" ||
                lower.startsWith("this message is encrypted") ||
                lower.startsWith("message is encrypted") ||
                lower.startsWith("end-to-end encrypted")
            ) {
                return true
            }
            return lower.length <= MAX_PLACEHOLDER_LEN &&
                ENCRYPTION_KEYWORD_ROOTS.any { lower.contains(it) }
        }
    }
}
