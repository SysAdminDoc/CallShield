package com.sysadmindoc.callshield.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.text.buildSpannedString
import androidx.core.text.scale
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy.TrustedPerson
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.service.LockScreenCall
import com.sysadmindoc.callshield.util.startActivitySafely

/**
 * The emergency contacts at full size, over the lock screen (#80). It opens
 * from the notification, and shows only what that already shows: the names and
 * numbers someone chose to put there.
 *
 * Plain views and fixed colours: before the phone is first unlocked the app's
 * own theme setting can't be read yet.
 */
class LockScreenCallActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = LockScreenCall.read(this)
        if (!settings.active) {
            finish()
            return
        }
        setContentView(content(settings.people))
    }

    private fun content(people: List<TrustedPerson>): ScrollView {
        val padding = dp(20f)
        val list =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(padding, padding, padding, padding)
                addView(
                    TextView(context).apply {
                        text = applicationContext.getString(R.string.lock_screen_call_title)
                        textSize = 26f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(Color.WHITE)
                    },
                )
                people.forEach { person ->
                    if (LockScreenCall.needsEmergencyButton(applicationContext, person.number)) {
                        addView(note(LockScreenCall.emergencyNote(applicationContext, person.number)))
                        return@forEach
                    }
                    addView(
                        button(callLabel(person), CALL_COLOR) { call(person) }.apply {
                            contentDescription = LockScreenCall.label(applicationContext, person)
                            minHeight = dp(CALL_HEIGHT_DP)
                        },
                    )
                }
                addView(button(applicationContext.getString(R.string.lock_screen_call_close), CLOSE_COLOR) { finish() })
            }
        return ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            fitsSystemWindows = true
            isFillViewport = true
            addView(list)
        }
    }

    private fun note(line: String): TextView =
        TextView(this).apply {
            text = line
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding(0, dp(16f), 0, 0)
        }

    private fun callLabel(person: TrustedPerson): CharSequence =
        buildSpannedString {
            append(LockScreenCall.label(applicationContext, person))
            if (person.name.isNotBlank()) {
                append("\n")
                scale(NUMBER_SCALE) { append(PhoneFormatter.formatIsolated(person.number)) }
            }
        }

    private fun call(person: TrustedPerson) {
        if (!LockScreenCall.call(applicationContext, person.number)) {
            // CallShield may not call by itself, so the dialer has to, and that's behind the lock.
            getSystemService(KeyguardManager::class.java)?.takeIf { it.isKeyguardLocked }?.requestDismissKeyguard(this, null)
            startActivitySafely(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", person.number, null)))
        }
        finish()
    }

    private fun button(
        label: CharSequence,
        color: Int,
        onClick: () -> Unit,
    ): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            stateListAnimator = null
            minHeight = dp(CLOSE_HEIGHT_DP)
            background =
                GradientDrawable().apply {
                    cornerRadius = dp(CORNER_DP).toFloat()
                    setColor(color)
                }
            layoutParams =
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16f) }
            setOnClickListener { onClick() }
        }

    private fun dp(value: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).toInt()

    private companion object {
        /** White text on it is 5:1 (WCAG AA). */
        val CALL_COLOR = Color.rgb(0x1B, 0x7F, 0x4B)
        val CLOSE_COLOR = Color.rgb(0x33, 0x33, 0x3D)
        const val CALL_HEIGHT_DP = 112f
        const val CLOSE_HEIGHT_DP = 72f
        const val CORNER_DP = 14f
        const val NUMBER_SCALE = 0.75f
    }
}
