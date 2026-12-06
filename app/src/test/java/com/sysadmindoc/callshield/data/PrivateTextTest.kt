package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.data.model.WhitelistEntry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

/**
 * A trusted caller's private name and note are kept encrypted with a key that
 * never leaves the phone, in an envelope that says which scheme sealed it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrivateTextTest {
    private val cipher = FakeFieldCipher()

    @Before
    fun setUp() = PrivateText.useCipherForTest(cipher)

    @After
    fun tearDown() = PrivateText.useCipherForTest(null)

    @Test
    fun `a sealed name opens to what went in`() {
        val name = "Jos" + Char(0x00E9) + " " + Char(0x738B) + " (Mom's caregiver)"

        val sealed = PrivateText.seal(name)

        assertTrue(sealed, sealed.startsWith(PrivateText.PREFIX))
        assertFalse(sealed.contains("caregiver"))
        assertTrue(PrivateText.isSealed(sealed))
        assertEquals(name, PrivateText.open(sealed))
    }

    @Test
    fun `the envelope is the prefix and the IV, body and tag in base64`() {
        val sealed = PrivateText.seal("Rosa")

        val bytes = Base64.getDecoder().decode(sealed.removePrefix(PrivateText.PREFIX))
        assertEquals(12 + "Rosa".length + 16, bytes.size)
        assertEquals("Rosa", String(cipher.decrypt(bytes), Charsets.UTF_8))
    }

    @Test
    fun `sealing twice changes nothing, and blank stays blank`() {
        val sealed = PrivateText.seal("Rosa")

        assertEquals(sealed, PrivateText.seal(sealed))
        assertEquals("", PrivateText.seal(""))
        assertEquals("", PrivateText.open(""))
    }

    @Test
    fun `plain text from before encryption reads as it is`() {
        assertFalse(PrivateText.isSealed("Mom's caregiver"))
        assertEquals("Mom's caregiver", PrivateText.open("Mom's caregiver"))
        assertEquals("ENC1:Rosa", PrivateText.open("ENC1:Rosa"))
    }

    @Test
    fun `an envelope that can't be opened reads as no name, never as its bytes`() {
        val sealedElsewhere = PrivateText.seal("Rosa")
        // A new phone has its own key: the moved value no longer opens.
        PrivateText.useCipherForTest(FakeFieldCipher(key = 0x11))

        assertTrue(PrivateText.isSealed(sealedElsewhere))
        assertEquals("", PrivateText.open(sealedElsewhere))
        assertEquals("", PrivateText.open(PrivateText.PREFIX))
        assertEquals("", PrivateText.open(PrivateText.PREFIX + "not base64!"))
        assertEquals("", PrivateText.open(PrivateText.PREFIX + Base64.getEncoder().encodeToString(ByteArray(10))))
    }

    @Test
    fun `an opened name is kept in memory, so a list redraw costs no key use`() {
        val sealed = PrivateText.seal("Rosa")
        PrivateText.useCipherForTest(cipher)

        repeat(3) { assertEquals("Rosa", PrivateText.open(sealed)) }

        assertEquals(1, cipher.decrypts)
    }

    @Test
    fun `a key store that fails keeps the name as typed instead of losing it`() {
        PrivateText.useCipherForTest(
            object : PrivateFieldCipher {
                override fun encrypt(plain: ByteArray): ByteArray = throw IllegalStateException("no key store")

                override fun decrypt(sealed: ByteArray): ByteArray = throw IllegalStateException("no key store")
            },
        )

        assertEquals("Rosa", PrivateText.seal("Rosa"))
    }

    @Test
    fun `an entry opens its name and note together and keeps the rest`() {
        val stored =
            WhitelistEntry(
                id = 7,
                number = "+12125550101",
                description = PrivateText.seal("weekday mornings"),
                isEmergency = true,
                name = PrivateText.seal("Rosa"),
            )

        val opened = stored.openedPrivateFields()

        assertEquals("Rosa" to "weekday mornings", opened.name to opened.description)
        assertEquals(stored.copy(name = "Rosa", description = "weekday mornings"), opened)
        assertNotEquals(stored, opened)
    }
}
