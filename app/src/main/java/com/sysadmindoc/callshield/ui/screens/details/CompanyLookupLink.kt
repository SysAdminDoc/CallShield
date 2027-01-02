@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Business
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.util.launchViewUrlSafely

internal const val BRAZIL_COMPANY_LOOKUP_URL = "https://www.qualempresameligou.com.br/"

/**
 * Brazil's carriers run a free page that names the company behind a business
 * number (Anatel, Despacho Decisório 100/2026). It opens empty: the number
 * isn't in the address, so CallShield sends nothing. Other countries have no
 * such page, and nothing shows for their numbers.
 */
@Composable
internal fun CompanyLookupLink(number: String) {
    val context = LocalContext.current
    val brazilian = remember(number) { PhoneIdentityCanonicalizer.fromContext(context).canonicalizePhone(number).startsWith("+55") }
    if (!brazilian) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PremiumActionButton(
            label = stringResource(R.string.detail_company_lookup),
            icon = Icons.Default.Business,
            color = CatBlue,
            onClick = { context.launchViewUrlSafely(BRAZIL_COMPANY_LOOKUP_URL) },
            modifier = Modifier.fillMaxWidth(),
            outlined = true,
        )
        Text(stringResource(R.string.detail_company_lookup_hint), style = MaterialTheme.typography.bodySmall, color = CatSubtext)
    }
}
