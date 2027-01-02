@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier

/**
 * The snackbar of a card on a scrolling page. It takes a place in the card, which
 * can be below the screen when it appears, and its Undo would run out unseen, so
 * the page scrolls just enough to show it.
 */
@Composable
internal fun CardSnackbarHost(hostState: SnackbarHostState) {
    SnackbarHost(hostState, Modifier.scrolledIntoView(hostState.currentSnackbarData))
}

/** Scrolls the page just enough to show this row each time [showing] becomes something new. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.scrolledIntoView(showing: Any?): Modifier {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(showing) {
        if (showing == null) return@LaunchedEffect
        // It has no height until it's laid out.
        withFrameNanos { }
        requester.bringIntoView()
    }
    return bringIntoViewRequester(requester)
}
