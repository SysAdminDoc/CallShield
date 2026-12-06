package com.sysadmindoc.callshield.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import kotlinx.coroutines.delay

/** How long Show block buttons brings the hidden Block actions back. */
const val BLOCK_BUTTONS_REVEAL_MS = 30_000L

internal const val SHOW_BLOCK_BUTTONS_TAG = "show_block_buttons"

/**
 * Whether a screen offers its quick Block actions. Senior care can hide them
 * so a stray tap never blocks someone the person needs to hear from; Show
 * block buttons brings them back for [BLOCK_BUTTONS_REVEAL_MS]. Unblock and
 * Not spam never hide. While [hidden] is null (the setting isn't read yet)
 * neither Block nor Show block buttons shows, so nobody sees the wrong one
 * for a frame.
 */
@Stable
class BlockButtons internal constructor(
    private val hidden: Boolean?,
    private val revealed: MutableState<Boolean>,
) {
    /** True when the Block actions show. */
    val visible: Boolean get() = hidden == false || revealed.value

    /** True when Show block buttons should be offered in Block's place. */
    val revealable: Boolean get() = hidden == true && !revealed.value

    fun reveal() {
        revealed.value = true
    }

    companion object {
        /** Block actions as they always were, for screens and tests with nothing hidden. */
        val Shown = BlockButtons(hidden = false, revealed = mutableStateOf(false))
    }
}

/**
 * The screen's Block actions, hidden while [hidden], and neither they nor the
 * reveal while it's null. A reveal lasts through recomposition and ends after
 * [BLOCK_BUTTONS_REVEAL_MS]; it's never saved, so a restarted app starts with
 * them hidden again.
 */
@Composable
fun rememberBlockButtons(hidden: Boolean?): BlockButtons {
    val revealed = remember { mutableStateOf(false) }
    if (revealed.value) {
        LaunchedEffect(Unit) {
            delay(BLOCK_BUTTONS_REVEAL_MS)
            revealed.value = false
        }
    }
    return remember(hidden) { BlockButtons(hidden, revealed) }
}

/** The text button that brings hidden Block actions back for a while; nothing when there's nothing to reveal. */
@Composable
fun ShowBlockButtonsButton(
    blockButtons: BlockButtons,
    color: Color,
    modifier: Modifier = Modifier,
) {
    if (!blockButtons.revealable) return
    TextButton(onClick = blockButtons::reveal, modifier = modifier.testTag(SHOW_BLOCK_BUTTONS_TAG)) {
        Icon(Icons.Default.Visibility, null, tint = color, modifier = Modifier.size(18.dp))
        Text(stringResource(R.string.show_block_buttons), color = color, modifier = Modifier.padding(start = 6.dp))
    }
}

/** An icon-only Show block buttons, for a row that has room for one icon; nothing when there's nothing to reveal. */
@Composable
fun ShowBlockButtonsIcon(
    blockButtons: BlockButtons,
    tint: Color,
) {
    if (!blockButtons.revealable) return
    IconButton(onClick = blockButtons::reveal, modifier = Modifier.testTag(SHOW_BLOCK_BUTTONS_TAG)) {
        Icon(Icons.Default.Visibility, stringResource(R.string.show_block_buttons), tint = tint)
    }
}
