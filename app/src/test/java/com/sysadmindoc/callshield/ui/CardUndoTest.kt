package com.sysadmindoc.callshield.ui

import androidx.compose.material3.SnackbarHostState
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

/** One of a removal's two ends runs, once: Undo puts it back, anything else lets it go. */
class CardUndoTest {
    @Test
    fun `a newer offer settles the one before, and Undo puts back the newer`() =
        runBlocking {
            val host = SnackbarHostState()
            val ends = mutableListOf<String>()
            val undo = CardUndo(host, this, "Undo")

            undo.offer("First removed", removal("first", ends))
            undo.offer("Second removed", removal("second", ends))
            awaitShowing(host, "Second removed")
            checkNotNull(host.currentSnackbarData).performAction()
            withTimeout(WAIT_MS) { while (ends.size < 2) yield() }

            assertEquals(listOf("settle first", "undo second"), ends)
        }

    private fun removal(
        name: String,
        ends: MutableList<String>,
    ) = UndoableRemoval(undo = { ends += "undo $name" }, settle = { ends += "settle $name" })

    private suspend fun awaitShowing(
        host: SnackbarHostState,
        message: String,
    ) = withTimeout(WAIT_MS) { while (host.currentSnackbarData?.visuals?.message != message) yield() }

    private companion object {
        const val WAIT_MS = 5_000L
    }
}
