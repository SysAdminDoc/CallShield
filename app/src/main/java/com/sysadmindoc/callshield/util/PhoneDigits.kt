package com.sysadmindoc.callshield.util

/*
 * ASCII-only phone digit utilities.
 *
 * Kotlin's Char.isDigit accepts Arabic-Indic (U+0660..U+0669),
 * fullwidth (U+FF10..U+FF19), and many other Unicode digit classes.
 * Carrier dialers strip these before placing a call, so allowing them
 * in blocklist/import/matching paths lets a spoofed caller-ID bypass
 * exact matches by sending the same number in a visually-identical but
 * byte-different form.
 *
 * All security-sensitive paths must use isAsciiDigit or filterAsciiDigits
 * instead of Char.isDigit / filter { it.isDigit() }. The one exception is
 * cleanPhoneText, which reads fullwidth digits as the ASCII ones they look
 * like, so a pasted fullwidth number reaches the same key as a typed one.
 *
 * Display-only paths (Compose UI formatting, visual transformations)
 * may continue to use Char.isDigit since they never feed back into
 * matching or storage.
 */

/** True only for ASCII '0'..'9'. */
fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

/**
 * Extract only ASCII digits from [value], dropping everything else.
 * Equivalent to `value.filter { it in '0'..'9' }` but named for
 * discoverability and grep-ability.
 */
fun filterAsciiDigits(value: String): String =
    buildString(value.length) {
        for (ch in value) if (ch.isAsciiDigit()) append(ch)
    }

/**
 * Extract the trailing [n] ASCII digits from [value].
 * Equivalent to `value.filter { it in '0'..'9' }.takeLast(n)`.
 */
fun filterAsciiDigitsLast(
    value: String,
    n: Int,
): String = filterAsciiDigits(value).takeLast(n)

/**
 * [value] without what copying or pasting a number adds to it: a leading
 * `tel:` or `tel://`, invisible format characters (zero-width marks,
 * direction marks, embeddings and isolates, the word joiner, the byte order
 * mark), and fullwidth forms, which read as their plain ASCII ones. Unicode
 * spaces such as the no-break space become plain spaces. Other digit
 * classes (Arabic-Indic and the rest) are left for the ASCII-only digit
 * filters to drop. Returns [value] itself when there's nothing to clean,
 * and leaves text longer than any phone number to the callers' own length
 * checks.
 */
fun cleanPhoneText(value: String): String {
    if (value.length > MAX_PHONE_INPUT_SCAN_LENGTH || value.none { it.code >= FIRST_NON_ASCII || it == 't' || it == 'T' }) return value
    val cleaned =
        buildString(value.length) {
            for (ch in value) {
                when {
                    ch.isPhoneFormatControl() -> Unit
                    ch in FULLWIDTH_FORMS -> append(ch - FULLWIDTH_OFFSET)
                    ch.isWhitespace() -> append(' ')
                    else -> append(ch)
                }
            }
        }
    val start = cleaned.indexOfFirst { !it.isWhitespace() }
    if (start < 0 || !cleaned.startsWith(TEL_SCHEME, start, ignoreCase = true)) return cleaned
    val afterScheme = start + TEL_SCHEME.length
    return cleaned.substring(if (cleaned.startsWith("//", afterScheme)) afterScheme + 2 else afterScheme)
}

/**
 * Keep only characters users expect in a phone input field while rejecting
 * Unicode digit classes that would diverge from screening-path matching.
 */
fun sanitizePhoneNumberInput(
    value: String,
    maxLength: Int = DEFAULT_PHONE_INPUT_LENGTH,
): String {
    val safeMaxLength = maxLength.coerceAtLeast(0)
    if (safeMaxLength == 0) return ""
    val text = cleanPhoneText(value.take(MAX_PHONE_INPUT_SCAN_LENGTH))
    return buildString(minOf(text.length, safeMaxLength)) {
        for (ch in text) {
            if (length >= safeMaxLength) break
            when {
                ch.isAsciiDigit() -> append(ch)
                ch == '+' && isEmpty() -> append(ch)
                ch == ' ' || ch == '-' || ch == '(' || ch == ')' -> append(ch)
            }
        }
    }
}

/**
 * Normalize UI-created numbers with the same ASCII-only digit contract used by
 * the screening/data path. Empty means no usable ASCII digit was present.
 */
fun normalizePhoneNumberInput(value: String): String {
    val digits = StringBuilder(DEFAULT_PHONE_INPUT_LENGTH)
    var firstMeaningfulCharacter: Char? = null
    for (ch in cleanPhoneText(value.take(MAX_PHONE_INPUT_SCAN_LENGTH))) {
        if (firstMeaningfulCharacter == null && !ch.isWhitespace()) {
            firstMeaningfulCharacter = ch
        }
        if (ch.isAsciiDigit() && digits.length < DEFAULT_PHONE_INPUT_LENGTH) {
            digits.append(ch)
        }
    }
    if (digits.isEmpty()) return ""
    return if (firstMeaningfulCharacter == '+') "+$digits" else digits.toString()
}

fun hasMinAsciiDigits(
    value: String,
    minimum: Int = MIN_CONFIRMABLE_PHONE_DIGITS,
): Boolean = filterAsciiDigits(value).length >= minimum

/**
 * The ITU-T E.164 country calling code that [digits] (no `+`) starts with, or
 * null when there are too few digits to hold one. Calling codes are
 * prefix-free: 1 and 7 are the only one-digit codes, the two-digit ones are
 * listed in [TWO_DIGIT_CALLING_CODES], and every other code has three digits.
 */
fun countryCallingCodeOf(digits: String): String? =
    when {
        digits.isEmpty() -> null
        digits.take(1) in ONE_DIGIT_CALLING_CODES -> digits.take(1)
        digits.take(2) in TWO_DIGIT_CALLING_CODES -> digits.take(2)
        digits.length >= 3 -> digits.take(3)
        else -> null
    }

/**
 * True for the invisible format characters a copy can carry inside a number:
 * zero-width marks, direction marks, embeddings, overrides and isolates, the
 * word joiner and the byte order mark (Unicode category Cf).
 */
internal fun Char.isPhoneFormatControl(): Boolean = Character.getType(this) == Character.FORMAT.toInt()

/** Every assigned one- and two-digit ITU-T E.164 country calling code. */
private val ONE_DIGIT_CALLING_CODES = setOf("1", "7")

private val TWO_DIGIT_CALLING_CODES =
    (
        "20 27 " +
            "30 31 32 33 34 36 39 " +
            "40 41 43 44 45 46 47 48 49 " +
            "51 52 53 54 55 56 57 58 " +
            "60 61 62 63 64 65 66 " +
            "81 82 84 86 " +
            "90 91 92 93 94 95 98"
    ).split(" ").toSet()

private const val DEFAULT_PHONE_INPUT_LENGTH = 24
private const val MAX_PHONE_INPUT_SCAN_LENGTH = 256
private const val MIN_CONFIRMABLE_PHONE_DIGITS = 5
private const val FIRST_NON_ASCII = 0x80
private const val TEL_SCHEME = "tel:"

// U+FF01..U+FF5E are the fullwidth forms of ASCII '!'..'~'.
private val FULLWIDTH_FORMS = Char(0xFF01)..Char(0xFF5E)
private const val FULLWIDTH_OFFSET = 0xFEE0
