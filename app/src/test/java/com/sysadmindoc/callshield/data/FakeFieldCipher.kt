package com.sysadmindoc.callshield.data

import javax.crypto.AEADBadTagException

/**
 * Stands in for the Keystore key, which Robolectric doesn't have. The shape
 * matches AES-GCM's (a 12-byte IV, the body, a 16-byte tag), and a value
 * sealed under another [key] fails to open, as one moved to a new phone does.
 */
class FakeFieldCipher(
    private val key: Byte = 0x5A,
) : PrivateFieldCipher {
    private var counter = 0
    var decrypts = 0
        private set

    override fun encrypt(plain: ByteArray): ByteArray {
        val iv = ByteArray(IV_BYTES) { (counter + it).toByte() }
        counter++
        val body = ByteArray(plain.size) { (plain[it].toInt() xor key.toInt()).toByte() }
        return iv + body + ByteArray(TAG_BYTES) { key }
    }

    override fun decrypt(sealed: ByteArray): ByteArray {
        decrypts++
        if (sealed.size < IV_BYTES + TAG_BYTES) throw AEADBadTagException("too short")
        val tag = sealed.copyOfRange(sealed.size - TAG_BYTES, sealed.size)
        if (tag.any { it != key }) throw AEADBadTagException("sealed under another key")
        val body = sealed.copyOfRange(IV_BYTES, sealed.size - TAG_BYTES)
        return ByteArray(body.size) { (body[it].toInt() xor key.toInt()).toByte() }
    }

    private companion object {
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
    }
}
