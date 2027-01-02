package com.sysadmindoc.callshield.data.remote

import okhttp3.Dns
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.concurrent.thread

class HttpClientTest {
    @Test
    fun `shared client enforces configured certificate pins`() {
        HttpClient.pinnedEndpointPins.keys.forEach { host ->
            try {
                HttpClient.shared.certificatePinner.check(host, emptyList())
            } catch (_: Exception) {
                return@forEach
            }
            throw AssertionError("$host should require a matching certificate pin")
        }

        HttpClient.shared.certificatePinner.check("unlisted.example", emptyList())
    }

    /**
     * Every https host written in the app's code is pinned, or named here with
     * the reason it isn't, so a new endpoint can't ship unpinned by accident.
     */
    @Test
    fun `every https host in the code is pinned or named as not fetched`() {
        val browserPage = "a page opened in the browser, never fetched by the app"
        val notPinned =
            mapOf(
                "cdn.jsdelivr.net" to "the optional feed mirror the user picks; every feed it serves is signature-checked",
                "wa.me" to "a chat link handed to WhatsApp",
                "github.com" to browserPage,
                "www.google.com" to browserPage,
                "reportfraud.ftc.gov" to browserPage,
                "consumercomplaints.fcc.gov" to browserPage,
                "www.ofcom.org.uk" to browserPage,
                "www.acma.gov.au" to browserPage,
                "www.scamwatch.gov.au" to browserPage,
                "www.bundesnetzagentur.de" to browserPage,
                "www.arcep.fr" to browserPage,
                "www.agcom.it" to browserPage,
                "openphish.com" to browserPage,
                "www.qualempresameligou.com.br" to browserPage,
                "www.subtel.gob.cl" to "the source of Chile's ranges, in a comment",
            )
        val hostPattern = Regex("""https://([A-Za-z0-9.-]+)""")
        val hosts =
            File("src/main/java")
                .walkTopDown()
                .filter { it.extension == "kt" }
                .flatMap { file -> hostPattern.findAll(file.readText()).map { it.groupValues[1] } }
                .toSet()
        val pinned = HttpClient.pinnedEndpointPins.keys

        assertEquals("hosts neither pinned nor named here", emptySet<String>(), hosts - pinned - notPinned.keys)
        assertEquals("pinned hosts no code contacts", emptySet<String>(), pinned - hosts)
        assertEquals("named hosts no code uses", emptySet<String>(), notPinned.keys - hosts)
        assertEquals("hosts both pinned and named here", emptySet<String>(), pinned intersect notPinned.keys)
    }

    /** OkHttp 5.5.1 finds no pin for a host written with a trailing dot, so a redirect to one is refused before it's asked for anything. */
    @Test
    fun `a redirect to a host that ends in a dot is refused`() {
        val requests = AtomicInteger()
        ServerSocket(0, 0, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        server.accept().use { socket ->
                            val reader = socket.getInputStream().bufferedReader()
                            val first = reader.readLine() ?: return@use
                            while (!reader.readLine().isNullOrEmpty()) Unit
                            requests.incrementAndGet()
                            val reply = if (first.startsWith("GET /next ")) "200 OK" else "302 Found\r\nLocation: http://localhost.:${server.localPort}/next"
                            socket.getOutputStream().write("HTTP/1.1 $reply\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        }
                    }
                }
            }
            val client =
                HttpClient.shared
                    .newBuilder()
                    .dns(
                        object : Dns {
                            override fun lookup(hostname: String): List<InetAddress> = listOf(InetAddress.getLoopbackAddress())
                        },
                    ).build()
            val error =
                runCatching {
                    client.newCall(Request.Builder().url("http://localhost:${server.localPort}/").build()).execute().use { it.code }
                }.exceptionOrNull()

            assertTrue("$error", error is IOException && "ends in a dot" in error.message.orEmpty())
            assertEquals("only the first address was asked", 1, requests.get())
        }
    }

    @Test
    fun `a pin or hostname mismatch is told apart from ordinary network trouble`() {
        val pinFailure = SSLPeerUnverifiedException("Certificate pinning failure!")
        assertTrue(HttpClient.isCertificateTrustFailure(pinFailure))
        // Result.failure usually wraps the transport error one level down.
        assertTrue(HttpClient.isCertificateTrustFailure(IOException("fetch failed", pinFailure)))
        assertFalse(HttpClient.isCertificateTrustFailure(SocketTimeoutException("slow network")))
        assertFalse(HttpClient.isCertificateTrustFailure(IOException("HTTP 503")))
        assertFalse(HttpClient.isCertificateTrustFailure(null))
    }

    @Test
    fun `the raw feed host pins Let's Encrypt roots, never an intermediate`() {
        val rawPins = HttpClient.pinnedEndpointPins.getValue("raw.githubusercontent.com")
        // ISRG Root X1 and Root YR are what the device's verified chain ends in today.
        assertTrue(rawPins.contains("sha256/C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M="))
        assertTrue(rawPins.contains("sha256/fk6IOKit1ild5647BH06ujSIq5XbCgqlbYl6ANhhi88="))
        // The retired leaf and the LE R12 intermediate that broke on 2026-08-02.
        assertFalse(rawPins.contains("sha256/W+jBdq3o4qj8cXXBURwKqofJk8BG59NEPXOEgMh53sA="))
        assertFalse(rawPins.contains("sha256/kZwN96eHtZftBWrOZUsd6cA4es80n3NzSk/XtYz2EqQ="))
    }

    /** api.github.com's chain on 2026-12-27: Let's Encrypt YE2 under ISRG Root YE, cross-signed by ISRG Root X2. */
    @Test
    fun `the GitHub API host pins the Let's Encrypt roots it moved to`() {
        val apiPins = HttpClient.pinnedEndpointPins.getValue("api.github.com")
        assertTrue(apiPins.contains("sha256/sCkq5UWXjg+7mKu9lMhhYF5bGLsy7VI/UNW3tccdR7w="))
        assertTrue(apiPins.contains("sha256/diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI="))
    }

    @Test
    fun `pins use OkHttp sha256 pin format and include backup coverage`() {
        val pinPattern = Regex("""sha256/[A-Za-z0-9+/]{43}=""")

        HttpClient.pinnedEndpointPins.forEach { (host, pins) ->
            assertTrue("$host should include at least two pins", pins.size >= 2)
            assertEquals("$host should not duplicate pins", pins.size, pins.distinct().size)
            pins.forEach { pin ->
                assertTrue("$host has invalid pin $pin", pinPattern.matches(pin))
            }
        }
    }
}
