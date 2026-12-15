package com.portalhacks.frame

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageLoaderLogicTest {
    @Test
    fun cacheFillKeyDistinguishesOrientationAndZoomMode() {
        val land = imageCacheFillKey("https://img/1", 1280, 800, false)
        val port = imageCacheFillKey("https://img/1", 800, 1280, false)
        val landZoom = imageCacheFillKey("https://img/1", 1280, 800, true)

        assertNotEquals(land, port)
        assertNotEquals(land, landZoom)
    }

    @Test
    fun shouldCropPairSlotFillsStandardPhotosAndProtectsWideOrTallShots() {
        // 3:4 portrait in 1280x800 landscape half-slot (638x800, aspect ~0.80): ratio ~1.06 -> crop
        assertTrue(ImageLoader.shouldCropPairSlot(3000, 4000, 638, 800))
        // 3:4 portrait in 1920x1080 landscape half-slot (957x1080, aspect ~0.89): ratio ~1.18 -> crop
        assertTrue(ImageLoader.shouldCropPairSlot(3000, 4000, 957, 1080))
        // 4:3 landscape in 800x1280 portrait half-slot (800x638, aspect ~1.25): ratio ~1.06 -> crop
        assertTrue(ImageLoader.shouldCropPairSlot(4000, 3000, 800, 638))

        // 16:9 landscape in 800x638 portrait half-slot: ratio ~1.42 -> fit over blur (don't chop sides)
        assertFalse(ImageLoader.shouldCropPairSlot(1920, 1080, 800, 638))
        // 9:16 tall phone screenshot in 638x800 landscape half-slot: ratio ~1.42 -> fit over blur
        assertFalse(ImageLoader.shouldCropPairSlot(1080, 1920, 638, 800))
    }
}
