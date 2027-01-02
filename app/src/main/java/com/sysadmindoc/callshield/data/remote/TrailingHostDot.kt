package com.sysadmindoc.callshield.data.remote

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * `https://example.com./` names the same host as `https://example.com/`, but
 * OkHttp through 5.5.1 finds no certificate pin for the first one
 * (CVE-2026-129482; its fix isn't in a release yet). An address someone typed
 * loses the dot before it's stored, and [TrailingHostDotInterceptor] refuses
 * one that turns up any other way.
 */
internal fun HttpUrl.withoutTrailingHostDot(): HttpUrl = if (host.endsWith('.')) newBuilder().host(host.trimEnd('.')).build() else this

/**
 * Refuses a request to a host that ends in a dot. It has to be a network
 * interceptor: OkHttp follows a redirect inside the call, so an application
 * interceptor sees only the first address.
 */
internal object TrailingHostDotInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.host.endsWith('.')) throw IOException("Refused ${request.url.host}: a host that ends in a dot would skip its certificate pins")
        return chain.proceed(request)
    }
}
