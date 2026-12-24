package com.sysadmindoc.callshield.data

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The optional Settings PIN a caregiver sets so the person they look after
 * can't open Settings or turn protection off. Turning protection on never
 * asks for it.
 *
 * Only a salted PBKDF2 hash is kept, in the private DataStore and the copy
 * [SettingsKeeper] makes of it. Backups and device transfers leave out both, so
 * a restore can neither carry a PIN to another phone nor clear one. There's no recovery: a forgotten PIN goes only by
 * clearing CallShield's data, as the setup sheet says.
 *
 * Wrong tries are throttled. Four in a row are free, then each one locks entry
 * for 30 seconds, doubling every time up to an hour. The lockout runs on the
 * wall clock and is saved, so closing the app doesn't reset it, and a lockout
 * that reads further off than an hour (the clock was set back) counts as an
 * hour from now.
 */
object SettingsPin {
    const val MIN_LENGTH = 4
    const val MAX_LENGTH = 8
    const val FREE_TRIES = 4
    const val FIRST_LOCKOUT_MS = 30_000L
    const val MAX_LOCKOUT_MS = 60 * 60_000L

    /** About a quarter second on a mid-range phone; checks run off the main thread. */
    internal const val ITERATIONS = 120_000
    private const val MAX_STORED_ITERATIONS = 10_000_000
    private const val VERSION = "v1"
    private const val SALT_BYTES = 16
    private const val HASH_BITS = 256
    private const val ALGORITHM = "PBKDF2WithHmacSHA256"

    /** What a PIN check found. */
    sealed interface Check {
        /** The right PIN, or no PIN is set. */
        data object Accepted : Check

        /** A wrong PIN. [lockedUntil] is when entry opens again, or 0 when the next try can come now. */
        data class Wrong(
            val lockedUntil: Long,
        ) : Check

        /** Too many wrong tries; nothing is checked until [until]. */
        data class LockedOut(
            val until: Long,
        ) : Check
    }

    fun isValid(pin: String): Boolean = pin.length in MIN_LENGTH..MAX_LENGTH && pin.all { it in '0'..'9' }

    /** The stored form, "v1:iterations:salt:hash" with the salt and hash in Base64. */
    fun hash(
        pin: String,
        salt: ByteArray = newSalt(),
        iterations: Int = ITERATIONS,
    ): String {
        require(isValid(pin)) { "A PIN is 4 to 8 digits" }
        val encoder = Base64.getEncoder()
        return listOf(
            VERSION,
            iterations.toString(),
            encoder.encodeToString(salt),
            encoder.encodeToString(derive(pin, salt, iterations, HASH_BITS)),
        ).joinToString(":")
    }

    /** Whether [pin] is the one [stored] was made from. A damaged hash matches nothing. */
    fun matches(
        pin: String,
        stored: String,
    ): Boolean {
        if (!isValid(pin)) return false
        val parts = stored.split(':')
        if (parts.size != 4 || parts[0] != VERSION) return false
        val iterations = parts[1].toIntOrNull()?.takeIf { it in 1..MAX_STORED_ITERATIONS } ?: return false
        val decoder = Base64.getDecoder()
        val salt = runCatching { decoder.decode(parts[2]) }.getOrNull() ?: return false
        val expected = runCatching { decoder.decode(parts[3]) }.getOrNull() ?: return false
        // A shorter hash would be a prefix of the right one, matched by more wrong PINs.
        if (salt.isEmpty() || expected.size != HASH_BITS / 8) return false
        return MessageDigest.isEqual(derive(pin, salt, iterations, HASH_BITS), expected)
    }

    /** How long entry stays locked after the [failures]th wrong PIN in a row. */
    fun lockoutMs(failures: Int): Long {
        if (failures <= FREE_TRIES) return 0L
        // 30 seconds shifted seven times is past the hour cap, so the shift never overflows.
        val doublings = (failures - FREE_TRIES - 1).coerceAtMost(7)
        return (FIRST_LOCKOUT_MS shl doublings).coerceAtMost(MAX_LOCKOUT_MS)
    }

    /** A saved lockout as it applies at [now]: 0 once it's over, never more than an hour off. */
    fun effectiveLockout(
        storedUntil: Long?,
        now: Long,
    ): Long {
        val until = storedUntil ?: return 0L
        if (until <= now) return 0L
        return until.coerceAtMost(now + MAX_LOCKOUT_MS)
    }

    private fun derive(
        pin: String,
        salt: ByteArray,
        iterations: Int,
        bits: Int,
    ): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, bits)
        return try {
            SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun newSalt(): ByteArray = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
}
