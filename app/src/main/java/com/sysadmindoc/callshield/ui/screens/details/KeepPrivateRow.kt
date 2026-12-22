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
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.KeepPrivate
import com.sysadmindoc.callshield.data.SavedContact
import com.sysadmindoc.callshield.ui.theme.CatMauve
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.hapticConfirm
import com.sysadmindoc.callshield.util.startActivitySafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Keep private" for a number saved in Contacts (#60): [keep] copies the
 * contact to the trusted list and says how many numbers it saved, and only
 * then does the contact open for the person to delete. Shows nothing until the
 * contact is found.
 */
@Composable
internal fun KeepPrivateRow(
    number: String,
    keep: suspend (SavedContact) -> Int,
    onKept: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var contact by remember(number) { mutableStateOf<SavedContact?>(null) }
    var saving by remember(number) { mutableStateOf(false) }
    LaunchedEffect(context.applicationContext, number) {
        contact = withContext(Dispatchers.IO) { KeepPrivate.contactFor(context.applicationContext, number) }
    }
    val found = contact ?: return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PremiumActionButton(
            label = stringResource(R.string.keep_private),
            icon = Icons.Default.Lock,
            color = CatMauve,
            onClick = {
                saving = true
                scope.launch {
                    val saved = keep(found)
                    saving = false
                    if (saved > 0) {
                        onKept()
                        hapticConfirm(context)
                        val message = context.resources.getQuantityString(R.plurals.keep_private_saved, saved, saved)
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                        context.startActivitySafely(KeepPrivate.openIntent(found))
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = !saving,
            outlined = true,
        )
        Text(
            stringResource(R.string.keep_private_desc),
            style = MaterialTheme.typography.bodySmall,
            color = CatSubtext,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}
