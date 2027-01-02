package com.sysadmindoc.callshield.service

import android.content.Intent
import android.content.res.Resources
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.sysadmindoc.callshield.CallShieldApp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.i18n.LanguageFileResourcesSlot
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.ui.MainActivity
import com.sysadmindoc.callshield.ui.PinGateActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Quick Settings tile — toggle call/SMS blocking from the notification shade.
 * While call blocking is on but another app has the screening role, it says
 * calls aren't screened and a tap asks for the role back instead.
 *
 * ## Concurrency (v1.6.3)
 *
 * Two rapid taps previously raced: each launch read the current state,
 * computed the opposite, and wrote — so a tap+tap within the DataStore
 * write latency flipped the toggle *to the same value twice*, leaving
 * it apparently stuck. A single [Mutex] now serializes the read-modify-
 * write so back-to-back taps alternate correctly.
 */
class CallShieldTileService : TileService() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val toggleMutex = Mutex()
    private val languageFileResources = LanguageFileResourcesSlot()

    override fun getResources(): Resources = languageFileResources.wrap(super.getResources())

    /** Opens the Settings PIN for the tapped action. Replaced in tests. */
    internal var openPin: (String) -> Unit = { action -> PinGateActivity.openFromTile(this, action) }

    /** Opens the screening role request. Replaced in tests. */
    internal var openRoleRequest: () -> Unit = {
        openAfterUnlock(MainActivity.screeningRoleIntent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        toggle(unlocked = !isLocked)
    }

    /**
     * Turning protection off on a locked phone waits for the unlock, PIN or not,
     * as the Expecting a call tile does; turning it on never does. [unlocked] is
     * read on the main thread, where [unlockAndRun] has to be called too.
     */
    private fun toggle(unlocked: Boolean) {
        // Run the read-modify-write on the process-wide scope, not the service
        // scope: if the shade is dismissed and the TileService is destroyed
        // mid-toggle, onDestroy cancels `scope` and could persist only one of the
        // two flags, leaving call/SMS blocking split.
        CallShieldApp.appScope.launch {
            // appScope has no CoroutineExceptionHandler, and DataStore
            // surfaces an unreadable prefs file as an IOException from the
            // flow — without the guard a tile tap on a corrupted file would
            // kill the whole process (and there is no DataStore self-heal
            // like the Room corruption recovery).
            try {
                var needsRole = false
                var needsPin = false
                var needsUnlock = false
                val held =
                    toggleMutex.withLock {
                        val repo = SpamRepository.getInstance(applicationContext)
                        val callsEnabled = repo.blockCallsEnabled.first()
                        val smsEnabled = repo.blockSmsEnabled.first()
                        if (CallShieldPermissions.callsUnscreened(applicationContext, callsEnabled)) {
                            needsRole = true
                            return@withLock null
                        }
                        val newState = !(callsEnabled || smsEnabled)
                        if (!newState && !unlocked) {
                            needsUnlock = true
                            return@withLock null
                        }
                        // With a Settings PIN set, turning protection off asks for it first. Turning it on never does.
                        if (!newState && repo.settingsPinSet.first()) {
                            needsPin = true
                            return@withLock null
                        }
                        // Turning off during a call from someone the user doesn't know waits for it to be over.
                        listOf(ProtectionHold.Switch.BLOCK_CALLS, ProtectionHold.Switch.BLOCK_SMS)
                            .map { ProtectionHold.setSwitch(applicationContext, it, newState, repo) }
                            .filterIsInstance<ProtectionHold.Outcome.Held>()
                            .firstOrNull()
                    }
                withContext(Dispatchers.Main) {
                    if (needsRole) openRoleRequest()
                    if (needsUnlock) unlockAndRun { toggle(unlocked = true) }
                    if (needsPin) openPin(PinGateActivity.ACTION_PROTECTION_OFF)
                    held?.let {
                        Toast.makeText(applicationContext, ProtectionHold.heldNotice(applicationContext, it.releaseAt), Toast.LENGTH_LONG).show()
                    }
                    updateTile()
                }
            } catch (e: Exception) {
                android.util.Log.w("CallShieldTile", "Tile toggle failed", e)
            }
        }
    }

    private fun updateTile() {
        if (qsTile == null) return
        scope.launch {
            try {
                val repo = SpamRepository.getInstance(applicationContext)
                val blockCalls = repo.blockCallsEnabled.first()
                val unscreened = CallShieldPermissions.callsUnscreened(applicationContext, blockCalls)
                val active = !unscreened && (blockCalls || repo.blockSmsEnabled.first())
                withContext(Dispatchers.Main) {
                    val currentTile = qsTile ?: return@withContext
                    currentTile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                    currentTile.label = getString(R.string.app_name)
                    currentTile.subtitle =
                        getString(
                            when {
                                unscreened -> R.string.tile_calls_unscreened
                                active -> R.string.tile_protection_on
                                else -> R.string.tile_protection_off
                            },
                        )
                    currentTile.updateTile()
                }
            } catch (e: Exception) {
                android.util.Log.w("CallShieldTile", "Tile refresh failed", e)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
