@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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

/**
 * [result] once it's another one than the screen opened with, for
 * [scrolledIntoView]: coming back to a page that still shows an old result
 * mustn't scroll it.
 */
@Composable
internal fun <T : Any> arrivedHere(result: T?): T? {
    val before = remember { result }
    return result.takeIf { it !== before }
}

/** How many times [running] has ended while this screen was up, or null for not once. */
@Composable
internal fun endedHere(running: Boolean): Int? {
    var wasRunning by remember { mutableStateOf(running) }
    var ended by remember { mutableIntStateOf(0) }
    LaunchedEffect(running) {
        if (wasRunning && !running) ended++
        wasRunning = running
    }
    return ended.takeIf { it > 0 }
}
