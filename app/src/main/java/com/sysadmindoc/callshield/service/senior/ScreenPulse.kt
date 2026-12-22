package com.sysadmindoc.callshield.service.senior

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.annotation.VisibleForTesting
import com.sysadmindoc.callshield.service.SHOW_OVER_LOCKED_CALL
import kotlin.math.min

/**
 * A thin bright frame around the screen's edge that fades in and out once a
 * second while a call rings (#53), for someone who watches the phone more than
 * they hear it. One cycle a second is well under the three flashes a second
 * that photosensitivity guidance warns about, and it fades rather than blinks.
 *
 * It's its own window that takes no touches, so Answer, Decline and the rest
 * of the call screen work through it. Android 12 and up refuse touches that
 * pass through another app's window drawn above a set opacity, so the window
 * stays under that. Without "Display over other apps" nothing shows. Main
 * thread only, like the session that runs it.
 */
internal class ScreenPulse(
    context: Context,
) : SeniorRingSession.Light {
    private val app = context.applicationContext
    private var frame: View? = null
    private var windowManager: WindowManager? = null
    private var animator: ValueAnimator? = null

    @VisibleForTesting
    internal val shownForTests: View? get() = frame

    @VisibleForTesting
    internal val animatorForTests: ValueAnimator? get() = animator

    override fun start() {
        if (frame != null || !Settings.canDrawOverlays(app)) return
        val manager = app.getSystemService(WindowManager::class.java) ?: return
        val view = PulseFrame(app)
        try {
            manager.addView(view, layoutParams())
        } catch (e: RuntimeException) {
            // Overlay access taken back between the check and here.
            Log.w(TAG, "Couldn't show the screen pulse", e)
            return
        }
        frame = view
        windowManager = manager
        animator =
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = HALF_CYCLE_MS
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener { view.level = it.animatedValue as Float }
                start()
            }
    }

    override fun stop() {
        animator?.cancel()
        animator = null
        val view = frame ?: return
        frame = null
        try {
            windowManager?.removeView(view)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't take the screen pulse down", e)
        }
        windowManager = null
    }

    private fun layoutParams(): WindowManager.LayoutParams =
        WindowManager
            .LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    SHOW_OVER_LOCKED_CALL,
                PixelFormat.TRANSLUCENT,
            ).apply { alpha = windowAlpha() }

    private fun windowAlpha(): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return MAX_WINDOW_ALPHA
        val limit =
            try {
                app.getSystemService(InputManager::class.java)?.maximumObscuringOpacityForTouch ?: MAX_WINDOW_ALPHA
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't read the touch opacity limit", e)
                MAX_WINDOW_ALPHA
            }
        return min(MAX_WINDOW_ALPHA, limit)
    }

    /** The frame itself: a stroke just inside the screen's edge, as bright as [level] says. */
    private class PulseFrame(
        context: Context,
    ) : View(context) {
        private val stroke = FRAME_DP * context.resources.displayMetrics.density
        private val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = stroke
                color = FRAME_COLOR
            }

        var level = 0f
            set(value) {
                field = value
                invalidate()
            }

        override fun onDraw(canvas: Canvas) {
            paint.alpha = (level * OPAQUE).toInt()
            val inset = stroke / 2
            canvas.drawRect(inset, inset, width - inset, height - inset, paint)
        }
    }

    companion object {
        private const val TAG = "ScreenPulse"

        /** Fade in for half a second, out for half a second: once a second, 1 Hz. */
        const val HALF_CYCLE_MS = 500L

        /** Under Android 12's default limit (0.8) for touches passing through another app's window. */
        const val MAX_WINDOW_ALPHA = 0.8f
        private const val FRAME_DP = 10f
        private const val OPAQUE = 255

        // A warm yellow reads on both light and dark call screens.
        private val FRAME_COLOR = Color.rgb(255, 214, 0)
    }
}
