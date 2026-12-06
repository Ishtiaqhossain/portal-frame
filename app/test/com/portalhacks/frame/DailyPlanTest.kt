package com.portalhacks.frame

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone
import kotlin.random.Random

class DailyPlanTest {
    private fun ids(n: Int) = (1..n).map { "id:$it" }

    private fun utc(
        y: Int,
        mo: Int,
        d: Int,
    ): Long =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(y, mo - 1, d)
        }.timeInMillis

    @Test
    fun lookaheadCoversNinetyMinutes() {
        assertEquals(900, DailyPlan.lookaheadCount(6_000L, pairs = false))
        assertEquals(1800, DailyPlan.lookaheadCount(6_000L, pairs = true))
        assertEquals(1, DailyPlan.lookaheadCount(24 * 3_600_000L, pairs = false).coerceAtLeast(1))
    }

    @Test
    fun topUpAddsOnlyWhenUnseenPhotosRunLow() {
        assertEquals(0, DailyPlan.topUp(unseen = 900, delayMs = 6_000L, pairs = false))
        assertEquals(0, DailyPlan.topUp(unseen = 2000, delayMs = 6_000L, pairs = false))
        assertEquals(400, DailyPlan.topUp(unseen = 500, delayMs = 6_000L, pairs = false))
    }

    @Test
    fun deckGivesEachPhotoOnceBeforeAnyRepeat() {
        val deck = DailyPlan.Deck(ArrayList(), 0)
        DailyPlan.reconcile(deck, ids(100).toSet(), Random(1))

        val taken = (1..10).flatMap { DailyPlan.take(deck, 10, emptySet(), Random(2)) }

        assertEquals(100, taken.size)
        assertEquals(ids(100).toSet(), taken.toSet())
    }

    @Test
    fun deckStartsANewCycleAfterTheLastPhoto() {
        val deck = DailyPlan.Deck(ArrayList(), 0)
        DailyPlan.reconcile(deck, ids(5).toSet(), Random(1))
        DailyPlan.take(deck, 5, emptySet(), Random(2))

        val next = DailyPlan.take(deck, 3, emptySet(), Random(3))

        assertEquals(3, next.size)
        assertEquals(3, deck.pos)
    }

    @Test
    fun takeSkipsExcludedIdsAndNeverRepeatsInOneCall() {
        val deck = DailyPlan.Deck(ArrayList(ids(10)), 0)

        val taken = DailyPlan.take(deck, 20, setOf("id:1", "id:2"), Random(1))

        assertEquals(8, taken.size)
        assertEquals(taken.size, taken.toSet().size)
        assertTrue("id:1" !in taken && "id:2" !in taken)
    }

    @Test
    fun reconcileKeepsUsedPartAndAddsNewPhotosToTheUnusedPart() {
        val deck = DailyPlan.Deck(ArrayList(listOf("a", "b", "c", "d", "e")), 2)

        DailyPlan.reconcile(deck, setOf("a", "c", "d", "e", "new"), Random(1))

        assertEquals(listOf("a"), deck.ids.take(deck.pos))
        assertEquals(setOf("c", "d", "e", "new"), deck.ids.drop(deck.pos).toSet())
    }

    @Test
    fun onThisDayPicksSameMonthAndDayFromEarlierYearsOnly() {
        val entries =
            listOf(
                IndexEntry("2023", utc(2023, 12, 6), "/a"),
                IndexEntry("2019", utc(2019, 12, 6), "/b"),
                IndexEntry("today", utc(2026, 12, 6), "/c"),
                IndexEntry("other", utc(2023, 12, 7), "/d"),
                IndexEntry("nodate", Slide.NO_DATE, "/e"),
            )

        assertEquals(listOf("2023", "2019"), DailyPlan.onThisDay(entries, 2026, 12, 6))
    }

    @Test
    fun playListLeavesOutSeenDropboxPhotosAndFallsBackWhenAllAreSeen() {
        val a = Slide("dropbox:id:a", null)
        val b = Slide("dropbox:id:b", null)
        val upload = Slide("/data/uploads/x.jpg", null)

        assertEquals(listOf(b, upload), DropboxSeen.unseen(listOf(a, b, upload), setOf("dropbox:id:a")))
        assertEquals(
            listOf(a, b, upload),
            DropboxSeen.unseen(listOf(a, b, upload), setOf("dropbox:id:a", "dropbox:id:b")),
        )
    }
}
