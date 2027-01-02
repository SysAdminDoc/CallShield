@file:Suppress("FunctionNaming")

package com.sysadmindoc.callshield.ui

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.CallLog
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.sysadmindoc.callshield.CallShieldApp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallerDisplayName
import com.sysadmindoc.callshield.data.OperatorReporting
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.repository.BlocklistRepository
import com.sysadmindoc.callshield.i18n.LanguageFileResourcesSlot
import com.sysadmindoc.callshield.i18n.LanguageFiles
import com.sysadmindoc.callshield.service.BlockedCallEnder
import com.sysadmindoc.callshield.service.NotificationHelper
import com.sysadmindoc.callshield.service.SpamActionReceiver
import com.sysadmindoc.callshield.ui.theme.AppThemeMode
import com.sysadmindoc.callshield.ui.theme.Black
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatRed
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.GradientDivider
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.PremiumCard
import com.sysadmindoc.callshield.ui.theme.PremiumIconTile
import com.sysadmindoc.callshield.util.filterAsciiDigits
import com.sysadmindoc.callshield.util.normalizePhoneNumberInput
import com.sysadmindoc.callshield.util.startActivitySafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Optional Android 11+ review surface launched by Telecom after an eligible completed call. */
class PostCallActivity : AppCompatActivity() {
    private lateinit var details: PostCallDetails
    private var appTheme by mutableStateOf(AppThemeMode.Amoled)
    private var callerName by mutableStateOf<String?>(null)
    private var callerNameIsPrivate by mutableStateOf(false)

    // Null until senior care's setting is read: neither Mark spam & block nor
    // Show block buttons draws until then, so nobody sees the wrong one flash.
    private var hideBlock by mutableStateOf<Boolean?>(null)

    // Installed messengers to call back in (#57), the number's chosen one first.
    private var messengers by mutableStateOf<List<MessengerCallOption>>(emptyList())
    private var preferredMessenger by mutableStateOf<String?>(null)
    private var messengerNumber: String? = null

    // Set once an Indian phone's Mark spam & block has blocked the number: the
    // sheet says how to report it and closing it closes this screen.
    private var operatorReport by mutableStateOf<MainViewModel.OperatorReport?>(null)
    private var contentInstalled = false
    private val languageFileResources = LanguageFileResourcesSlot()

    override fun attachBaseContext(newBase: Context) {
        AppLanguage.keepSystemChosenLanguage(newBase)
        super.attachBaseContext(LanguageFiles.wrapActivityBaseContext(newBase))
    }

    override fun getResources(): Resources = languageFileResources.wrap(super.getResources())

    override fun onCreate(savedInstanceState: Bundle?) {
        applyCachedWindowTheme(this)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || CallInsteadActivity.takeDialerJustOpened()) {
            finishAndRemoveTask()
            return
        }

        details = PostCallIntentParser.parse(intent) ?: run {
            finishAndRemoveTask()
            return
        }

        appTheme = AppThemeMode.fromStorage(SpamRepository.cachedAppTheme(applicationContext))
        if (SpamRepository.cachedPostCallScreenEnabled(applicationContext) == true) {
            installContent()
        }

