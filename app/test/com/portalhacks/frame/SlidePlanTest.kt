package com.portalhacks.frame

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SlidePlanTest {
    private fun photo(
        name: String,
        portrait: Boolean,
    ) = Slide(name, null, Slide.NO_DATE, portrait)

    private fun video(
        name: String,
        portrait: Boolean,
    ) = Slide(name, null, Slide.NO_DATE, portrait, "$name=m22")

    @Test
    fun pairsPortraitsInLandscapeWithoutMutatingInput() {
        val input =
            listOf(
                photo("p1", portrait = true),
                photo("l1", portrait = false),
                photo("p2", portrait = true),
                photo("l2", portrait = false),
                photo("p3", portrait = true),
            )
        val snapshot = input.map { it.id }

        val slots = SlidePlan.build(input, pairs = true, screenPortrait = false)

        // Input order is untouched.
        assertEquals(snapshot, input.map { it.id })
        // p1 pairs with p2, l1 solo, l2 solo, p3 solo (odd portrait left over).
        assertEquals(
            listOf(
                DisplaySlot(0, 2),
                DisplaySlot(1),
                DisplaySlot(3),
                DisplaySlot(4),
            ),
            slots,
        )
    }

    @Test
    fun pairsLandscapesInPortraitAndKeepsVideosSolo() {
        val input =
            listOf(
                photo("l1", portrait = false),
                video("v1", portrait = false),
                photo("l2", portrait = false),
                photo("p1", portrait = true),
            )

        val slots = SlidePlan.build(input, pairs = true, screenPortrait = true)

        assertEquals(
            listOf(
                DisplaySlot(0, 2),
                DisplaySlot(1),
                DisplaySlot(3),
            ),
            slots,
        )
        assertTrue(slots[0].isPair)
        assertFalse(slots[1].isPair)
    }

    @Test
    fun findSlotForItemTracksPrimaryAndSecondaryAcrossOrientationFlip() {
        val input =
            listOf(
                photo("p1", portrait = true),
                photo("l1", portrait = false),
                photo("p2", portrait = true),
                photo("l2", portrait = false),
            )
        val landSlots = SlidePlan.build(input, pairs = true, screenPortrait = false)
        val portSlots = SlidePlan.build(input, pairs = true, screenPortrait = true)

        // In landscape, p2 (index 2) is secondary in slot 0.
        assertEquals(0, SlidePlan.findSlotForItem(landSlots, 2))
        // Rotating to portrait, l2 (index 3) pairs with l1 (index 1) in slot 1.
        assertEquals(1, SlidePlan.findSlotForItem(portSlots, 3))
    }

    @Test
    fun disabledPairingReturnsOneSlotPerItem() {
        val input = listOf(photo("p1", true), photo("p2", true))
        val slots = SlidePlan.build(input, pairs = false, screenPortrait = false)
        assertEquals(listOf(DisplaySlot(0), DisplaySlot(1)), slots)
    }

    @Test
    fun lookaheadPreventsPullingDistantPhotosOutOfOrder() {
        val input =
            listOf(
                photo("p1", portrait = true),
                photo("l1", portrait = false),
                photo("l2", portrait = false),
                photo("l3", portrait = false),
                photo("p2", portrait = true),
            )
        // With lookahead=2, p2 is at index 4 (distance 4 > 2) so p1 stays solo instead of jumping p2 ahead.
        val bounded = SlidePlan.build(input, pairs = true, screenPortrait = false, lookahead = 2)
        assertEquals(
            listOf(DisplaySlot(0), DisplaySlot(1), DisplaySlot(2), DisplaySlot(3), DisplaySlot(4)),
            bounded,
        )
        // With default lookahead=8, p1 pairs cleanly with nearby p2.
        val paired = SlidePlan.build(input, pairs = true, screenPortrait = false)
        assertEquals(DisplaySlot(0, 4), paired[0])
    }

    @Test
    fun pivotPreservesUnseenUpcomingItemsOnMidPlaybackRotation() {
        val input =
            listOf(
                photo("l1", portrait = false),
                video("v1", portrait = false),
                photo("l2", portrait = false),
                photo("p1", portrait = true),
            )
        // Rotating from landscape to portrait while playing v1 (index 1) must not pull unseen l2
        // backwards into a pair with already-shown l1.
        val rotated = SlidePlan.build(input, pairs = true, screenPortrait = true, pivot = 1)
        assertEquals(
            listOf(DisplaySlot(0), DisplaySlot(1), DisplaySlot(2), DisplaySlot(3)),
            rotated,
        )
        val videoSlot = SlidePlan.findSlotForItem(rotated, 1)
        assertEquals(1, videoSlot)
        assertEquals(DisplaySlot(2), rotated[videoSlot + 1])
    }
}
