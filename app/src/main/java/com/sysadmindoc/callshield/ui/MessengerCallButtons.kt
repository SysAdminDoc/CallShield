package com.sysadmindoc.callshield.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.MessengerApp
import com.sysadmindoc.callshield.data.MessengerCalls
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatMauve
import com.sysadmindoc.callshield.ui.theme.CatOverlay
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.ShapeLg
import com.sysadmindoc.callshield.util.startActivitySafely
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A messenger button as this phone shows the app: its own label and icon (#57). */
@Immutable
internal data class MessengerCallOption(
    val app: MessengerApp,
    val label: String,
    val icon: ImageBitmap?,
)

private const val ICON_PX = 64

/**
 * The installed catalog apps that aren't [switchedOff], with the label and
 * icon PackageManager gives them. Reads PackageManager, so run it off the
 * main thread.
 */
@Suppress("TooGenericExceptionCaught")
internal fun messengerCallOptions(
    packageManager: PackageManager,
    switchedOff: Set<String>,
): List<MessengerCallOption> =
    MessengerApp.entries.filter { it.packageName !in switchedOff }.mapNotNull { app ->
        val info =
            try {
                packageManager.getApplicationInfo(app.packageName, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                return@mapNotNull null
            }
        val label = packageManager.getApplicationLabel(info).toString().ifBlank { app.stableName }
        val icon =
            try {
                packageManager.getApplicationIcon(info).toBitmap(ICON_PX, ICON_PX).asImageBitmap()
            } catch (e: Exception) {
                android.util.Log.w("MessengerCalls", "No icon for ${app.packageName}", e)
                null
            }
        MessengerCallOption(app, label, icon)
    }

/** [messengerCallOptions] looked up off the main thread; empty until it's done. */
@Composable
internal fun rememberMessengerCallOptions(switchedOff: Set<String>): List<MessengerCallOption> {
    val context = LocalContext.current
    val options by produceState(initialValue = emptyList<MessengerCallOption>(), switchedOff) {
        value = withContext(Dispatchers.IO) { messengerCallOptions(context.packageManager, switchedOff) }
    }
    return options
}

/** [options] with [preferred]'s app first, the way the buttons show for that number. */
internal fun List<MessengerCallOption>.preferredFirst(preferred: String?): List<MessengerCallOption> {
    val first = firstOrNull { it.app.packageName == preferred } ?: return this
    return listOf(first) + (this - first)
}

/**
 * Starts a call to [number] in [app]: the contact's own call row when there
 * is one, else a chat with the number or the app. A toast says so when
 * nothing opens. [number] should be in international form. [onStarted] runs
 * only when something opened.
 */
internal fun Context.startMessengerCall(
    scope: CoroutineScope,
    app: MessengerApp,
    label: String,
    number: String,
    onStarted: () -> Unit = {},
) {
    val context = this
    scope.launch {
        val canReadContacts =
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val target =
            withContext(Dispatchers.IO) {
                val homes = PhoneIdentityCanonicalizer.cachedHomeRegions(context)
                MessengerCalls.target(app, number, canReadContacts, context.contentResolver, context.packageManager, homes)
            }
        val unavailable = { Toast.makeText(context, context.getString(R.string.messenger_call_unavailable, label), Toast.LENGTH_SHORT).show() }
        if (target == null) {
            unavailable()
        } else if (context.startActivitySafely(target.intent, onFailure = unavailable)) {
            onStarted()
        }
    }
}

/** The color a messenger's button is told apart by, beside its icon and name. */
@Composable
internal fun MessengerApp.buttonColor(): Color =
    when (this) {
        MessengerApp.WHATSAPP -> CatGreen
        MessengerApp.TELEGRAM -> CatBlue
        MessengerApp.MAX -> CatMauve
    }

@Composable
private fun MessengerIcon(
    option: MessengerCallOption,
    size: Dp,
    tint: Color,
) {
    val icon = option.icon
    if (icon != null) {
        // Decorative: the label next to it names the app.
        Image(icon, contentDescription = null, modifier = Modifier.size(size))
    } else {
        Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, tint = tint, modifier = Modifier.size(size))
    }
}

/**
 * A large call button for one messenger: the app's icon and name, in its
 * color. [primary] fills it, for a number that calls in this app first.
 */
@Composable
internal fun MessengerCallButton(
    option: MessengerCallOption,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    minHeight: Dp = 44.dp,
) {
    val color = option.app.buttonColor()
    val shape = RoundedCornerShape(ShapeLg)
    val content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
        MessengerIcon(option, size = 20.dp, tint = if (primary) MaterialTheme.colorScheme.onPrimary else color)
        Spacer(Modifier.width(8.dp))
        Text(
            option.label,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
    val tagged = modifier.heightIn(min = minHeight).testTag(MESSENGER_CALL_TAG_PREFIX + option.app.packageName)
    if (primary) {
        Button(
            onClick = onClick,
            shape = shape,
            colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = MaterialTheme.colorScheme.onPrimary),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
            modifier = tagged,
            content = content,
        )
    } else {
        OutlinedButton(
            onClick = onClick,
            shape = shape,
            border = BorderStroke(1.dp, color.copy(alpha = 0.5f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = color),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
            modifier = tagged,
            content = content,
        )
    }
}

/** The small version for a call row's action strip, next to Copy and Detail. */
@Composable
internal fun MessengerCallCompactButton(
    option: MessengerCallOption,
    onClick: () -> Unit,
) {
    val color = option.app.buttonColor()
    TextButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 34.dp).testTag(MESSENGER_CALL_TAG_PREFIX + option.app.packageName),
        shape = RoundedCornerShape(ShapeLg),
        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 0.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = color),
    ) {
        MessengerIcon(option, size = 16.dp, tint = color)
        Spacer(Modifier.width(5.dp))
        Text(
            option.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * "Use by default" for one number: Phone, or one of the messengers, whose
 * button then comes first and filled on this number's page (#57).
 */
@Composable
internal fun MessengerDefaultChooser(
    options: List<MessengerCallOption>,
    preferred: String?,
    onChoose: (packageName: String?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val current = options.firstOrNull { it.app.packageName == preferred }?.label ?: stringResource(R.string.messenger_call_phone)
    val description = stringResource(R.string.cd_messenger_call_default)
    Box {
        TextButton(
            onClick = { open = true },
            modifier = Modifier.testTag(MESSENGER_DEFAULT_CHOOSER_TAG).semantics { contentDescription = description },
        ) {
            Text(
                stringResource(R.string.messenger_call_default, current),
                style = MaterialTheme.typography.labelMedium,
                color = CatSubtext,
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val choices = listOf<Pair<String?, String>>(null to stringResource(R.string.messenger_call_phone)) + options.map { it.app.packageName to it.label }
            choices.forEach { (packageName, label) ->
                val chosen = packageName == preferred || (packageName == null && options.none { it.app.packageName == preferred })
                DropdownMenuItem(
                    text = { Text(label) },
                    leadingIcon = {
                        if (packageName == null) {
                            Icon(Icons.Default.Phone, contentDescription = null, tint = CatGreen)
                        } else {
                            options.firstOrNull { it.app.packageName == packageName }?.let { MessengerIcon(it, 20.dp, it.app.buttonColor()) }
                        }
                    },
                    trailingIcon = { if (chosen) Icon(Icons.Default.Check, contentDescription = null, tint = CatOverlay) },
                    // The check mark is decorative; TalkBack hears the choice as selected.
                    modifier =
                        Modifier
                            .testTag(MESSENGER_DEFAULT_CHOICE_TAG_PREFIX + (packageName ?: MESSENGER_DEFAULT_PHONE))
                            .semantics { selected = chosen },
                    onClick = {
                        open = false
                        onChoose(packageName)
                    },
                )
            }
        }
    }
}

internal const val MESSENGER_CALL_TAG_PREFIX = "messenger_call_"
internal const val MESSENGER_DEFAULT_CHOOSER_TAG = "messenger_default_chooser"
internal const val MESSENGER_DEFAULT_CHOICE_TAG_PREFIX = "messenger_default_choice_"
internal const val MESSENGER_DEFAULT_PHONE = "phone"