        lifecycleScope.launch {
            val repository = SpamRepository.getInstance(applicationContext)
            val enabled =
                runCatching {
                    repository.postCallScreenEnabled.first()
                }.onFailure { Log.w(TAG, "Unable to read post-call preference", it) }
                    .getOrDefault(false)
            repository.cachePostCallScreenEnabled(enabled)
            if (!enabled) {
                finishAndRemoveTask()
                return@launch
            }
            hideBlock =
                runCatching { repository.seniorCare.first().hidesBlockButtons }
                    .onFailure { Log.w(TAG, "Unable to read senior care settings", it) }
                    .getOrDefault(false)

            installContent()

            try {
                val off = repository.messengerCallsOff.first()
                messengerNumber = repository.normalizeNumber(details.number)
                preferredMessenger = repository.messengerCallDefaults.first()[messengerNumber]
                messengers = withContext(Dispatchers.IO) { messengerCallOptions(packageManager, off) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Unable to read the messenger call buttons", e)
            }

            callerName =
                try {
                    val contactName = withContext(Dispatchers.IO) { CallerDisplayName.contactName(applicationContext, details.number) }
                    callerNameIsPrivate = contactName == null
                    contactName ?: withContext(Dispatchers.IO) { repository.privateNameFor(details.number) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Unable to read the caller's name", e)
                    null
                }

            appTheme =
                runCatching { AppThemeMode.fromStorage(repository.appTheme.first()) }
                    .onFailure { Log.w(TAG, "Unable to read app theme", it) }
                    .getOrDefault(appTheme)
        }
    }

    private fun installContent() {
        if (contentInstalled || isFinishing || isDestroyed) return
        contentInstalled = true
        setContent {
            CallShieldTheme(themeMode = appTheme) {
                PostCallScreen(
                    details = details,
                    callerName = callerName,
                    callerNameIsPrivate = callerNameIsPrivate,
                    onMarkSpam = ::markSpam,
                    onCallBack = ::callBack,
                    onAddContact = ::addContact,
                    onDismiss = ::finishAndRemoveTask,
                    hideBlock = hideBlock,
                    messengers = messengers,
                    preferredMessenger = preferredMessenger,
                    onMessengerCall = ::messengerCall,
                )
                operatorReport?.let { report ->
                    OperatorReportSheet(
                        blocked = report.blockUndos.isNotEmpty(),
                        onUndo = { undoBlocks(report.blockUndos) },
                        onDismiss = ::finishAndRemoveTask,
                    )
                }
            }
        }
    }

    private fun markSpam() {
        // The manifest limits launches to Telecom callers with MODIFY_PHONE_STATE,
        // and this second boundary verifies the supplied number against the recent
        // call log before it can affect the shared report feed. An unreadable call
        // log is unverified, so it is deliberately local-only as well.
        val number = details.number
        val app = applicationContext
        if (OperatorReporting.appliesTo(app)) {
            blockAndPointAtOperator(app, number)
            return
        }
        CallShieldApp.appScope.launch {
            if (!PostCallReportPolicy.canContribute(PostCallCallLogVerifier.hasRecentCall(app, number))) {
                runCatching {
                    val blocked =
                        !SpamActionReceiver.refusedForPin(app, number) &&
                            SpamRepository
                                .getInstance(app)
                                .blockNumber(number, "spam", app.getString(R.string.desc_blocked_post_call_local))
                    // A repeat call from the number may already be ringing.
                    if (blocked) BlockedCallEnder.afterBlock(app, number)
                }.onFailure { Log.w(TAG, "Local post-call block failed", it) }
            } else {
                // A direct call, not a broadcast to SpamActionReceiver: Android 17
                // QPR2 no longer lets a broadcast an app sends to itself raise the
                // sender's priority, and this screen finishes right after the tap.
                // The prompt and toast go inside runAction too, so a failure there
                // is shown instead of thrown into appScope after the screen closed.
                SpamActionReceiver.runAction(app) {
                    val work = withContext(Dispatchers.Main) { SpamActionReceiver.spamFeedback(app, number) }
                    work()
                }
            }
        }
        finishAndRemoveTask()
    }

    /** In India there's no community report to send: block here, then say how to report it. */
    private fun blockAndPointAtOperator(
        app: Context,
        number: String,
    ) {
        CallShieldApp.appScope.launch {
            SpamActionReceiver.runAction(app) {
                if (SpamActionReceiver.refusedForPin(app, number)) {
                    withContext(Dispatchers.Main) { finishAndRemoveTask() }
                    return@runAction null
                }
                val undo =
                    SpamRepository
                        .getInstance(app)
                        .blockNumberUndoable(number, "spam", app.getString(R.string.desc_blocked_from_after_call_feedback))
                if (undo != null) BlockedCallEnder.afterBlock(app, number)
                app.getSystemService(NotificationManager::class.java).cancel(NotificationHelper.feedbackNotificationId(number))
                withContext(Dispatchers.Main) { operatorReport = MainViewModel.OperatorReport(listOfNotNull(undo)) }
            }
        }
    }

    private fun undoBlocks(undos: List<BlocklistRepository.BlockUndo>) {
        val app = applicationContext
        CallShieldApp.appScope.launch {
            SpamActionReceiver.runAction(app) { undos.forEach { SpamRepository.getInstance(app).undoBlock(it) } }
        }
    }

    private fun callBack() {
        if (startActivitySafely(PostCallIntents.callBack(details.number))) {
            finishAndRemoveTask()
        }
    }

    private fun messengerCall(option: MessengerCallOption) {
        val number = messengerNumber ?: details.number
        startMessengerCall(lifecycleScope, option.app, option.label, number, onStarted = ::finishAndRemoveTask)
    }

    private fun addContact() {
        try {
            startActivity(PostCallIntents.addContact(details.number))
            finishAndRemoveTask()
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.post_call_contact_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private companion object {
        const val TAG = "PostCallActivity"
    }
}

internal data class PostCallDetails(
    val number: String,
    val durationBucket: Int,
    val disconnectCause: Int,
)

/**
 * What the post-call actions open. Each goes in a task of its own (#59): the
 * screen closes its whole task after the tap, and an app opened inside that
 * task closed with it, leaving an empty dialer, or whatever was under the
 * screen, such as CallShield's Blocklist, in place of the new contact form.
 */
internal object PostCallIntents {
    /** Opens the dialer with the number filled in, so it needs no call permission and the user still places the call. */
    fun callBack(number: String): Intent =
        Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** The contacts app's new contact form with the number filled in. */
    fun addContact(number: String): Intent =
        Intent(ContactsContract.Intents.Insert.ACTION)
            .setType(ContactsContract.RawContacts.CONTENT_TYPE)
            .putExtra(ContactsContract.Intents.Insert.PHONE, number)
            .putExtra(ContactsContract.Intents.Insert.PHONE_TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

internal object PostCallReportPolicy {
    /** Only a positively verified call-log match may reach the community feed. */
    fun canContribute(hasRecentCall: Boolean?): Boolean = hasRecentCall == true
}

/**
 * Verifies that a post-call review actually corresponds to a real recent call in
 * the device call log, so a spoofed ACTION_POST_CALL launch can't drive community
 * spam reports for arbitrary numbers.
 */
internal object PostCallCallLogVerifier {
    /** Only treat calls within this window as matching a "just completed" call. */
    private const val RECENT_WINDOW_MS = 15L * 60L * 1000L

    /**
     * @return true if a call to/from [number] exists in the log within the recent
     *   window, false if the log was readable but has no such entry, or null if we
     *   couldn't determine it (permission missing or query error). Callers must
     *   treat null as unverified and keep any action local-only.
     */
    suspend fun hasRecentCall(
        context: Context,
        number: String,
    ): Boolean? =
        withContext(Dispatchers.IO) {
            val targetDigits = filterAsciiDigits(number)
            if (targetDigits.isEmpty()) return@withContext null
            try {
                val sinceStamp = System.currentTimeMillis() - RECENT_WINDOW_MS
                val cursor =
                    context.contentResolver.query(
                        CallLog.Calls.CONTENT_URI,
                        arrayOf(CallLog.Calls.NUMBER),
                        "${CallLog.Calls.DATE} >= ?",
                        arrayOf(sinceStamp.toString()),
                        "${CallLog.Calls.DATE} DESC",
                    ) ?: return@withContext null
                cursor.use { c ->
                    val col = c.getColumnIndex(CallLog.Calls.NUMBER)
                    if (col < 0) return@withContext null
                    while (c.moveToNext()) {
                        val logged = filterAsciiDigits(c.getString(col).orEmpty())
                        if (logged.isNotEmpty() && digitsMatch(logged, targetDigits)) {
                            return@withContext true
                        }
                    }
                }
                false
            } catch (_: SecurityException) {
                null
            } catch (_: Exception) {
                null
            }
        }

    /** Match on the last-10-digit tail so +1 / country-code variants still line up. */
    private fun digitsMatch(
        a: String,
        b: String,
    ): Boolean {
        val tailA = a.takeLast(10)
        val tailB = b.takeLast(10)
        return tailA == tailB || a == b
    }
}

internal object PostCallIntentParser {
    @Suppress("DEPRECATION")
    fun parse(intent: Intent?): PostCallDetails? {
        if (intent?.action != TelecomManager.ACTION_POST_CALL) return null
        val handle = intent.getParcelableExtra<Uri>(TelecomManager.EXTRA_HANDLE)
        val number =
            if (handle?.scheme == "tel") {
                normalizePhoneNumberInput(handle.schemeSpecificPart.orEmpty())
            } else {
                ""
            }
        return if (number.isEmpty()) {
            null
        } else {
            PostCallDetails(
                number = number,
                durationBucket = intent.getIntExtra(TelecomManager.EXTRA_CALL_DURATION, DURATION_UNKNOWN),
                disconnectCause = intent.getIntExtra(TelecomManager.EXTRA_DISCONNECT_CAUSE, DISCONNECT_UNKNOWN),
            )
        }
    }

    private const val DURATION_UNKNOWN = -1
    private const val DISCONNECT_UNKNOWN = -1
}

@Composable
internal fun PostCallScreen(
    details: PostCallDetails,
    callerName: String? = null,
    callerNameIsPrivate: Boolean = false,
    onMarkSpam: () -> Unit,
    onCallBack: () -> Unit,
    onAddContact: () -> Unit,
    onDismiss: () -> Unit,
    hideBlock: Boolean? = false,
    messengers: List<MessengerCallOption> = emptyList(),
    preferredMessenger: String? = null,
    onMessengerCall: (MessengerCallOption) -> Unit = {},
) {
    Scaffold(containerColor = Black) { padding ->
        // Scaffold's content padding already carries the system-bar insets —
        // adding statusBarsPadding/navigationBarsPadding on top doubled them,
        // sinking the content a status-bar height too low and floating the
        // bottom button above the nav bar.
        // Every action sits together at the bottom, in reach of a thumb (#50),
        // and only the details above them scroll, so a short screen or large
        // text can't push "Not now" off the bottom edge.
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PostCallHeader()
                PostCallDetailsCard(details, callerName, callerNameIsPrivate)
            }
            PostCallActions(
                onMarkSpam,
                onCallBack,
                onAddContact,
                onDismiss,
                hideBlock,
                messengers.preferredFirst(preferredMessenger),
                preferredMessenger,
                onMessengerCall,
            )
        }
    }
}

@Composable
private fun PostCallDetailsCard(
    details: PostCallDetails,
    callerName: String?,
    callerNameIsPrivate: Boolean,
) {
    if (callerName != null && callerNameIsPrivate) SecureWindow()
    PremiumCard(accentColor = CatBlue, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.post_call_number_label),
                style = MaterialTheme.typography.labelLarge,
                color = CatSubtext,
            )
            callerName?.let { name ->
                Text(
                    name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = CatGreen,
                )
            }
            Text(
                PhoneFormatter.formatIsolated(details.number),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = CatText,
            )
            GradientDivider(color = CatBlue)
            Text(
                stringResource(durationLabel(details.durationBucket)),
                style = MaterialTheme.typography.bodyMedium,
                color = CatSubtext,
            )
        }
    }
}

