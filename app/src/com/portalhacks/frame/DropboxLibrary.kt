package com.portalhacks.frame

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random

/** One photo in the index of a Dropbox album. */
internal data class IndexEntry(val id: String, val timeMs: Long, val path: String)

/**
 * The full photo index of one Dropbox album, and the set of photos for today.
 *
 * Files in `filesDir/dropbox/<hash of album URL>/`:
 *  - `index.tsv`: one line per photo: ID, time, path.
 *  - `deck.txt`: the deck position on line 1, then the shuffled photo IDs.
 *  - `today.json`: the day, today's set, and yesterday's set.
 *  - `cursor.txt`: the `list_folder` cursor, for a sync that gets only the changes.
 *
 * Each day takes the next photos from the deck, so every photo shows before any photo repeats.
 * See [DailyPlan] for the rules.
 */
internal class DropboxLibrary internal constructor(private val dir: File) {
    private val index = DropboxIndex(dir)

    private val deckFile get() = File(dir, "deck.txt")
    private val todayFile get() = File(dir, "today.json")

    /** Today's photo IDs, and whether this call started a new day. */
    class Today(val ids: List<String>, val previous: List<String>, val newDay: Boolean)

    fun entry(id: String): IndexEntry? = index.entry(id)

    fun allIds(): Set<String> = index.allIds()

    /** See [DropboxIndex.sync]. */
    @Throws(IOException::class)
    fun sync(
        ctx: Context,
        path: String,
    ): Boolean = index.sync(ctx, path)

    /**
     * Today's set. On a new day, it starts with the On This Day photos and the next photos from
     * the deck. On each call, it adds photos from the deck when fewer than 90 minutes of
     * unseen photos remain.
     *
     * [seen] holds slide IDs (`dropbox:id:…`), the same form as [DropboxSeen]. The index and the
     * deck use Dropbox IDs (`id:…`), so this function changes the form before it compares.
     */
    @Synchronized
    @Suppress("LongParameterList")
    fun today(
        day: String,
        localDate: Triple<Int, Int, Int>,
        seen: Set<String>,
        previousShown: Int,
        delayMs: Long,
        pairs: Boolean,
        random: Random = Random.Default,
    ): Today {
        val seenIds = seen.mapTo(HashSet()) { it.removePrefix(DropboxSource.SCHEME) }
        val ids = index.allIds()
        val deck = loadDeck()
        DailyPlan.reconcile(deck, ids, random)

        val stored = todayFile.takeIf { it.exists() }?.let { JSONObject(it.readText()) }
        val newDay = stored?.optString("day") != day
        val previous: List<String>
        val set = LinkedHashSet<String>()
        if (newDay) {
            previous = stored?.optJSONArray("set")?.let(::strings).orEmpty()
            val (year, month, dayOfMonth) = localDate
            set.addAll(DailyPlan.onThisDay(index.entries(), year, month, dayOfMonth))
            val first = maxOf(previousShown, DailyPlan.lookaheadCount(delayMs, pairs))
            set.addAll(DailyPlan.take(deck, first, set, random))
        } else {
            previous = stored?.optJSONArray("previous")?.let(::strings).orEmpty()
            stored?.optJSONArray("set")?.let(::strings)?.filterTo(set) { it in ids }
        }
        val unseen = set.count { it !in seenIds }
        val more = DailyPlan.topUp(unseen, delayMs, pairs)
        if (more > 0) set.addAll(DailyPlan.take(deck, more, set, random))

        saveDeck(deck)
        todayFile.writeText(
            JSONObject()
                .put("day", day)
                .put("set", JSONArray(set.toList()))
                .put("previous", JSONArray(previous))
                .toString(),
        )
        return Today(set.toList(), previous, newDay)
    }

    private fun loadDeck(): DailyPlan.Deck {
        if (!deckFile.exists()) return DailyPlan.Deck(ArrayList(), 0)
        val lines = deckFile.readLines()
        val pos = lines.firstOrNull()?.toIntOrNull() ?: 0
        return DailyPlan.Deck(lines.drop(1).filterTo(ArrayList()) { it.isNotEmpty() }, pos)
    }

