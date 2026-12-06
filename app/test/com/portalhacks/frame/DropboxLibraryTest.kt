package com.portalhacks.frame

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

class DropboxLibraryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val delayMs = 6_000L // 90 minutes = 900 photos

    private fun library(photos: Int): DropboxLibrary {
        val dir = tmp.newFolder("album")
        dir.resolve("index.tsv").writeText(
            (1..photos).joinToString("") { "id:$it\t${Slide.NO_DATE}\t/P/$it.jpg\n" },
        )
        return DropboxLibrary(dir)
    }

    @Test
    fun seenSlideIdsCountAsSeenAndStartATopUp() {
        val lib = library(5000)
        val first = lib.today("2026-12-06", Triple(2026, 12, 6), emptySet(), 0, delayMs, false, Random(1))
        assertEquals(900, first.ids.size)

        // DropboxSeen stores slide IDs ("dropbox:id:…"), not Dropbox IDs ("id:…").
        val seen = first.ids.take(600).mapTo(HashSet()) { DropboxSource.SCHEME + it }
        val later = lib.today("2026-12-06", Triple(2026, 12, 6), seen, 0, delayMs, false, Random(2))

        assertEquals(900 + 600, later.ids.size)
        assertEquals(900, later.ids.count { DropboxSource.SCHEME + it !in seen })
        assertTrue(later.ids.containsAll(first.ids))
    }

    @Test
    fun aNewDayStartsWithASetAsLargeAsYesterdaysCount() {
        val lib = library(5000)
        lib.today("2026-12-06", Triple(2026, 12, 6), emptySet(), 0, delayMs, false, Random(1))

        val next = lib.today("2026-12-07", Triple(2026, 12, 7), emptySet(), 2000, delayMs, false, Random(2))

        assertTrue(next.newDay)
        assertEquals(2000, next.ids.size)
    }
}
