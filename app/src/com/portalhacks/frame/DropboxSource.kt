package com.portalhacks.frame

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Calendar
import java.util.TimeZone

/**
 * Photos from a folder in the user's own Dropbox, with all of its subfolders.
 *
 * An album "URL" has the form `dropbox:/Path/To/Folder` (`dropbox:/` is the whole Dropbox).
 * With this form, [Albums], [AlbumCache] and the Settings album list work with no change.
 *
 * Each [Slide.id] is `dropbox:id:<file id>`. A file ID does not change when the file moves
 * or the access token changes, so [ImageLoader] downloads each photo one time only.
 *
 * The album is not the whole folder: [fetch] returns today's set from [DropboxLibrary].
 */
internal object DropboxSource : PhotoProvider {
    const val SCHEME = "dropbox:"
    private const val TAG = "PortalFrame"
    private const val LIST_LIMIT = 2000

    /** Download this many photos early on a new day (30 minutes at 6 seconds each). */
    private const val PREFETCH_MAX = 300

    override val displayName: String = "Dropbox"

    override fun matches(url: String): Boolean = url.startsWith("$SCHEME/")

    /** True for a slide ID that this source made. */
    fun isSlideId(id: String): Boolean = id.startsWith(SCHEME + "id:")

    /** The Dropbox path for an album URL. The API uses "" for the root folder. */
    fun pathOf(url: String): String = url.removePrefix(SCHEME).trimEnd('/')

    fun albumUrl(path: String): String = SCHEME + path.ifEmpty { "/" }

    /**
     * Today's photos for the album: sync the index with Dropbox, then take today's set from
     * [DropboxLibrary]. When Dropbox cannot be reached, today's set comes from the saved index.
     */
    @Throws(Exception::class)
    override fun fetch(url: String): Album {
        val ctx = FrameApp.appContext
        val path = pathOf(url)
        val lib = DropboxLibrary.forAlbum(ctx, url)
        try {
            lib.sync(ctx, path)
        } catch (e: IOException) {
            if (lib.allIds().isEmpty()) throw e
            Log.w(TAG, "dropbox: sync failed, using the saved index", e)
        }
        val prefs = ctx.getSharedPreferences(ConfigReceiver.PREFS, Context.MODE_PRIVATE)
        val today =
            lib.today(
                day = DailyPlan.dayKey(),
                localDate = DailyPlan.localDate(),
                seen = DropboxSeen.snapshot(ctx),
                previousShown = DropboxSeen.previousDayCount(ctx),
                delayMs = prefs.getLong(ConfigReceiver.KEY_DELAY_MS, ConfigReceiver.DEFAULT_DELAY_MS),
                pairs = prefs.getBoolean(ConfigReceiver.KEY_PAIRS, ConfigReceiver.DEFAULT_PAIRS),
            )
        if (today.newDay) startNewDay(ctx, lib, today)
        val slides = today.ids.mapNotNull { lib.entry(it) }.map { Slide(SCHEME + it.id, null, it.timeMs) }
        return Album(titleOf(path), slides)
    }

    /**
     * On a new day: delete cached photos that are not in today's or yesterday's set, then
     * download the first photos of today's set in the background.
     */
    private fun startNewDay(
        ctx: Context,
        lib: DropboxLibrary,
        today: DropboxLibrary.Today,
    ) {
        val keep = (today.ids + today.previous).mapTo(HashSet()) { SCHEME + it }
        val drop = lib.allIds().map { SCHEME + it }.filter { it !in keep }
        val first = today.ids.take(PREFETCH_MAX).map { SCHEME + it }
        Thread({
            val deleted = DropboxCache.delete(ctx, drop)
            var fetched = 0
            for (id in first) if (DropboxCache.ensure(ctx, id)) fetched++
            Log.i(TAG, "dropbox: new day, ${today.ids.size} photos; deleted $deleted, downloaded $fetched")
        }, "DropboxPrefetch").apply { isDaemon = true }.start()
    }

    /** The subfolders of [path], sorted by name, for the folder picker in Settings. */
    @Throws(IOException::class)
    fun subfolders(path: String): List<Folder> {
        val ctx = FrameApp.appContext
        val out = ArrayList<Folder>()
        var page =
            DropboxApi.rpc(
                DropboxAuth.accessToken(ctx),
                "files/list_folder",
                JSONObject().put("path", path).put("limit", LIST_LIMIT),
            )
        while (true) {
            val batch = page.optJSONArray("entries") ?: JSONArray()
            for (i in 0 until batch.length()) {
                val e = batch.getJSONObject(i)
                if (e.optString(".tag") == "folder") {
                    out.add(Folder(e.optString("name"), e.optString("path_display")))
                }
            }
            if (!page.optBoolean("has_more")) break
            page =
                DropboxApi.rpc(
                    DropboxAuth.accessToken(ctx),
                    "files/list_folder/continue",
                    JSONObject().put("cursor", page.getString("cursor")),
                )
        }
        return out.sortedBy { it.name.lowercase() }
    }

    class Folder(val name: String, val path: String)

    private fun titleOf(path: String): String = path.substringAfterLast('/').ifEmpty { "Dropbox" }
}

