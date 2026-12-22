package com.sysadmindoc.callshield.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.ProviderException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Seals and opens bytes with a key that never leaves this phone. */
interface PrivateFieldCipher {
    /** Returns the IV followed by the ciphertext and its tag. */
    fun encrypt(plain: ByteArray): ByteArray

    /** Takes what [encrypt] returned; throws when it can't be opened. */
    fun decrypt(sealed: ByteArray): ByteArray
}

/**
 * AES-256-GCM with a key the Android Keystore makes and keeps. The key can't
 * be exported, so a phone-to-phone transfer that copies the database leaves
 * the sealed values behind unreadable, by design.
 */
internal class KeystoreFieldCipher : PrivateFieldCipher {
    @Volatile
    private var key: SecretKey? = null

    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // The Keystore picks a fresh random IV for every seal.
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        val iv = cipher.iv
        if (iv.size != IV_BYTES) throw GeneralSecurityException("unexpected IV length ${iv.size}")
        return iv + cipher.doFinal(plain)
    }

    override fun decrypt(sealed: ByteArray): ByteArray {
        if (sealed.size < IV_BYTES + TAG_BITS / 8) throw AEADBadTagException("too short")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
        return cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
    }

    private fun key(create: Boolean): SecretKey {
        key?.let { return it }
        synchronized(this) {
            key?.let { return it }
            val store =
                try {
                    KeyStore.getInstance(KEYSTORE).apply { load(null) }
                } catch (e: IOException) {
                    throw KeyStoreException("the Keystore couldn't be read", e)
                }
            val found =
                (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
                    ?: if (create) generate() else throw AEADBadTagException("this phone has no key for private names")
            key = found
            return found
        }
    }

    private fun generate(): SecretKey =
        KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
            .apply {
                init(
                    KeyGenParameterSpec
                        .Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(KEY_BITS)
                        .build(),
                )
            }.generateKey()

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "callshield_private_fields_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BITS = 256
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}

/**
 * A trusted caller's private name and note as stored: `enc1:` and the base64
 * of the IV, ciphertext and tag. Text without the prefix is from before
 * encryption and reads as it is. Opening is for screens and exports only;
 * call screening carries the sealed value and never opens it.
 */
object PrivateText {
    const val PREFIX = "enc1:"
    private const val TAG = "PrivateText"
    private const val CACHE_LIMIT = 1_024

    @Volatile
    private var cipher: PrivateFieldCipher? = null

    /** Envelope to plain text, so a list redraw doesn't use the key again. */
    private val opened = ConcurrentHashMap<String, String>()

    fun isSealed(stored: String): Boolean = stored.startsWith(PREFIX)

    /**
     * [plain] sealed, or [plain] itself when it's empty, already sealed, or the
     * Keystore can't seal it right now: a name kept plain beats a name lost.
     * The one-time pass seals it later.
     */
    fun seal(plain: String): String {
        if (plain.isEmpty() || isSealed(plain)) return plain
        return try {
            val sealed = PREFIX + Base64.getEncoder().encodeToString(cipher().encrypt(plain.toByteArray(Charsets.UTF_8)))
            remember(sealed, plain)
            sealed
        } catch (e: GeneralSecurityException) {
            Log.w(TAG, "Couldn't seal a private field; it stays plain for now", e)
            plain
        } catch (e: ProviderException) {
            Log.w(TAG, "Couldn't seal a private field; it stays plain for now", e)
            plain
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Couldn't seal a private field; it stays plain for now", e)
            plain
        }
    }

    /**
     * What [stored] says: plain text as it is, an envelope opened, or "" for
     * an envelope this phone can't open (one moved from another phone, or
     * damaged). Never the envelope itself.
     */
    fun open(stored: String): String {
        if (!isSealed(stored)) return stored
        opened[stored]?.let { return it }
        val bytes =
            try {
                Base64.getDecoder().decode(stored.substring(PREFIX.length))
            } catch (ignored: IllegalArgumentException) {
                // Not Base64, so not something this app sealed; it reads as empty for good.
                remember(stored, "")
                return ""
            }
        return try {
            String(cipher().decrypt(bytes), Charsets.UTF_8).also { remember(stored, it) }
        } catch (ignored: AEADBadTagException) {
            // Sealed under another key or damaged; that won't change, so don't try again.
            remember(stored, "")
            ""
        } catch (e: GeneralSecurityException) {
            Log.w(TAG, "Couldn't open a private field", e)
            ""
        } catch (e: ProviderException) {
            Log.w(TAG, "Couldn't open a private field", e)
            ""
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Couldn't open a private field", e)
            ""
        }
    }

    /** Drops decrypted UI strings from RAM; call screening never opens private fields. */
    fun clearCache() {
        opened.clear()
    }

    @VisibleForTesting
    internal fun cachedEntryCountForTests(): Int = opened.size

    @VisibleForTesting
    fun useCipherForTest(cipher: PrivateFieldCipher?) {
        this.cipher = cipher
        opened.clear()
    }

    private fun cipher(): PrivateFieldCipher = cipher ?: synchronized(this) { cipher ?: KeystoreFieldCipher().also { cipher = it } }

    private fun remember(
        sealed: String,
        plain: String,
    ) {
        if (opened.size >= CACHE_LIMIT) opened.clear()
        opened[sealed] = plain
    }
}

/** The entry with its private name, note and reminder opened, for a screen or an export. */
fun WhitelistEntry.openedPrivateFields(): WhitelistEntry {
    if (!PrivateText.isSealed(name) && !PrivateText.isSealed(description) && !PrivateText.isSealed(reminder)) return this
    return copy(name = PrivateText.open(name), description = PrivateText.open(description), reminder = PrivateText.open(reminder))
}
