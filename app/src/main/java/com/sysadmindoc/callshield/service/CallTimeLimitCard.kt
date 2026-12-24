package com.sysadmindoc.callshield.service

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.ui.CallInsteadActivity
import com.sysadmindoc.callshield.ui.theme.AppThemeMode
import kotlin.math.ceil

/**
 * The call time limit's warning as a large card over the call screen (#60),
 * for someone who won't notice a notification. It needs "Display over other
 * apps"; without it the notification warns alone, as before. The card offers
 * what the notification does and nothing more, and goes when the call ends, a
 * button is tapped, or the time is up. It sits at the top, clear of the call
 * screen's hang-up button. Its views live on the main thread.
 */
internal object CallTimeLimitCard : CallTimeLimit.WarningCard {
    private const val TAG = "CallTimeLimitCard"
    private const val TICK_MS = 1_000L

    /** How long a card stays past the limit when the call somehow carries on. */
    private const val GRACE_MS = 5_000L
    private const val TINT_ALPHA = 0x2E

    /** On the app's corner scale, a step inside the card's [OVERLAY_CORNER_DP]. */
    private const val BUTTON_CORNER_DP = 10f

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var card: View? = null
    private var countdown: TextView? = null
    private var windowManager: WindowManager? = null
    private var deadline = 0L
    private val tick = Runnable { update() }

    internal val shownForTests: View? get() = card

    /** Forgets a card left from another test's window manager. */
    internal fun resetForTests() {
        main.removeCallbacks(tick)
        card = null
        countdown = null
        windowManager = null
    }

    override fun show(
        context: Context,
        deadline: Long,
        canExtend: Boolean,
        callInstead: CallTimeLimitPolicy.TrustedPerson?,
        reminder: String,
    ) {
        val app = context.applicationContext
        main.post { showNow(app, deadline, canExtend, callInstead, reminder) }
    }

    override fun hide(context: Context) {
        main.post { hideNow() }
    }

    private fun showNow(
        app: Context,
        deadline: Long,
        canExtend: Boolean,
        callInstead: CallTimeLimitPolicy.TrustedPerson?,
        reminder: String,
    ) {
        hideNow()
        if (!Settings.canDrawOverlays(app)) return
        val manager = app.getSystemService(WindowManager::class.java) ?: return
        val view = build(app, canExtend, callInstead, reminder)
        val params =
            WindowManager
                .LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        SHOW_OVER_LOCKED_CALL or
                        secureFlag(reminder.isNotBlank()),
                    PixelFormat.TRANSLUCENT,
                ).apply { gravity = Gravity.TOP }
        try {
            manager.addView(view, params)
        } catch (e: RuntimeException) {
            // Overlay access taken back between the check and here; the notification still warns.
            Log.w(TAG, "Couldn't show the warning card", e)
            countdown = null
            return
        }
        card = view
        windowManager = manager
        this.deadline = deadline
        update()
    }

    private fun hideNow() {
        main.removeCallbacks(tick)
        val view = card ?: return
        card = null
        countdown = null
        try {
            windowManager?.removeView(view)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't remove the warning card", e)
        }
        windowManager = null
    }

    private fun update() {
        val text = countdown ?: return
        val left = deadline - CallTimeLimit.clock()
        if (left <= -GRACE_MS) {
            hideNow()
            return
        }
        val seconds = ceil(left.coerceAtLeast(0L) / 1_000.0).toInt()
        text.text = text.resources.getQuantityString(R.plurals.call_time_limit_card_countdown, seconds, seconds)
        main.postDelayed(tick, TICK_MS)
    }

    private fun build(
        app: Context,
        canExtend: Boolean,
        callInstead: CallTimeLimitPolicy.TrustedPerson?,
        reminder: String,
    ): View {
        val systemDark =
            app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val palette = overlayPaletteFor(AppThemeMode.fromStorage(SpamRepository.cachedAppTheme(app)), systemDark)
        return LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            background =
                GradientDrawable().apply {
                    setColor(palette.background)
                    val radius = app.dp(OVERLAY_CORNER_DP)
                    cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, radius, radius, radius, radius)
                }
            setPadding(app.dp(20f).toInt(), app.dp(44f).toInt(), app.dp(20f).toInt(), app.dp(20f).toInt())
            countdown =
                TextView(app).apply {
                    textSize = 30f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(palette.warning)
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
            addView(countdown)
            addView(
                TextView(app).apply {
                    text = app.getString(R.string.call_time_limit_warning_text)
                    textSize = 20f
                    setTextColor(palette.text)
                    setPadding(0, app.dp(6f).toInt(), 0, app.dp(6f).toInt())
                },
            )
            reminder.trim().takeIf { it.isNotEmpty() }?.let { question ->
                addView(
                    TextView(app).apply {
                        text = app.getString(R.string.overlay_trusted_reminder, question)
                        textSize = 20f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(palette.background)
                        background =
                            GradientDrawable().apply {
                                setColor(palette.text)
                                cornerRadius = app.dp(8f)
                            }
                        setPadding(app.dp(12f).toInt(), app.dp(8f).toInt(), app.dp(12f).toInt(), app.dp(8f).toInt())
                        layoutParams =
                            LinearLayout
                                .LayoutParams(
                                    LinearLayout.LayoutParams.MATCH_PARENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT,
                                ).apply { bottomMargin = app.dp(8f).toInt() }
                    },
                )
            }
            if (canExtend) {
                addView(button(app, app.getString(R.string.call_time_limit_extend), palette.primary) { extend(app) })
            }
            callInstead?.let { person ->
                addView(
                    button(app, app.getString(R.string.call_time_limit_call_instead, person.label), palette.blue) {
                        callInstead(app, person)
                    },
                )
            }
            addView(button(app, app.getString(R.string.overlay_action_dismiss), palette.subtext) { hideNow() })
        }
    }

    private fun button(
        app: Context,
        label: String,
        color: Int,
        onClick: () -> Unit,
    ): Button =
        Button(app).apply {
            text = label
            isAllCaps = false
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(color)
            stateListAnimator = null
            background =
                GradientDrawable().apply {
                    setColor((color and 0x00FFFFFF) or (TINT_ALPHA shl 24))
                    cornerRadius = app.dp(BUTTON_CORNER_DP)
                    setStroke(app.dp(1.5f).toInt().coerceAtLeast(1), color)
                }
            minHeight = app.dp(60f).toInt()
            layoutParams =
                LinearLayout
                    .LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = app.dp(10f).toInt() }
            setOnClickListener { onClick() }
        }

    private fun extend(app: Context) {
        hideNow()
        if (CallTimeLimit.extend(app)) {
            Toast.makeText(app, R.string.call_time_limit_extended, Toast.LENGTH_SHORT).show()
        }
    }

    private fun callInstead(
        app: Context,
        person: CallTimeLimitPolicy.TrustedPerson,
    ) {
        hideNow()
        // The same screen as the notification's action: it ends this call before the dialer opens.
        try {
            app.startActivity(
                Intent(app, CallInsteadActivity::class.java)
                    .putExtra(CallInsteadActivity.EXTRA_NUMBER, person.number)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't open Call instead", e)
            Toast.makeText(app, R.string.action_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun Context.dp(value: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
}
