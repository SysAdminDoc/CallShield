package com.sysadmindoc.callshield.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.widget.RemoteViews
import com.sysadmindoc.callshield.CallShieldApp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.local.AppDatabase
import com.sysadmindoc.callshield.i18n.LanguageFiles
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.ui.MainActivity
import com.sysadmindoc.callshield.util.relativeTimeSpan
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale

/**
 * Home screen widget.
 * Shows shield status, protection state, blocked count with trend arrow,
 * total blocked, and time since last blocked call.
 * Entire widget is clickable — opens the app, on the request for the screening
 * role when another app has it.
 */
class CallShieldWidget : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        // Hold the broadcast open for the duration of the async data load.
        // Without this the process drops to cached priority as soon as
        // onUpdate returns and can be killed mid-query, leaving the widget on
        // layout placeholders until the next 30-minute cycle.
        // Null when onUpdate is called directly rather than from a delivered
        // broadcast (Robolectric's widget host does that).
        val pendingResult: PendingResult? = goAsync()
        render(context.applicationContext, appWidgetIds).invokeOnCompletion { pendingResult?.finish() }
    }

    /** Loads the counts and pushes every widget in [appWidgetIds]; the job ends once the last one is updated. */
    private fun render(
        appContext: Context,
        appWidgetIds: IntArray,
    ): Job =
        CallShieldApp.appScope.launch {
            val manager = AppWidgetManager.getInstance(appContext)
            for (id in appWidgetIds) {
                updateWidget(appContext, manager, id)
            }
        }

    private suspend fun updateWidget(
        appContext: Context,
        manager: AppWidgetManager,
        widgetId: Int,
    ) {
        val views = RemoteViews(appContext.packageName, R.layout.widget_callshield)

        views.setOnClickPendingIntent(R.id.widget_root, tapIntent(appContext, Intent(appContext, MainActivity::class.java)))

        try {
            val text = inDefaultLocale(appContext)
            val dao = AppDatabase.getInstance(appContext).spamDao()
            val repo = SpamRepository.getInstance(appContext)

            // Calculate start-of-today and start-of-yesterday. Yesterday
            // is derived via Calendar so DST-transition days (23/25 h)
            // don't skew the trend comparison window.
            val now = System.currentTimeMillis()
            val todayCalendar =
                Calendar
                    .getInstance()
                    .apply {
                        set(Calendar.HOUR_OF_DAY, 0)
                        set(Calendar.MINUTE, 0)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
            val todayStart = todayCalendar.timeInMillis
            val yesterdayStart = todayCalendar.apply { add(Calendar.DAY_OF_YEAR, -1) }.timeInMillis

            val todayCount = dao.getBlockedCountBetweenSync(todayStart, now)
            val yesterdayCount = dao.getBlockedCountBetweenSync(yesterdayStart, todayStart)
            val totalCount = dao.getBlockedCountSinceSync(0)
            val numberFormatter = NumberFormat.getIntegerInstance()
            val localizedTodayCount = numberFormatter.format(todayCount)
            val localizedTotalCount = numberFormatter.format(totalCount)

            // Trend arrow: compare today vs yesterday
            val trendText =
                when {
                    todayCount > yesterdayCount -> text.getString(R.string.widget_today_trend_up, localizedTodayCount)
                    todayCount < yesterdayCount -> text.getString(R.string.widget_today_trend_down, localizedTodayCount)
                    else -> text.getString(R.string.widget_today_trend_same, localizedTodayCount)
                }

            // Last blocked time
            val lastTimestamp = dao.getLastBlockedTimestamp()
            val lastBlockedText = formatLastBlocked(text, lastTimestamp, now)

            // Protection status
            val callsEnabled = repo.blockCallsEnabled.first()
            val smsEnabled = repo.blockSmsEnabled.first()
            val unscreened = CallShieldPermissions.callsUnscreened(appContext, callsEnabled)
            val isActive = !unscreened && (callsEnabled || smsEnabled)
            if (unscreened) views.setOnClickPendingIntent(R.id.widget_root, tapIntent(appContext, MainActivity.screeningRoleIntent(appContext)))

            views.setTextViewText(R.id.widget_blocked_today, localizedTodayCount)
            views.setTextViewText(R.id.widget_trend, trendText)
            views.setTextViewText(
                R.id.widget_total,
                text.getString(R.string.widget_total_blocked, localizedTotalCount),
            )
            views.setTextViewText(R.id.widget_last_blocked, lastBlockedText)

            // Update status text and title color based on protection state.
            // Resolve the accent via getColor so it picks the light/dark variant
            // (values / values-night) that matches the launcher configuration.
            val accent =
                if (isActive) {
                    appContext.getColor(R.color.widget_status_active)
                } else {
                    appContext.getColor(R.color.widget_status_off)
                }
            views.setTextViewText(
                R.id.widget_status,
                text.getString(
                    when {
                        unscreened -> R.string.widget_calls_unscreened
                        isActive -> R.string.widget_protection_active
                        else -> R.string.widget_protection_off
                    },
                ),
            )
            views.setTextColor(R.id.widget_title, accent)
            views.setTextColor(R.id.widget_status, accent)

            manager.updateAppWidget(widgetId, views)
        } catch (_: Exception) {
            // Leave whatever the widget is currently showing. Pushing the
            // freshly-inflated RemoteViews here would replace real counts with
            // the layout's "0 blocked / never" placeholders.
        }
    }

    private fun tapIntent(
        appContext: Context,
        intent: Intent,
    ): PendingIntent = PendingIntent.getActivity(appContext, 0, intent, PendingIntent.FLAG_IMMUTABLE)

    /**
     * Formats the last-blocked timestamp into a human-readable relative string.
     */
    private fun formatLastBlocked(
        context: Context,
        timestamp: Long?,
        now: Long,
    ): String {
        if (timestamp == null || timestamp == 0L) {
            return context.getString(R.string.widget_last_never)
        }
        return relativeTimeSpan(timestamp, now, abbreviate = true)
            ?.let { context.getString(R.string.widget_last_ago, it) }
            ?: context.getString(R.string.widget_last_just_now)
    }

    companion object {
        /**
         * Re-renders every placed widget directly and returns the job doing
         * it, or null when none is placed. This used to broadcast
         * ACTION_APPWIDGET_UPDATE to this provider; Android 17 QPR2 no longer
         * lets a broadcast an app sends to itself raise the sender's
         * priority, and most refreshes come from background syncs.
         */
        fun refreshAll(context: Context): Job? {
            val appContext = context.applicationContext
            val ids =
                AppWidgetManager
                    .getInstance(appContext)
                    .getAppWidgetIds(ComponentName(appContext, CallShieldWidget::class.java))
            if (ids.isEmpty()) return null
            return CallShieldWidget().render(appContext, ids)
        }
    }

    /**
     * [context] with its resources in [Locale.getDefault], the locale
     * DateUtils and NumberFormat use. Before Android 13 an in-app language
     * moves the default but not the application's resources, so the widget
     * could say "Last: 5分钟前".
     */
    private fun inDefaultLocale(context: Context): Context {
        val locale = Locale.getDefault()
        val config = context.resources.configuration
        if (config.locales[0] == locale) return context
        // A configuration context isn't the Application, so it needs the language file put over it.
        return LanguageFiles.wrap(context.createConfigurationContext(Configuration(config).apply { setLocale(locale) }))
    }
}
