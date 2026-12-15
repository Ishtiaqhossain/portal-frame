package com.portalhacks.frame

/**
 * Tracks albums that failed with a transient network error and computes a single capped
 * exponential backoff per retry cycle (rather than doubling once per failing album or letting
 * a healthy album reset a failing album's delay).
 */
internal class AlbumRetryTracker(
    private val initialDelayMs: Long = INITIAL_RETRY_MS,
    private val maxDelayMs: Long = MAX_RETRY_MS,
) {
    enum class Outcome {
        OK,
        NETWORK_ERROR,
        PERMANENT_ERROR,
    }

    private val failed = LinkedHashSet<String>()
    private var scheduled = false
    private var nextDelayMs = initialDelayMs

    /** Clear pending retry state (e.g. when starting a fresh foreground session). */
    fun reset() {
        failed.clear()
        scheduled = false
        nextDelayMs = initialDelayMs
    }

    /** Mark any queued timer as cancelled (e.g. in `onPause`) without forgetting failed URLs. */
    fun onTimerCancelled() {
        scheduled = false
    }

    /**
     * Record the outcome of fetching [url]. Returns the retry delay to schedule when a
     * transient network error occurs and no timer is currently armed, or `null` otherwise.
     */
    fun record(
        url: String,
        outcome: Outcome,
    ): Long? {
        if (outcome != Outcome.NETWORK_ERROR) {
            failed.remove(url)
            if (failed.isEmpty()) {
                nextDelayMs = initialDelayMs
            }
            return null
        }
        failed.add(url)
        if (scheduled) {
            return null
        }
        scheduled = true
        val delay = nextDelayMs
        nextDelayMs = (nextDelayMs * 2).coerceAtMost(maxDelayMs)
        return delay
    }

    /** Called when the retry timer fires: returns only the still-enabled failed album URLs. */
    fun onTimerFired(activeUrls: List<String>): List<String> {
        scheduled = false
        val active = activeUrls.toSet()
        failed.retainAll(active)
        return failed.toList()
    }

    companion object {
        const val INITIAL_RETRY_MS = 15 * 1000L
        const val MAX_RETRY_MS = 5 * 60 * 1000L
    }
}
