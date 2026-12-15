package com.portalhacks.frame

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

private const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000
private const val DEFAULT_READ_TIMEOUT_MS = 20_000
internal const val SHORT_CONNECT_TIMEOUT_MS = 10_000
internal const val SHORT_READ_TIMEOUT_MS = 12_000

/**
 * Open an HTTPS-only [HttpURLConnection] with the app's standard User-Agent and timeouts.
 * Shared across album providers, image downloads, video stream probes, weather, and fortunes.
 */
@Throws(IOException::class)
internal fun openHttpsConnection(
    urlStr: String?,
    followRedirects: Boolean,
    connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
): HttpURLConnection {
    if (urlStr == null || !urlStr.startsWith("https://")) {
        throw IOException("refusing non-HTTPS URL")
    }
    return (URL(urlStr).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = followRedirects
        connectTimeout = connectTimeoutMs
        readTimeout = readTimeoutMs
        setRequestProperty("User-Agent", ImageLoader.UA)
    }
}
