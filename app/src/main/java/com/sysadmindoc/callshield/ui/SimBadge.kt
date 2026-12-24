package com.sysadmindoc.callshield.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.ui.theme.CatBlue

/** The SIM a call came in on, such as "T-Mobile · 4821". */
@Composable
internal fun SimBadge(label: String) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = CatBlue.copy(alpha = 0.14f),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = CatBlue,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
        )
    }
}