    private fun saveDeck(deck: DailyPlan.Deck) {
        val tmp = File(dir, "deck.txt.tmp")
        tmp.bufferedWriter().use { w ->
            w.append(deck.pos.toString()).append('\n')
            for (id in deck.ids) w.append(id).append('\n')
        }
        tmp.renameTo(deckFile)
    }

    private fun strings(a: JSONArray): List<String> = (0 until a.length()).map { a.getString(it) }

    companion object {
        private val libraries = HashMap<String, DropboxLibrary>()

        /** The library for an album URL. One instance per album, so its lock covers all callers. */
        @Synchronized
        fun forAlbum(
            ctx: Context,
            url: String,
        ): DropboxLibrary =
            libraries.getOrPut(url) {
                DropboxLibrary(File(root(ctx), Integer.toHexString(url.hashCode())))
            }

        fun root(ctx: Context): File = File(ctx.filesDir, "dropbox")
    }
}

/**
 * The list of all photos in one Dropbox album (`index.tsv`), kept in step with Dropbox.
 * The first sync lists the whole folder. Later syncs send the saved cursor (`cursor.txt`), and
 * Dropbox returns only the changes.
 */
internal class DropboxIndex(private val dir: File) {
    private val index = LinkedHashMap<String, IndexEntry>()
    private var loaded = false

    private val indexFile get() = File(dir, "index.tsv")
    private val cursorFile get() = File(dir, "cursor.txt")

    @Synchronized
    fun entry(id: String): IndexEntry? {
        load()
        return index[id]
    }

    @Synchronized
    fun allIds(): Set<String> {
        load()
        return LinkedHashSet(index.keys)
    }

    @Synchronized
    fun entries(): List<IndexEntry> {
        load()
        return ArrayList(index.values)
    }

    /** Get the changes from Dropbox and save them. Returns true if the index changed. */
    @Synchronized
    @Throws(IOException::class)
    fun sync(
        ctx: Context,
        path: String,
    ): Boolean {
        load()
        val cursor = cursorFile.takeIf { it.exists() }?.readText()?.trim().orEmpty()
        val changed =
            if (cursor.isEmpty()) {
                fullSync(ctx, path)
            } else {
                try {
                    incrementalSync(ctx, cursor)
                } catch (e: DropboxApi.HttpError) {
                    // 409 "reset": Dropbox no longer accepts the cursor. List everything again.
                    if (e.code != HTTP_CONFLICT || !e.body.contains("reset")) throw e
                    Log.i(TAG, "dropbox: cursor reset, listing the whole folder again")
                    fullSync(ctx, path)
                }
            }
        if (changed) save()
        return changed
    }

    private fun fullSync(
        ctx: Context,
        path: String,
    ): Boolean {
        val first =
            DropboxApi.rpc(
                DropboxAuth.accessToken(ctx),
                "files/list_folder",
                JSONObject()
                    .put("path", path)
                    .put("recursive", true)
                    .put("include_non_downloadable_files", false)
                    .put("limit", LIST_LIMIT),
            )
        val fresh = LinkedHashMap<String, IndexEntry>()
        val cursor = pages(ctx, first) { e -> DropboxListing.entry(e, localTzOffsetMs())?.let { fresh[it.id] = it } }
        val changed = fresh != index
        index.clear()
        index.putAll(fresh)
        cursorFile.writeText(cursor)
        Log.i(TAG, "dropbox: full listing, ${index.size} photos")
        return changed
    }

    private fun incrementalSync(
        ctx: Context,
        cursor: String,
    ): Boolean {
        val first =
            DropboxApi.rpc(
                DropboxAuth.accessToken(ctx),
                "files/list_folder/continue",
                JSONObject().put("cursor", cursor),
            )
        var changed = false
        val next =
            pages(ctx, first) { e ->
                when (e.optString(".tag")) {
                    "deleted" -> changed = removeUnder(e.optString("path_lower")) || changed
                    "file" ->
                        DropboxListing.entry(e, localTzOffsetMs())?.let {
                            if (index[it.id] != it) {
                                index[it.id] = it
                                changed = true
                            }
                        }
                }
            }
        cursorFile.writeText(next)
        if (changed) Log.i(TAG, "dropbox: index updated, ${index.size} photos")
        return changed
    }

