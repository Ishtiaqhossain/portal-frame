package com.portalhacks.frame

/**
 * A single screen in the slideshow: either one full-screen item ([secondary] == -1)
 * or two paired opposite-orientation photos ([primary] and [secondary]).
 */
internal data class DisplaySlot(
    val primary: Int,
    val secondary: Int = -1,
) {
    val isPair: Boolean get() = secondary >= 0
}

/**
 * Pure, non-mutating display-slot planner. Computes stable forward/backward navigation slots
 * for [slides] given the current [pairs] toggle and [screenPortrait] orientation without ever
 * reordering the underlying list.
 */
internal object SlidePlan {
    /** Maximum distance ahead to search for a same-orientation partner so chronological order stays local. */
    internal const val DEFAULT_LOOKAHEAD = 8

    /**
     * Group [slides] into display slots. Videos and photos matching [screenPortrait] always play
     * solo; opposite-orientation still photos pair with the nearest unused matching photo within
     * [lookahead] positions so pairing stays reliable without mutating [slides] or pulling distant
     * photos far out of chronological order.
     *
     * When [pivot] > 0 (e.g. rebuilding after a mid-slideshow rotation), items before [pivot] only
     * pair with other already-visited items before [pivot] so an unseen upcoming photo is never
     * pulled behind the current playback position.
     */
    fun build(
        slides: List<Slide>,
        pairs: Boolean,
        screenPortrait: Boolean,
        lookahead: Int = DEFAULT_LOOKAHEAD,
        pivot: Int = 0,
    ): List<DisplaySlot> {
        if (slides.isEmpty()) {
            return emptyList()
        }
        if (!pairs || slides.size < 2) {
            return List(slides.size) { DisplaySlot(it) }
        }
        val boundary = pivot.coerceIn(0, slides.size)
        val used = BooleanArray(slides.size)
        val out = ArrayList<DisplaySlot>(slides.size)
        for (i in slides.indices) {
            if (used[i]) {
                continue
            }
            used[i] = true
            val canPair = isPairable(slides[i], screenPortrait)
            val limit = if (i < boundary) boundary else slides.size
            val partner = if (canPair) findPartner(slides, used, i + 1, limit, lookahead, screenPortrait) else -1
            if (partner >= 0) {
                used[partner] = true
                out.add(DisplaySlot(i, partner))
            } else {
                out.add(DisplaySlot(i))
            }
        }
        return out
    }

    /** Index of the slot containing [itemIndex], or 0 if not found. */
    fun findSlotForItem(
        slots: List<DisplaySlot>,
        itemIndex: Int,
    ): Int {
        val found = slots.indexOfFirst { it.primary == itemIndex || it.secondary == itemIndex }
        return if (found >= 0) found else 0
    }

    private fun isPairable(
        slide: Slide,
        screenPortrait: Boolean,
    ): Boolean = !slide.isVideo && slide.portrait != screenPortrait

    private fun findPartner(
        slides: List<Slide>,
        used: BooleanArray,
        from: Int,
        limit: Int,
        lookahead: Int,
        screenPortrait: Boolean,
    ): Int {
        val end = minOf(limit, from + lookahead)
        for (j in from until end) {
            if (!used[j] && isPairable(slides[j], screenPortrait)) {
                return j
            }
        }
        return -1
    }
}
