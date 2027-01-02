package com.sysadmindoc.callshield.service.senior

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.service.CallPlacer
import com.sysadmindoc.callshield.service.CallerIdOverlayPalette
import com.sysadmindoc.callshield.service.OVERLAY_CORNER_DP
import com.sysadmindoc.callshield.service.overlayPaletteFor
import com.sysadmindoc.callshield.ui.theme.AppThemeMode
import com.sysadmindoc.callshield.util.relativeTimeSpan

/**
 * A missed call as a large card over whatever is on the screen (#78), for
 * someone who doesn't know the notification shade: who called, how long ago,
 * Call back and OK. It stays until one of them is tapped, the caller is talked
 * to, or the notification is dealt with, and shows the latest caller first.
 *
 * It needs "Display over other apps". Android keeps such windows under the lock
 * screen, where the notification shows instead, so the card is there once the
 * phone is unlocked. It gets out of the way while a call rings or is on. Its
 * views and its list live on the main thread; the names in it are never stored.
 */
internal object MissedCallCard {
    private const val TAG = "MissedCallCard"

    /** How often "5 minutes ago" is brought up to date. */
    private const val TICK_MS = 30_000L

    /** How soon to look again whether the call the card gave way to is over. */
    private const val CALL_CHECK_MS = 2_000L
    private const val BUTTON_CORNER_DP = 10f
    private const val BUTTON_HEIGHT_DP = 72f

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var calls: List<MissedCall> = emptyList()
    private var paused = false
    private var app: Context? = null
    private var card: View? = null
    private var shown: Shown? = null
    private var ago: TextView? = null
    private var windowManager: WindowManager? = null
    private val tick = Runnable { refresh() }
    private val checkCall = Runnable { app?.let(::resume) }

    /** What the card on the screen was built for; anything else needs a new one. */
    private data class Shown(
        val call: MissedCall,
        val others: Int,
        val landscape: Boolean,
    )

    internal val shownForTests: View? get() = card

    /** Forgets a card left from another test's window manager. */
    internal fun resetForTests() {
        main.removeCallbacks(tick)
        main.removeCallbacks(checkCall)
        calls = emptyList()
        paused = false
        card = null
        shown = null
        ago = null
        windowManager = null
        app = null
    }

    fun canShow(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** Shows [open], names opened, in place of whatever the card had. */
    fun show(
        context: Context,
        open: List<MissedCall>,
    ) = onMain {
        app = context.applicationContext
        calls = open
        // A process started just for an alarm never heard a call begin or end.
        paused = SeniorCare.callOn(context)
        if (paused) checkCallLater()
        render()
    }

    /** One more missed call, or a newer one from the same number. */
    fun add(
        context: Context,
        call: MissedCall,
    ) = onMain {
        app = context.applicationContext
        calls = ReminderBook.remove(calls, call.number, ::sameNumber) + call
        render()
    }

    /** Drops every caller that isn't in [left]. */
    fun keepOnly(left: List<MissedCall>) =
        onMain {
            calls = calls.filter { call -> left.any { sameNumber(it.number, call.number) } }
            render()
        }

    private fun sameNumber(
        first: String,
        second: String,
    ): Boolean = ReminderBook.sameNumber(first, second, app?.let(PhoneIdentityCanonicalizer::cachedHomeRegions).orEmpty())

    /** A call rings or is on: the card would cover its buttons. */
    fun pause() =
        onMain {
            paused = true
            render()
        }

    /** The call may be over. While the phone still says it isn't, the card waits and asks again. */
    fun resume(context: Context) =
        onMain {
            if (!paused) return@onMain
            app = context.applicationContext
            if (SeniorCare.callOn(context)) {
                checkCallLater()
                return@onMain
            }
            paused = false
            render()
        }

    /** Brings "5 minutes ago" up to date. */
    fun refresh() = onMain { render() }

    /** Builds the card again, for its buttons in another language. */
    fun rebuild() =
        onMain {
            shown = null
            render()
        }

    private fun checkCallLater() {
        main.removeCallbacks(checkCall)
        main.postDelayed(checkCall, CALL_CHECK_MS)
    }

    private fun render() {
        main.removeCallbacks(tick)
        val context = app ?: return
        val latest = calls.maxByOrNull { it.missedAt }
        if (latest == null || paused || !canShow(context)) {
            hide()
            return
        }
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val wanted = Shown(latest, others = calls.size - 1, landscape)
        if (card == null || shown != wanted) {
            hide()
            if (!put(context, wanted)) return
        }
        ago?.text = missedText(context, latest)
        main.postDelayed(tick, TICK_MS)
    }

    private fun put(
        context: Context,
        wanted: Shown,
    ): Boolean {
        val manager = context.getSystemService(WindowManager::class.java) ?: return false
        val view = build(context, wanted)
        val params =
            WindowManager
                .LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP
                    title = TAG
                }
        try {
            manager.addView(view, params)
        } catch (e: RuntimeException) {
            // Overlay access taken back between the check and here; the notification is still up.
            Log.w(TAG, "Couldn't show the missed-call card", e)
            ago = null
            return false
        }
        card = view
        shown = wanted
        windowManager = manager
        return true
    }

