package com.portalhacks.frame

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * A small client for the Dropbox HTTP API. It uses [HttpURLConnection] directly, the same as
 * the other sources in this app (no HTTP library).
 *
 * The app requests only the read scopes `files.metadata.read` and `files.content.read`.
 */
internal object DropboxApi {
    private const val API = "https://api.dropboxapi.com/2/"
    private const val CONTENT = "https://content.dropboxapi.com/2/"
    const val TOKEN_URL = "https://api.dropboxapi.com/oauth2/token"

    /** Thumbnail size that Dropbox makes. The Portal screen is 1280x800; the rest is room for pan and zoom. */
    private const val THUMB_SIZE = "w2048h1536"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_ERROR_CHARS = 300

    /** A response from Dropbox with a status other than 200. */
    class HttpError(val code: Int, val body: String) :
        IOException("Dropbox HTTP $code: ${body.take(MAX_ERROR_CHARS)}")

    /** Call an RPC endpoint (for example `files/list_folder`) and return the JSON response. */
    @Throws(IOException::class)
    fun rpc(
        accessToken: String,
        endpoint: String,
        args: JSONObject?,
    ): JSONObject {
        val c = open(API + endpoint)
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Authorization", "Bearer $accessToken")
            c.setRequestProperty("Content-Type", "application/json")
            // Dropbox wants the literal JSON "null" for an endpoint with no arguments.
            val body = (args?.toString() ?: "null").toByteArray(StandardCharsets.UTF_8)
            c.outputStream.use { it.write(body) }
            return JSONObject(readOk(c))
        } finally {
            c.disconnect()
        }
    }

    /** POST a form to the OAuth token endpoint and return the JSON response. */
    @Throws(IOException::class)
    fun postForm(
        url: String,
        fields: Map<String, String>,
    ): JSONObject {
        val c = open(url)
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            val body = fields.entries.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }
            c.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            return JSONObject(readOk(c))
        } finally {
            c.disconnect()
        }
    }

    /**
     * Download a JPEG thumbnail of the file [fileId] (for example `id:abc123`) into [dest].
     * Returns false if Dropbox refuses or the image is larger than [maxBytes].
     */
    @Throws(IOException::class)
    fun downloadThumbnail(
        accessToken: String,
        fileId: String,
        dest: File,
        maxBytes: Int,
    ): Boolean {
        val arg =
            JSONObject()
                .put("resource", JSONObject().put(".tag", "path").put("path", fileId))
                .put("format", "jpeg")
                .put("size", THUMB_SIZE)
                .put("mode", "bestfit")
        val c = open(CONTENT + "files/get_thumbnail_v2")
        try {
            c.requestMethod = "POST"
            c.setRequestProperty("Authorization", "Bearer $accessToken")
            c.setRequestProperty("Dropbox-API-Arg", headerSafe(arg.toString()))
            if (c.responseCode != HttpURLConnection.HTTP_OK) {
                throw HttpError(c.responseCode, readAll(c.errorStream))
            }
            val tmp = File(dest.absolutePath + ".tmp")
            val complete =
                BufferedInputStream(c.inputStream).use { input ->
                    FileOutputStream(tmp).use { out -> copyCapped(input, out, maxBytes) }
                }
            if (!complete) {
                tmp.delete()
                return false
            }
            return tmp.renameTo(dest)
        } finally {
            c.disconnect()
        }
    }

    /** Copy [input] to [out]. Returns false (and stops) when the data is larger than [maxBytes]. */
    private fun copyCapped(
        input: InputStream,
        out: java.io.OutputStream,
        maxBytes: Int,
    ): Boolean {
        val buf = ByteArray(8192)
        var total = 0
        var n = input.read(buf)
        while (n != -1 && total + n <= maxBytes) {
            out.write(buf, 0, n)
            total += n
            n = input.read(buf)
        }
        return n == -1
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = CONNECT_TIMEOUT_MS
        c.readTimeout = READ_TIMEOUT_MS
        return c
    }

    private fun readOk(c: HttpURLConnection): String {
        val code = c.responseCode
        if (code != HttpURLConnection.HTTP_OK) throw HttpError(code, readAll(c.errorStream))
        return readAll(c.inputStream)
    }

    private fun readAll(input: InputStream?): String {
        if (input == null) return ""
        input.use {
            val out = ByteArrayOutputStream()
            it.copyTo(out)
            return out.toString("UTF-8")
        }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /**
     * HTTP headers must be ASCII. Dropbox accepts JSON with non-ASCII characters escaped
     * as `\uXXXX`, so escape them here.
     */
    fun headerSafe(json: String): String {
        val sb = StringBuilder(json.length)
        for (ch in json) {
            if (ch.code < 0x80) sb.append(ch) else sb.append(String.format(Locale.ROOT, "\\u%04x", ch.code))
        }
        return sb.toString()
    }
}
