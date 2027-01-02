package com.sysadmindoc.callshield.ui.screens.main

import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.StatusPill
import kotlinx.coroutines.delay

private const val DAY_MILLIS = 24L * 60L * 60L * 1_000L
private const val ENDED_CHECK_MILLIS = 60_000L

/** How long a pattern rule runs from now. [millis] is null for one that stays. */
internal enum class RuleDuration(
    @StringRes val label: Int,
    val millis: Long?,
) {
    ALWAYS(R.string.rule_lasts_always, null),
    ONE_DAY(R.string.rule_lasts_1_day, DAY_MILLIS),
    SEVEN_DAYS(R.string.rule_lasts_7_days, 7L * DAY_MILLIS),
    THIRTY_DAYS(R.string.rule_lasts_30_days, 30L * DAY_MILLIS),
}

/** The add dialogs' choice of how long the rule runs. */
@Composable
internal fun RuleDurationSection(
    selected: RuleDuration,
    onSelect: (RuleDuration) -> Unit,
) {
    Text(
        stringResource(R.string.rule_lasts_label),
        style = MaterialTheme.typography.labelMedium,
        color = CatSubtext,
    )
    ChoiceChipRow(
        options = RuleDuration.entries,
        selected = selected,
        label = { stringResource(it.label) },
        onSelect = onSelect,
        contentPadding = PaddingValues(0.dp),
    )
}

/** Whether a rule that ends at [expiresAt] has ended, kept current while it's on screen. */
@Composable
internal fun rememberRuleEnded(expiresAt: Long?): Boolean {
    val ended by produceState(initialValue = hasEnded(expiresAt), expiresAt) {
        value = hasEnded(expiresAt)
        while (expiresAt != null && !value) {
            delay((expiresAt - System.currentTimeMillis()).coerceIn(1L, ENDED_CHECK_MILLIS))
            value = hasEnded(expiresAt)
        }
    }
    return ended
}

private fun hasEnded(expiresAt: Long?) = expiresAt != null && System.currentTimeMillis() >= expiresAt

/** When a rule ends or ended. Nothing for one that stays. */
@Composable
internal fun RuleEndPill(
    expiresAt: Long?,
    ended: Boolean,
) {
    if (expiresAt == null) return
    val flags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH
    val time = DateUtils.formatDateTime(LocalContext.current, expiresAt, flags)
    StatusPill(
        text = stringResource(if (ended) R.string.rule_ended else R.string.rule_ends, time),
        color = if (ended) CatSubtext else CatBlue,
        horizontalPadding = 8.dp,
        verticalPadding = 4.dp,
        textStyle = MaterialTheme.typography.labelSmall,
    )
}

/**
 * A pattern rule's switch. A rule that has ended shows as off, and turning it
 * on asks how long it runs this time.
 */
@Composable
internal fun PatternRuleSwitch(
    pattern: String,
    enabled: Boolean,
    ended: Boolean,
    onToggle: (Boolean) -> Unit,
    onRenew: (Long?) -> Unit,
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    Box {
        Switch(
            checked = enabled && !ended,
            onCheckedChange = { on -> if (on && ended) choosing = true else onToggle(on) },
            // Name the switch so TalkBack announces the rule it toggles
            // instead of an anonymous "on/off, switch" (the row also has a
            // delete action, so it can't be a single toggleable node).
            modifier = Modifier.semantics { contentDescription = pattern },
            colors =
                SwitchDefaults.colors(
                    checkedTrackColor = CatGreen,
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                ),
        )
        DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
            Text(
                stringResource(R.string.rule_lasts_label),
                style = MaterialTheme.typography.labelMedium,
                color = CatSubtext,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
            RuleDuration.entries.forEach { duration ->
                DropdownMenuItem(
                    text = { Text(stringResource(duration.label)) },
                    onClick = {
                        choosing = false
                        onRenew(duration.millis)
                    },
                )
            }
        }
    }
}
