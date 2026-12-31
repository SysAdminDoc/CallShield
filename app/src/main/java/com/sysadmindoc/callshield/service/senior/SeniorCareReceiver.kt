package com.sysadmindoc.callshield.service.senior

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.sysadmindoc.callshield.CallShieldApp
import com.sysadmindoc.callshield.service.SoundHold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The reminder alarm and a swiped-away reminder. Not exported: only this
 * app's own PendingIntents reach it. The alarm's receiver holds the wakelock
 * AlarmManager gives it until the chime and speech are over (goAsync keeps it
 * for up to about 10 seconds), so no WAKE_LOCK permission is needed.
 */
class SeniorCareReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val app = context.applicationContext
        when (intent.action) {
            MissedCallReminders.ACTION_DISMISSED -> {
                intent.getStringExtra(MissedCallReminders.EXTRA_NUMBER)?.let { MissedCallReminders.dismissed(app, it) }
            }

            MissedCallReminders.ACTION_REMIND -> {
                remind(app, goAsync())
            }
        }
    }

    private fun remind(
        app: Context,
        pending: PendingResult,
    ) {
        // An exact alarm may start a foreground service, which Android 17 needs for the
        // chime and the words; by the time the reminder plays, it's usually up.
        SoundHold.hold(app, SoundHold.REMINDER)
        CallShieldApp.appScope.launch {
            var handedOff = false
            try {
                val settings = SeniorCare.settings(app)
                // What a stopped process missed (#78): the person called back or picked up, or unlocked the phone.
                MissedCallReminders.settleFromCallLog(app)
                if (MissedCallReminders.unlockedSince(app)) MissedCallReminders.userPresent(app)
                val due = MissedCallReminders.due(app, settings)
                MissedCallReminders.restoreCard(app, settings)
                // During a call the reminder waits for the next one: its voice would talk over the conversation.
                if (due.isNotEmpty() && !SeniorCare.callOn(app)) {
                    val named = MissedCallReminders.withNames(app, due)
                    // One caller who rings as usual at night is reason enough for the usual chime.
                    val soft = due.all { NightRules.softensCall(app, settings, it.number) }
                    withContext(Dispatchers.Main) { ReminderAlert.play(app, named, settings, soft) { pending.finish() } }
                    handedOff = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Missed-call reminder failed", e)
            } finally {
                if (!handedOff) {
                    SoundHold.release(SoundHold.REMINDER)
                    pending.finish()
                }
            }
        }
    }

    private companion object {
        const val TAG = "SeniorCareReceiver"
    }
}