    /** Call [onEntry] for each entry of [first] and the pages after it. Returns the last cursor. */
    private fun pages(
        ctx: Context,
        first: JSONObject,
        onEntry: (JSONObject) -> Unit,
    ): String {
        var page = first
        while (true) {
            val entries = page.optJSONArray("entries") ?: JSONArray()
            for (i in 0 until entries.length()) entries.optJSONObject(i)?.let(onEntry)
            if (!page.optBoolean("has_more")) return page.getString("cursor")
            page =
                DropboxApi.rpc(
                    DropboxAuth.accessToken(ctx),
                    "files/list_folder/continue",
                    JSONObject().put("cursor", page.getString("cursor")),
                )
        }
    }

    /** A deleted entry can be a file or a folder. Remove the path and everything under it. */
    private fun removeUnder(pathLower: String): Boolean {
        if (pathLower.isEmpty()) return false
        return index.values.removeIf {
            val p = it.path.lowercase(Locale.ROOT)
            p == pathLower || p.startsWith("$pathLower/")
        }
    }

    private fun load() {
        if (loaded) return
        dir.mkdirs()
        if (indexFile.exists()) {
            indexFile.forEachLine { line ->
                val f = line.split('\t')
                if (f.size == INDEX_FIELDS) index[f[0]] = IndexEntry(f[0], f[1].toLong(), f[2])
            }
        }
        loaded = true
    }

    private fun save() {
        val tmp = File(dir, "index.tsv.tmp")
        tmp.bufferedWriter().use { w ->
            for (e in index.values) {
                w.append(e.id).append('\t').append(e.timeMs.toString()).append('\t').append(e.path).append('\n')
            }
        }
        tmp.renameTo(indexFile)
    }

    private companion object {
        const val TAG = "PortalFrame"
        const val LIST_LIMIT = 2000
        const val HTTP_CONFLICT = 409
        const val INDEX_FIELDS = 3
    }
}

/**
 * The Dropbox photos that the slideshow showed today. The slideshow plays only the photos of
 * today's set that are not on this list. The list is a file `seen-<day>.txt` with one ID for
 * each line. Frame adds a line for each photo shown.
 */
internal object DropboxSeen {
    private var day: String? = null
    private val seen = HashSet<String>()

    @Synchronized
    fun mark(
        ctx: Context,
        id: String,
    ) {
        refresh(ctx)
        if (seen.add(id)) {
            try {
                file(ctx, day!!).appendText(id + "\n")
            } catch (e: IOException) {
                Log.w("PortalFrame", "dropbox: could not save a seen photo", e)
            }
        }
    }

    @Synchronized
    fun snapshot(ctx: Context): Set<String> {
        refresh(ctx)
        return HashSet(seen)
    }

    /** How many photos showed on the last earlier day that has a list, or 0. */
    @Synchronized
    fun previousDayCount(ctx: Context): Int {
        val today = DailyPlan.dayKey()
        val last = files(ctx).filter { dayOf(it) < today }.maxByOrNull { dayOf(it) } ?: return 0
        return last.readLines().count { it.isNotEmpty() }
    }

    /**
     * Leave out the Dropbox photos already seen today. If that leaves no Dropbox photos (all
     * seen, and no top-up because there is no network), keep them all: a repeat is better
     * than an empty frame.
     */
    fun filter(
        ctx: Context,
        slides: List<Slide>,
    ): List<Slide> {
        if (slides.none { DropboxSource.isSlideId(it.id) }) return slides
        return unseen(slides, snapshot(ctx))
    }

    /** The pure rule of [filter]. */
    fun unseen(
        slides: List<Slide>,
        seen: Set<String>,
    ): List<Slide> {
        val out = slides.filter { !DropboxSource.isSlideId(it.id) || it.id !in seen }
        return if (out.any { DropboxSource.isSlideId(it.id) }) out else slides
    }

    private fun refresh(ctx: Context) {
        val today = DailyPlan.dayKey()
        if (day == today) return
        day = today
        seen.clear()
        val f = file(ctx, today)
        if (f.exists()) f.forEachLine { if (it.isNotEmpty()) seen.add(it) }
        // Keep today's list and the last earlier one (for previousDayCount). Delete the others.
        val earlier = files(ctx).filter { dayOf(it) < today }.sortedBy { dayOf(it) }
        earlier.dropLast(1).forEach { it.delete() }
    }

