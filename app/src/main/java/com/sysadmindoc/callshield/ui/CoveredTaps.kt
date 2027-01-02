package com.sysadmindoc.callshield.ui

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import com.sysadmindoc.callshield.R

/** How much of CallShield another app's window hid when a touch began. */
internal enum class TapCover { NONE, PARTLY, FULLY }

/**
 * Keeps another app's window from steering a tap that lowers protection. Such a
 * window can show one thing and let the tap fall through to a button under it,
 * so a tap with something right over it is refused. A window elsewhere on the
 * screen is mostly harmless (a chat bubble, an edge panel), so there the first
 * tap only warns, and a second one soon after goes through.
 *
 * Android never counts the system's own windows or CallShield's. TalkBack and a
 * keyboard press a button without a touch, which counts as clear.
 */
internal class CoveredTaps(
    private val context: Context,
) {
    private var cover = TapCover.NONE
    private var warnedAt: Long? = null

    /** Notes the cover as a touch begins. Never takes the touch, so the list under it still scrolls. */
    fun touched(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cover =
                when {
                    event.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED != 0 -> TapCover.FULLY
                    event.flags and MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED != 0 -> TapCover.PARTLY
                    else -> TapCover.NONE
                }
        }
        return false
    }

    /** The last touch's cover, read once, so a press with no touch after it isn't judged by it. */
    fun take(): TapCover = cover.also { cover = TapCover.NONE }

    /** Whether a tap under [cover] may lower protection. Says why when it may not. */
    fun allowed(cover: TapCover = take()): Boolean =
        when (cover) {
            TapCover.NONE -> {
                true
            }

            TapCover.FULLY -> {
                say(R.string.covered_tap_refused)
                false
            }

            TapCover.PARTLY -> {
                val now = SystemClock.uptimeMillis()
                val warned = warnedAt?.let { now - it <= SECOND_TAP_MS } == true
                warnedAt = if (warned) null else now
                if (!warned) say(R.string.covered_tap_again)
                warned
            }
        }

    private fun say(
        @StringRes message: Int,
    ) = Toast.makeText(context, context.getString(message), Toast.LENGTH_LONG).show()

    private companion object {
        /** How long after the warning a second tap counts as meant. */
        const val SECOND_TAP_MS = 10_000L
    }
}

@Composable
internal fun rememberCoveredTaps(): CoveredTaps {
    val context = LocalContext.current
    return remember(context) { CoveredTaps(context) }
}

/** Lets [taps] see each touch that begins here, before the buttons inside do. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.watchCover(taps: CoveredTaps): Modifier = pointerInteropFilter(onTouchEvent = taps::touched)
