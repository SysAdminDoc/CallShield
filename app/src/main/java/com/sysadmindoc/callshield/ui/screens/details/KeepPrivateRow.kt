package com.sysadmindoc.callshield.ui.screens.details

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.KeepPrivate
import com.sysadmindoc.callshield.data.SavedContact
import com.sysadmindoc.callshield.ui.theme.CatMauve
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatYellow
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.hapticConfirm
import com.sysadmindoc.callshield.util.startActivitySafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Keep private" for a number saved in Contacts (#60): [keep] copies the
 * contact to the trusted list and says how that went, or null when it failed.
 * The contact opens for the person to delete only when every number was saved.
 * Otherwise the row says to keep it. Shows nothing until the contact is found.
 */
@Composable
internal fun KeepPrivateRow(
    number: String,
    keep: suspend (SavedContact) -> KeepPrivate.Copied?,
    onKept: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var contact by remember(number) { mutableStateOf<SavedContact?>(null) }
    var saving by remember(number) { mutableStateOf(false) }
    var partly by remember(number) { mutableStateOf<KeepPrivate.Copied?>(null) }
    LaunchedEffect(context.applicationContext, number) {
        contact = withContext(Dispatchers.IO) { KeepPrivate.contactFor(context.applicationContext, number) }
    }
    val found = contact ?: return
    val savedMessage = stringResource(R.string.keep_private_saved)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PremiumActionButton(
            label = stringResource(R.string.keep_private),
            icon = Icons.Default.Lock,
            color = CatMauve,
            onClick = {
                saving = true
                scope.launch {
                    val copied = keep(found)
                    saving = false
                    if (copied == null) return@launch
                    partly = copied.takeUnless { it.all }
                    if (copied.saved > 0) onKept()
                    if (copied.all) {
                        hapticConfirm(context)
                        Toast.makeText(context, savedMessage, Toast.LENGTH_LONG).show()
                        context.startActivitySafely(KeepPrivate.openIntent(found))
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = !saving,
            outlined = true,
        )
        val left = partly
        Text(
            when {
                left == null -> stringResource(R.string.keep_private_desc)
                left.saved == 0 -> stringResource(R.string.keep_private_none)
                else -> stringResource(R.string.keep_private_partly, left.saved, left.total)
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (left == null) CatSubtext else CatYellow,
            modifier =
                Modifier
                    .padding(horizontal = 4.dp)
                    .semantics { if (left != null) liveRegion = LiveRegionMode.Polite },
        )
    }
}