    private fun file(
        ctx: Context,
        day: String,
    ): File = File(DropboxLibrary.root(ctx).apply { mkdirs() }, "seen-$day.txt")

    private fun files(ctx: Context): List<File> {
        val all = DropboxLibrary.root(ctx).listFiles { f -> f.name.startsWith("seen-") }
        return all?.toList().orEmpty()
    }

    private fun dayOf(f: File): String = f.name.removePrefix("seen-").removeSuffix(".txt")
}

/** The pure rules for the daily set. No Android calls, so unit tests can run them. */
internal object DailyPlan {
    /** Keep at least this much unseen time in today's set. */
    const val LOOKAHEAD_MS = 90 * 60_000L
    private const val MIN_DELAY_MS = 1000L

    /** A shuffled order of all photo IDs, and the position of the next photo. */
    class Deck(val ids: MutableList<String>, var pos: Int)

    /** Today as `yyyy-MM-dd` in the local time zone. */
    fun dayKey(now: Long = System.currentTimeMillis()): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))
    }

    /** Today's local date as (year, month 1-12, day of month). */
    fun localDate(): Triple<Int, Int, Int> {
        val c = Calendar.getInstance()
        return Triple(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
    }

    /** The number of photos that fill [LOOKAHEAD_MS]. A pair shows two photos on one screen. */
    fun lookaheadCount(
        delayMs: Long,
        pairs: Boolean,
    ): Int {
        val screens = (LOOKAHEAD_MS / delayMs.coerceAtLeast(MIN_DELAY_MS)).toInt()
        return if (pairs) screens * 2 else screens
    }

    /** How many photos to add so that the unseen photos fill [LOOKAHEAD_MS]. */
    fun topUp(
        unseen: Int,
        delayMs: Long,
        pairs: Boolean,
    ): Int = maxOf(0, lookaheadCount(delayMs, pairs) - unseen)

    /**
     * Make the deck match the index: remove IDs that are not in [valid], and put new IDs at
     * random positions in the part of the deck that is not used yet.
     */
    fun reconcile(
        deck: Deck,
        valid: Set<String>,
        random: Random,
    ) {
        val head = ArrayList<String>()
        val tail = ArrayList<String>()
        val known = HashSet<String>(deck.ids.size)
        deck.ids.forEachIndexed { i, id ->
            known.add(id)
            if (id in valid) (if (i < deck.pos) head else tail).add(id)
        }
        val added = valid.filter { it !in known }
        if (added.isEmpty() && head.size + tail.size == deck.ids.size) return
        tail.addAll(added)
        tail.shuffle(random)
        deck.ids.clear()
        deck.ids.addAll(head)
        deck.ids.addAll(tail)
        deck.pos = head.size
    }

    /**
     * Take the next [n] IDs from the deck, and skip IDs in [exclude]. When the deck is at its
     * end, shuffle it and start a new cycle.
     */
    fun take(
        deck: Deck,
        n: Int,
        exclude: Set<String>,
        random: Random,
    ): List<String> {
        val out = LinkedHashSet<String>()
        var steps = 0
        val maxSteps = deck.ids.size * 2
        while (out.size < n && steps < maxSteps) {
            if (deck.pos >= deck.ids.size) {
                deck.ids.shuffle(random)
                deck.pos = 0
            }
            val id = deck.ids[deck.pos++]
            if (id !in exclude) out.add(id)
            steps++
        }
        return out.toList()
    }

    /** The IDs of photos taken on [month]/[day] in a year before [year]. Times are UTC wall clocks. */
    fun onThisDay(
        entries: Collection<IndexEntry>,
        year: Int,
        month: Int,
        day: Int,
    ): List<String> {
        val c = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        return entries.filter { e ->
            if (e.timeMs == Slide.NO_DATE) return@filter false
            c.timeInMillis = e.timeMs
            c.get(Calendar.YEAR) < year && c.get(Calendar.MONTH) + 1 == month && c.get(Calendar.DAY_OF_MONTH) == day
        }.map { it.id }
    }
}

/** The offset of the local time zone from UTC, now. */
private fun localTzOffsetMs(): Long = TimeZone.getDefault().getOffset(System.currentTimeMillis()).toLong()
