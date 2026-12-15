package com.portalhacks.frame

import com.portalhacks.frame.AlbumRetryTracker.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlbumRetryTrackerTest {
    @Test
    fun multipleSimultaneousFailuresDoubleOnlyOncePerCycle() {
        val tracker = AlbumRetryTracker(initialDelayMs = 15_000L, maxDelayMs = 300_000L)

        assertEquals(15_000L, tracker.record("https://photos.app.goo.gl/a", Outcome.NETWORK_ERROR))
        assertNull(tracker.record("https://photos.app.goo.gl/b", Outcome.NETWORK_ERROR))
        assertNull(tracker.record("https://photos.app.goo.gl/c", Outcome.NETWORK_ERROR))
        assertNull(tracker.record("https://photos.app.goo.gl/d", Outcome.NETWORK_ERROR))

        val active = listOf("a", "b", "c", "d").map { "https://photos.app.goo.gl/$it" }
        assertEquals(active, tracker.onTimerFired(active))
        // Next cycle doubles once to 30s, not 120s.
        assertEquals(30_000L, tracker.record("https://photos.app.goo.gl/a", Outcome.NETWORK_ERROR))
    }

    @Test
    fun healthyAlbumDoesNotResetFailingAlbumBackoffOrGetRetried() {
        val tracker = AlbumRetryTracker(initialDelayMs = 15_000L, maxDelayMs = 60_000L)
        val ok = "https://photos.app.goo.gl/ok"
        val bad = "https://photos.app.goo.gl/bad"

        assertEquals(15_000L, tracker.record(bad, Outcome.NETWORK_ERROR))
        assertNull(tracker.record(ok, Outcome.OK))

        assertEquals(listOf(bad), tracker.onTimerFired(listOf(ok, bad)))
        assertEquals(30_000L, tracker.record(bad, Outcome.NETWORK_ERROR))
        assertEquals(listOf(bad), tracker.onTimerFired(listOf(ok, bad)))
        assertEquals(60_000L, tracker.record(bad, Outcome.NETWORK_ERROR))
        // Caps at maxDelayMs.
        assertEquals(listOf(bad), tracker.onTimerFired(listOf(ok, bad)))
        assertEquals(60_000L, tracker.record(bad, Outcome.NETWORK_ERROR))
        // Once the failing album recovers, backoff resets.
        assertNull(tracker.record(bad, Outcome.OK))
        assertEquals(emptyList<String>(), tracker.onTimerFired(listOf(ok, bad)))
        assertEquals(15_000L, tracker.record(bad, Outcome.NETWORK_ERROR))
    }

    @Test
    fun permanentErrorDropsUrlFromRetryList() {
        val tracker = AlbumRetryTracker(initialDelayMs = 15_000L, maxDelayMs = 60_000L)
        val url = "https://photos.app.goo.gl/deleted"

        assertEquals(15_000L, tracker.record(url, Outcome.NETWORK_ERROR))
        assertNull(tracker.record(url, Outcome.PERMANENT_ERROR))

        assertEquals(emptyList<String>(), tracker.onTimerFired(listOf(url)))
    }

    @Test
    fun refreshFailureWhileRetryArmedDoesNotDoubleOrResetBackoff() {
        val tracker = AlbumRetryTracker(initialDelayMs = 15_000L, maxDelayMs = 60_000L)
        val first = "https://photos.app.goo.gl/first"
        val second = "https://photos.app.goo.gl/second"

        assertEquals(15_000L, tracker.record(first, Outcome.NETWORK_ERROR))
        // A periodic refresh failure while the timer is already armed queues the album without re-arming.
        assertNull(tracker.record(second, Outcome.NETWORK_ERROR))
        assertEquals(listOf(first, second), tracker.onTimerFired(listOf(first, second)))
        assertEquals(30_000L, tracker.record(first, Outcome.NETWORK_ERROR))
    }
}
