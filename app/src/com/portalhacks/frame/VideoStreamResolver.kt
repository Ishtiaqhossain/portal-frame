package com.portalhacks.frame

import android.util.Log
import java.io.IOException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL

/**
 * Resolves Google Photos `=m22`/`=m18` video endpoints to direct streamable HTTPS URLs without
 * downloading the MP4 body, enforcing HTTPS and a strict Google media CDN host allowlist on both
 * the request and any redirect target.
 */
internal object VideoStreamResolver {
    private const val TAG = "PortalFrame"
    private const val PROBE_TIMEOUT_MS = 8_000
    private val ALLOWED_HOSTS = listOf(".googleusercontent.com", ".googlevideo.com")

    /** Ordered MP4 stream candidates for [videoUrl]: 720p (`=m22`) first, then 360p (`=m18`). */
    fun candidates(videoUrl: String): List<String> =
        if (videoUrl.endsWith("=m22")) {
            listOf(videoUrl, videoUrl.removeSuffix("=m22") + "=m18")
        } else {
            listOf(videoUrl)
        }

    /** True only for HTTPS URLs hosted on Google's media/video CDN domains. */
    fun isAllowedUrl(urlStr: String?): Boolean {
        if (urlStr == null || !urlStr.startsWith("https://")) {
            return false
        }
        val host =
            try {
                URL(urlStr).host.lowercase()
            } catch (_: MalformedURLException) {
                return false
            }
        return ALLOWED_HOSTS.any { host.endsWith(it) }
    }

    /** Resolve [candidate] to a direct HTTPS stream URL, or `null` if unreachable or disallowed. */
    fun resolve(candidate: String): String? {
        if (!isAllowedUrl(candidate)) {
            Log.w(TAG, "refusing video URL outside allowed Google hosts")
            return null
        }
        var conn: HttpURLConnection? = null
        return try {
            conn =
                openHttpsConnection(
                    candidate,
                    followRedirects = false,
                    connectTimeoutMs = PROBE_TIMEOUT_MS,
                    readTimeoutMs = PROBE_TIMEOUT_MS,
                )
            extractAllowedStreamUrl(conn)
        } catch (e: IOException) {
            Log.w(TAG, "video stream probe failed: ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun extractAllowedStreamUrl(conn: HttpURLConnection): String? {
        val code = conn.responseCode
        if (code in 300..399) {
            val loc = conn.getHeaderField("Location")
            return if (isAllowedUrl(loc)) loc else null
        }
        val ctype = conn.contentType ?: ""
        val ok = code in 200..299 && (ctype.startsWith("video/") || ctype.contains("mp4"))
        return if (ok && isAllowedUrl(conn.url.toString())) conn.url.toString() else null
    }
}
