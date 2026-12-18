package com.sysadmindoc.callshield.data.remote

import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies conditional HTTP revalidation (`If-None-Match` / `304 Not Modified`)
 * on [GitHubDataSource]'s hot-feed endpoints so unchanged feeds avoid full
 * body downloads and redundant `.sig` fetches.
 */
class GitHubDataSourceEtagTest {
    @After
    fun tearDown() {
        FeedMirror.set(null)
    }

    @Test
    fun `304 Not Modified sends If-None-Match and skips the detached signature request`() =
        runTest {
            val seenPaths = mutableListOf<String>()
            val seenIfNoneMatch = mutableListOf<String?>()
            val interceptor =
                Interceptor { chain ->
                    val request = chain.request()
                    val url = request.url.toString()
                    seenPaths.add(url)
                    seenIfNoneMatch.add(request.header("If-None-Match"))
                    when {
                        url.contains("api.github.com") -> {
                            jsonResponse(request, 200, """{"default_branch":"master"}""")
                        }

                        url.endsWith("hot_ranges.json") -> {
                            Response
                                .Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(304)
                                .message("Not Modified")
                                .header("ETag", "\"etag-ranges-v1\"")
                                .body("".toResponseBody("application/json".toMediaType()))
                                .build()
                        }

                        else -> {
                            error("Unexpected request: $url")
                        }
                    }
                }

            val source = GitHubDataSource(testInterceptor = interceptor)
            val result = source.fetchHotRangesSnapshotIfChanged(ifNoneMatch = "\"etag-ranges-v1\"")

            assertTrue(result.isSuccess)
            val snapshot = result.getOrThrow()
            assertTrue(snapshot.notModified)
            assertEquals("\"etag-ranges-v1\"", snapshot.etag)
            assertTrue(seenIfNoneMatch.contains("\"etag-ranges-v1\""))
            assertFalse("304 must not fetch the .sig file", seenPaths.any { it.endsWith(".sig") })
        }

    private fun jsonResponse(
        request: okhttp3.Request,
        code: Int,
        body: String,
    ): Response =
        Response
            .Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("OK")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
}
