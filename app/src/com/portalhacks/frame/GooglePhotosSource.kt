package com.portalhacks.frame

import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.util.LinkedHashSet
import java.util.regex.Pattern

/**
 * Fetches photos from a public Google Photos *shared album* link by scraping the
 * share page (the official Library API was deprecated 2025-03-31). The page
 * embeds each media item as a JS array; we segment by media item and, per item,
 * pull the thumbnail URL, classify photo-vs-video, and read the capture date.
 *
 * Unofficial — can break if Google changes the page format. Callers should fall
 * back to bundled images when this returns empty.
 */
internal object GooglePhotosSource : PhotoProvider {
    override val displayName = "Google Photos"

    override fun matches(url: String): Boolean =
        url.startsWith("https://photos.app.goo.gl/") ||
            url.startsWith("https://photos.google.com/share/")

    private const val TAG = "PortalFrame"
    private const val IMG_WIDTH = 1280

    // Start of each media item: ["<AF1Qip mediaKey>",["https://lh3...
    private val ITEM: Pattern =
        Pattern.compile(
            "\\[\"AF1Qip[A-Za-z0-9_\\-]+\",\\[\"https://lh3\\.googleusercontent\\.com/",
        )

    // First thumbnail (base url, width, height) within an item.
    private val THUMB: Pattern =
        Pattern.compile(
            "\"(https://lh3\\.googleusercontent\\.com/[^\"]+?)\",(\\d{2,5}),(\\d{2,5})",
        )

    // Capture time (ms) , "mediaId" , tzOffset(ms)
    private val DATE: Pattern =
        Pattern.compile(
            ",(\\d{13}),\"[A-Za-z0-9_\\-]+\",(-?\\d{5,9}),",
        )

    // Positive video signals in Google Photos' share-page payload:
    //  - VIDEO_MARKER: an inline transcoded download URL (present on some responses).
    //  - VIDEO_EXT_KEY: Google Photos' video metadata extension ("76647426":[durationMs,...]),
    //    distinct from Motion Photos ("146008172") and absent on still photos.
    private const val VIDEO_MARKER = "video-downloads.googleusercontent.com"
    private const val VIDEO_EXT_KEY = "\"76647426\":"

    private val SHARE_URL: Pattern =
        Pattern.compile(
            "(https://photos\\.google\\.com/share/[A-Za-z0-9_\\-]+\\?key=[A-Za-z0-9_\\-]+)",
        )

    // Album name from the share page's Open Graph title (content/property order varies).
    private val OG_TITLE_A: Pattern =
        Pattern.compile(
            "<meta[^>]+property=\"og:title\"[^>]+content=\"([^\"]*)\"",
        )
    private val OG_TITLE_B: Pattern =
        Pattern.compile(
            "<meta[^>]+content=\"([^\"]*)\"[^>]+property=\"og:title\"",
        )

    @Throws(Exception::class)
    override fun fetch(shareUrl: String): Album {
        var html = httpGet(shareUrl)
        var slides = parse(html)
        if (slides.isEmpty()) {
            val sm = SHARE_URL.matcher(html)
            if (sm.find()) {
                val longUrl = sm.group(1)!!.replace("\\u003d", "=").replace("\\/", "/")
                Log.i(TAG, "following embedded share url: $longUrl")
                html = httpGet(longUrl)
                slides = parse(html)
            }
        }
        val title = parseTitle(html)
        Log.i(TAG, "Google Photos album: ${slides.size} item(s), title='$title'")
        return Album(title, slides)
    }

    private fun parseTitle(html: String): String {
        var m = OG_TITLE_A.matcher(html)
        if (!m.find()) {
            m = OG_TITLE_B.matcher(html)
            if (!m.find()) {
                return ""
            }
        }
        val t =
            m.group(1)!!
                .replace("&amp;", "&").replace("&#39;", "'").replace("&quot;", "\"").trim()
        // The generic site title isn't an album name.
        return if (t.equals("Google Photos", ignoreCase = true)) "" else t
    }

    internal fun parse(html: String): List<Slide> {
        val out = ArrayList<Slide>()
        val seen: MutableSet<String> = LinkedHashSet()
        val starts = ArrayList<Int>()
        val im = ITEM.matcher(html)
        while (im.find()) {
            starts.add(im.start())
        }
        var videos = 0
        for (k in starts.indices) {
            val end = if (k + 1 < starts.size) starts[k + 1] else html.length
            val slide = parseItem(html.substring(starts[k], end), seen) ?: continue
            if (slide.isVideo) {
                videos++
            }
            out.add(slide)
        }
        if (videos > 0) {
            Log.i(TAG, "found $videos video(s) in album")
        }
        return out
    }

    private fun parseItem(
        item: String,
        seen: MutableSet<String>,
    ): Slide? {
        val tm = THUMB.matcher(item)
        if (!tm.find()) return null
        val w = tm.group(2)!!.toInt()
        val h = tm.group(3)!!.toInt()
        if (w < 256 || h < 256) return null
        var base = tm.group(1)!!
        val eq = base.indexOf('=')
        if (eq > 0) {
            base = base.substring(0, eq)
        }
        base = base.replace("\\/", "/")
        if (!seen.add(base)) return null
        val video = item.contains(VIDEO_EXT_KEY) || item.contains(VIDEO_MARKER)
        val posterUrl = "$base=w$IMG_WIDTH"
        val videoUrl = if (video) "$base=m22" else null
        return Slide(posterUrl, null, captureMillis(item), h > w, videoUrl)
    }

    /**
     * Capture instant in epoch millis, shifted by the photo's timezone offset so
     * the value reads as the local wall clock when formatted in UTC. Returns
     * [Slide.NO_DATE] when the item carries no timestamp.
     */
    private fun captureMillis(item: String): Long {
        val dm = DATE.matcher(item)
        if (dm.find()) {
            try {
                val t = dm.group(1)!!.toLong()
                val tz = dm.group(2)!!.toLong()
                return t + tz
            } catch (ignored: NumberFormatException) {
            }
        }
        return Slide.NO_DATE
    }

    // Cap how much of the share page we'll buffer: it's normally a few MB, and an
    // unbounded read of a hostile/oversized response could exhaust memory.
    private const val MAX_HTML_BYTES = 12 * 1024 * 1024

    @Throws(Exception::class)
    private fun httpGet(urlStr: String?): String {
        var c: HttpURLConnection? = null
        try {
            c = openHttpsConnection(urlStr, followRedirects = true)
            c.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            val code = c.responseCode
            Log.i(TAG, "album http $code -> ${c.url}")
            val `in` = BufferedInputStream(c.inputStream)
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var n: Int
            var total = 0
            while (`in`.read(buf).also { n = it } != -1) {
                total += n
                if (total > MAX_HTML_BYTES) {
                    `in`.close()
                    throw IOException("album page exceeds $MAX_HTML_BYTES bytes")
                }
                bos.write(buf, 0, n)
            }
            `in`.close()
            return bos.toString("UTF-8")
        } finally {
            c?.disconnect()
        }
    }
}
