package com.sysadmindoc.callshield.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.model.BlockedCall
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The blocked log's search finds a number however it's written, and says when there's more than it shows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LogSearchTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fixture = IsolatedRepositoryFixture(context)

    @After
    fun tearDown() = fixture.close()

    private fun log(
        number: String,
        reason: String = "heuristic",
    ) = runBlocking { fixture.dao.insertBlockedCall(BlockedCall(number = number, matchReason = reason)) }

    private fun search(query: String) = runBlocking { fixture.repository.searchLog(query).first() }

    private fun numbers(query: String) = search(query).map { it.number }.toSet()

    @Test
    fun `a number is found the way the app writes it`() {
        log("+15551234567")
        log("+442079460958", reason = "time_block")

        listOf("(555) 123-4567", "555-123-4567", "5551234567", "+1 555 123 4567", "\u2066(555) 123-4567\u2069", "(555").forEach {
            assertEquals(it, setOf("+15551234567"), numbers(it))
        }
        // Numbers are written with a leading 0 at home there, and stored without it.
        assertEquals(setOf("+442079460958"), numbers("020 7946 0958"))
        // A plus is where the number starts, not just any 1555 in it.
        assertEquals(emptySet<String>(), numbers("+555"))
        assertEquals(setOf("+15551234567"), numbers("heur"))
        assertEquals(emptySet<String>(), numbers("%"))
    }

    @Test
    fun `a search with more than it shows says so`() {
        repeat(LOG_SEARCH_LIMIT) { log("+1555000" + it.toString().padStart(4, '0')) }
        assertEquals(LOG_SEARCH_LIMIT, search("555").size)

        log("+15550009999")
        assertEquals(LOG_SEARCH_LIMIT + 1, search("555").size)
    }
}
