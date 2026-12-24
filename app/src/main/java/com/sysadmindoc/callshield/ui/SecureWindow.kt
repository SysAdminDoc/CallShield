package com.sysadmindoc.callshield.ui

import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.util.WeakHashMap

/** How many things on each window's screen are private right now. Main thread only. */
private val privateItems = WeakHashMap<Window, Int>()

/**
 * Keeps the screen this is called on out of screenshots, recordings and screen
 * sharing for as long as the caller stays on it. Call it beside a Settings PIN
 * field, a trusted number's private name or its question, so a caller who has
 * talked someone into sharing their screen sees a blank one there.
 *
 * Several can be up at once (two named rows, or the old and the new screen
 * during a change of tab), so the window goes back to normal after the last.
 *
 * A dialog or bottom sheet has a window of its own and sets its flags again on
 * every change, so those take [SecureDialogProperties] or [SecureSheetProperties].
 */
@Composable
internal fun SecureWindow() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val before = privateItems[window] ?: 0
        privateItems[window] = before + 1
        if (before == 0) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            val left = (privateItems[window] ?: 1) - 1
            if (left > 0) {
                privateItems[window] = left
            } else {
                privateItems.remove(window)
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }
}

/** For a dialog that shows what [SecureWindow] describes. */
internal val SecureDialogProperties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

/** For a bottom sheet that shows what [SecureWindow] describes. */
@OptIn(ExperimentalMaterial3Api::class)
internal val SecureSheetProperties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn)