    private fun hide() {
        val view = card ?: return
        card = null
        shown = null
        ago = null
        try {
            windowManager?.removeView(view)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't remove the missed-call card", e)
        }
        windowManager = null
    }

    private fun missedText(
        context: Context,
        call: MissedCall,
    ): String {
        val time = relativeTimeSpan(call.missedAt, System.currentTimeMillis()) ?: context.getString(R.string.senior_card_just_now)
        return if (call.count > 1) {
            context.resources.getQuantityString(R.plurals.senior_card_missed_calls, call.count, call.count, time)
        } else {
            context.getString(R.string.senior_card_missed_call, time)
        }
    }

    private fun build(
        context: Context,
        wanted: Shown,
    ): View {
        val call = wanted.call
        val systemDark =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val palette = overlayPaletteFor(AppThemeMode.fromStorage(SpamRepository.cachedAppTheme(context)), systemDark)
        val content =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                // Android 11 and later put the card under the status bar; before that it starts behind it.
                val top = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) 20f else 44f
                setPadding(context.dp(20f).toInt(), context.dp(top).toInt(), context.dp(20f).toInt(), context.dp(20f).toInt())
                addView(
                    TextView(context).apply {
                        text = call.name
                        textSize = 32f
                        typeface = Typeface.DEFAULT_BOLD
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(palette.text)
                    },
                )
                ago =
                    TextView(context).apply {
                        textSize = 24f
                        setTextColor(palette.text)
                        setPadding(0, context.dp(4f).toInt(), 0, context.dp(4f).toInt())
                    }
                addView(ago)
                if (wanted.others > 0) {
                    addView(
                        TextView(context).apply {
                            text = context.resources.getQuantityString(R.plurals.senior_card_more_callers, wanted.others, wanted.others)
                            textSize = 20f
                            setTextColor(palette.subtext)
                        },
                    )
                }
                addView(
                    LinearLayout(context).apply {
                        // Side by side on a phone lying on its side, where one under the other would run off the screen.
                        orientation = if (wanted.landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                        addView(callBackButton(context, call, palette).placed(context, wanted.landscape))
                        addView(okButton(context, call, palette).placed(context, wanted.landscape, second = true))
                    },
                )
            }
        // It scrolls when a large font makes it taller than the screen, so OK can always be reached.
        return ScrollView(context).apply {
            addView(content)
            accessibilityPaneTitle = context.getString(R.string.senior_missed_call_title, call.name)
            background =
                GradientDrawable().apply {
                    setColor(palette.background)
                    val radius = context.dp(OVERLAY_CORNER_DP)
                    cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, radius, radius, radius, radius)
                    // The app under it can be the same colour.
                    setStroke(context.dp(2f).toInt(), palette.primary)
                }
        }
    }

    private fun Button.placed(
        context: Context,
        landscape: Boolean,
        second: Boolean = false,
    ): Button =
        apply {
            val width = if (landscape) 0 else ViewGroup.LayoutParams.MATCH_PARENT
            layoutParams =
                LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT, if (landscape) 1f else 0f).apply {
                    topMargin = context.dp(12f).toInt()
                    if (landscape && second) marginStart = context.dp(12f).toInt()
                }
        }

    /** Solid, and the only one of its colour, so it's found at a glance. */
    private fun callBackButton(
        context: Context,
        call: MissedCall,
        palette: CallerIdOverlayPalette,
    ): Button =
        button(context, context.getString(R.string.post_call_call_back), palette.background).apply {
            background = shape(context) { setColor(palette.primary) }
            contentDescription = context.getString(R.string.senior_card_call_back_to, call.name)
            setOnClickListener {
                MissedCallReminders.dismissed(context, call.number)
                CallPlacer.placeOrDial(context, call.number)
            }
        }

    private fun okButton(
        context: Context,
        call: MissedCall,
        palette: CallerIdOverlayPalette,
    ): Button =
        button(context, context.getString(R.string.senior_card_ok), palette.text).apply {
            background =
                shape(context) {
                    setColor(palette.surfaceVariant)
                    setStroke(context.dp(1.5f).toInt().coerceAtLeast(1), palette.subtext)
                }
            contentDescription = context.getString(R.string.senior_card_ok_for, call.name)
            setOnClickListener { MissedCallReminders.dismissed(context, call.number) }
        }

    private fun button(
        context: Context,
        label: String,
        color: Int,
    ): Button =
        Button(context).apply {
            text = label
            isAllCaps = false
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(color)
            stateListAnimator = null
            minHeight = context.dp(BUTTON_HEIGHT_DP).toInt()
            minimumHeight = minHeight
        }

    private fun shape(
        context: Context,
        style: GradientDrawable.() -> Unit,
    ): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = context.dp(BUTTON_CORNER_DP)
            style()
        }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun Context.dp(value: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
}
