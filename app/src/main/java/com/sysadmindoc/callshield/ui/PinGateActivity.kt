package com.sysadmindoc.callshield.ui

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.TileService
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.CallShieldApp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.ExpectingCall
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.i18n.LanguageFileResourcesSlot
import com.sysadmindoc.callshield.i18n.LanguageFiles
import com.sysadmindoc.callshield.service.ExpectingCallController
import com.sysadmindoc.callshield.service.ProtectionHold
import com.sysadmindoc.callshield.ui.theme.AppThemeMode
import com.sysadmindoc.callshield.ui.theme.Black
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Settings PIN for the Quick Settings tiles. With a PIN set, turning
 * protection off from the CallShield tile or opening an "Expecting a call"
 * window from its tile opens this instead; the right PIN does what the tap
 * asked and closes it. Not exported: the tiles open it through a PendingIntent
 * of the app's own.
 */
class PinGateActivity : AppCompatActivity() {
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
        // Nothing but the PIN shows here, so a caller watching the shared screen sees none of it.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        val action = intent?.action
        if (action != ACTION_PROTECTION_OFF && action != ACTION_EXPECTING_CALL) {
            finish()
            return
        }
        val app = applicationContext
        val repo = SpamRepository.getInstance(app)
        val theme = AppThemeMode.fromStorage(SpamRepository.cachedAppTheme(app))
        setContent {
            CallShieldTheme(themeMode = theme) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(Black)
                            .systemBarsPadding()
                            .imePadding()
                            .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center,
                ) {
                    SettingsPinEntry(
                        title = stringResource(R.string.pin_entry_protection),
                        check = { pin -> repo.checkSettingsPin(pin) },
                        lockedUntil = { repo.settingsPinLockedUntil() },
                        onUnlocked = { unlocked(action) },
                        modifier = Modifier.widthIn(max = 420.dp).padding(24.dp),
                    )
                }
            }
        }
    }

    private fun unlocked(action: String) {
        val app = applicationContext
        // The process-wide scope: this screen finishes right away.
        CallShieldApp.appScope.launch {
            try {
                perform(app, action)
            } catch (e: Exception) {
                Log.w(TAG, "The tile's action failed after the PIN", e)
                withContext(Dispatchers.Main) { Toast.makeText(app, R.string.action_failed, Toast.LENGTH_SHORT).show() }
            }
        }
        finish()
    }

    companion object {
        private const val TAG = "PinGate"
        const val ACTION_PROTECTION_OFF = "com.sysadmindoc.callshield.PIN_PROTECTION_OFF"
        const val ACTION_EXPECTING_CALL = "com.sysadmindoc.callshield.PIN_EXPECTING_CALL"

        /** What the tile tap asked for, once the PIN is right. */
        internal suspend fun perform(
            context: Context,
            action: String,
        ) {
            val repo = SpamRepository.getInstance(context)
            when (action) {
                ACTION_PROTECTION_OFF -> {
                    // The same path the tile takes without a PIN: during a stranger's call it waits.
                    val held =
                        listOf(ProtectionHold.Switch.BLOCK_CALLS, ProtectionHold.Switch.BLOCK_SMS)
                            .map { ProtectionHold.setSwitch(context, it, false, repo) }
                            .filterIsInstance<ProtectionHold.Outcome.Held>()
                            .firstOrNull()
                    held?.let {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, ProtectionHold.heldNotice(context, it.releaseAt), Toast.LENGTH_LONG).show()
                        }
                    }
                }

                ACTION_EXPECTING_CALL -> {
                    ExpectingCallController.start(context, repo, ExpectingCall.Length.ONE_HOUR)
                }
            }
        }

        /**
         * Opens the PIN from a tile and closes the shade, after the phone's own
         * unlock when it's locked. Android 14 and later only take a PendingIntent here.
         */
        fun openFromTile(
            tile: TileService,
            action: String,
        ) {
            val intent = Intent(tile, PinGateActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val open =
                Runnable {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        tile.startActivityAndCollapse(
                            PendingIntent.getActivity(tile, action.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
                        )
                    } else {
                        // Before Android 14 the Intent overload is the only one.
                        @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                        tile.startActivityAndCollapse(intent)
                    }
                }
            if (tile.isLocked) tile.unlockAndRun(open) else open.run()
        }
    }
}