/** Pure functions that turn Dropbox folder entries into index entries. No Android calls, so unit tests can run them. */
internal object DropboxListing {
    /** File types that Dropbox can make a thumbnail of and that are photos. */
    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "heic", "heif", "webp", "gif", "bmp", "tif", "tiff")

    // "2024-07-12 14.33.21.jpg" (Dropbox camera uploads), "IMG_20240712_143321.jpg", "PXL_20240712_143321123.jpg"
    private val FILE_DATE = Regex("""(?<!\d)(\d{4})-?(\d{2})-?(\d{2})[ _T-]?(\d{2})[.:\-]?(\d{2})[.:\-]?(\d{2})""")

    // A date in a folder name: "2024-07-12", "2024-07 Lisbon", "2024"
    private val FOLDER_DATE = Regex("""(?<!\d)(\d{4})(?:[-_.](\d{2}))?(?:[-_.](\d{2}))?(?!\d)""")

    private const val MIN_YEAR = 1900
    private const val MAX_YEAR = 2100
    private const val MONTHS = 12
    private const val MAX_DAY = 31
    private const val HOURS = 23
    private const val MINUTES = 59

    /**
     * The index entry for one `files/list_folder` entry, or null if it is not a photo.
     * [tzOffsetMs] changes `client_modified` (a UTC instant) into a local wall-clock time,
     * which is the form that [Slide.timeMs] uses.
     */
    fun entry(
        e: JSONObject,
        tzOffsetMs: Long,
    ): IndexEntry? {
        if (!isPhoto(e)) return null
        val path = e.optString("path_display")
        return IndexEntry(e.optString("id"), timeOf(path, e.optString("client_modified"), tzOffsetMs), path)
    }

    private fun isPhoto(e: JSONObject): Boolean {
        val ext = e.optString("name").substringAfterLast('.', "").lowercase()
        return e.optString(".tag") == "file" && ext in IMAGE_EXTS && e.optString("id").isNotEmpty()
    }

    /**
     * The capture time as a wall clock in UTC millis. The order of preference:
     *  1. a date and time in the file name,
     *  2. a date in the name of the nearest parent folder that has one,
     *  3. `client_modified` moved to local time.
     */
    fun timeOf(
        path: String,
        clientModified: String,
        tzOffsetMs: Long,
    ): Long {
        val segments = path.split('/').filter { it.isNotEmpty() }
        val fileName = segments.lastOrNull().orEmpty()
        fileDate(fileName)?.let { return it }
        for (folder in segments.dropLast(1).asReversed()) {
            folderDate(folder)?.let { return it }
        }
        return isoUtc(clientModified)?.plus(tzOffsetMs) ?: Slide.NO_DATE
    }

    fun fileDate(name: String): Long? {
        val m = FILE_DATE.find(name) ?: return null
        val v = m.groupValues.drop(1).map { it.toInt() }
        return utc(v[0], v[1], v[2], v[3], v[4], v[5])
    }

    fun folderDate(name: String): Long? {
        for (m in FOLDER_DATE.findAll(name)) {
            val year = m.groupValues[1].toInt()
            val month = m.groupValues[2].toIntOrNull() ?: 1
            val day = m.groupValues[3].toIntOrNull() ?: 1
            utc(year, month, day, 0, 0, 0)?.let { return it }
        }
        return null
    }

    /** Parse "2024-07-12T14:33:21Z". */
    fun isoUtc(s: String): Long? {
        val m = Regex("""^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})Z$""").find(s) ?: return null
        val v = m.groupValues.drop(1).map { it.toInt() }
        return utc(v[0], v[1], v[2], v[3], v[4], v[5])
    }

    @Suppress("LongParameterList")
    private fun utc(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int,
    ): Long? {
        val valid =
            year in MIN_YEAR..MAX_YEAR && month in 1..MONTHS && day in 1..MAX_DAY &&
                hour in 0..HOURS && minute in 0..MINUTES && second in 0..MINUTES
        if (!valid) return null
        val c = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        c.clear()
        c.isLenient = false
        c.set(year, month - 1, day, hour, minute, second)
        // A non-lenient Calendar throws for a date that does not exist, for example 31 February.
        return runCatching { c.timeInMillis }.getOrNull()
    }
}

/** The disk cache for Dropbox photos. It uses the same files as [ImageLoader]. */
internal object DropboxCache {
    private const val MAX_IMAGE_BYTES = 30 * 1024 * 1024

    /** Make sure that the photo [id] is in the disk cache. Downloads it if it is not. Returns false on failure. */
    fun ensure(
        ctx: Context,
        id: String,
    ): Boolean {
        val f = ImageLoader.cacheFile(ctx, id)
        if (f.exists() && f.length() > 0L) return true
        return try {
            val token = DropboxAuth.accessToken(ctx)
            DropboxApi.downloadThumbnail(token, id.removePrefix(DropboxSource.SCHEME), f, MAX_IMAGE_BYTES)
        } catch (e: IOException) {
            Log.w("PortalFrame", "dropbox download failed $id", e)
            false
        }
    }

    /** Delete the cached files of these photo IDs. Returns how many files it deleted. */
    fun delete(
        ctx: Context,
        ids: Collection<String>,
    ): Int = ids.count { ImageLoader.cacheFile(ctx, it).delete() }
}
