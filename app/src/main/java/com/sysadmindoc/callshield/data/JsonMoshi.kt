package com.sysadmindoc.callshield.data

import com.squareup.moshi.Moshi

/**
 * Shared Moshi instance backed exclusively by KSP-generated adapters
 * (`@JsonClass(generateAdapter = true)`). Avoiding `KotlinJsonAdapterFactory`
 * removes `kotlin-reflect` from the APK, cuts cold-start adapter init time,
 * and prevents release-only R8 reflection regressions.
 */
internal object JsonMoshi {
    val shared: Moshi = Moshi.Builder().build()
}