@Composable
private fun PostCallHeader() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PremiumIconTile(
            icon = Icons.Default.PhoneInTalk,
            color = CatGreen,
            size = 48.dp,
            iconSize = 24.dp,
        )
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                stringResource(R.string.post_call_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = CatText,
            )
            Text(
                stringResource(R.string.post_call_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = CatSubtext,
            )
        }
    }
}

@Composable
private fun PostCallActions(
    onMarkSpam: () -> Unit,
    onCallBack: () -> Unit,
    onAddContact: () -> Unit,
    onDismiss: () -> Unit,
    hideBlock: Boolean?,
    messengers: List<MessengerCallOption>,
    preferredMessenger: String?,
    onMessengerCall: (MessengerCallOption) -> Unit,
) {
    val blockButtons = rememberBlockButtons(hideBlock)
    // A number set to call in a messenger gets that button ahead of Call back.
    val first = messengers.firstOrNull()?.takeIf { it.app.packageName == preferredMessenger }
    val messengerButton: @Composable (MessengerCallOption) -> Unit = { option ->
        MessengerCallButton(
            option,
            onClick = { onMessengerCall(option) },
            modifier = Modifier.fillMaxWidth(),
            minHeight = 54.dp,
        )
    }
    // A minimum height rather than a fixed one, so a two-line label at a
    // large font size grows the button instead of being cut off.
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (blockButtons.visible) {
            PremiumActionButton(
                label = stringResource(R.string.post_call_mark_spam),
                icon = Icons.Default.Block,
                color = CatRed,
                onClick = onMarkSpam,
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
            )
        } else {
            ShowBlockButtonsButton(blockButtons, CatRed, Modifier.fillMaxWidth().heightIn(min = 54.dp))
        }
        first?.let { messengerButton(it) }
        PremiumActionButton(
            label = stringResource(R.string.post_call_call_back),
            icon = Icons.Default.Call,
            color = CatBlue,
            onClick = onCallBack,
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
            outlined = true,
        )
        messengers.filter { it != first }.forEach { messengerButton(it) }
        PremiumActionButton(
            label = stringResource(R.string.post_call_add_contact),
            icon = Icons.Default.PersonAdd,
            color = CatGreen,
            onClick = onAddContact,
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
            outlined = true,
        )
        PremiumActionButton(
            label = stringResource(R.string.post_call_done),
            icon = Icons.Default.Close,
            color = CatSubtext,
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
            outlined = true,
        )
    }
}

private fun durationLabel(durationBucket: Int): Int =
    when (durationBucket) {
        TelecomManager.DURATION_VERY_SHORT -> R.string.post_call_duration_very_short
        TelecomManager.DURATION_SHORT -> R.string.post_call_duration_short
        TelecomManager.DURATION_MEDIUM -> R.string.post_call_duration_medium
        TelecomManager.DURATION_LONG -> R.string.post_call_duration_long
        else -> R.string.post_call_duration_unknown
    }
