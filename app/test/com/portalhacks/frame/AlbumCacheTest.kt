package com.portalhacks.frame

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumCacheTest {
    @Test
    fun serializeAndDeserializePreservesVideoUrlAndLegacyV4Entries() {
        val url = "https://photos.app.goo.gl/TestAlbum"
        val slides =
            listOf(
                Slide("https://lh3.googleusercontent.com/p1=w1280", null, 1700000000000L, false, null),
                Slide(
                    "https://lh3.googleusercontent.com/v1=w1280",
                    null,
                    1700000001000L,
                    true,
                    "https://lh3.googleusercontent.com/v1=m22",
                ),
            )

        val blob = AlbumCache.serialize(url, slides, "Family")
        assertNotNull(blob)

        val restored = AlbumCache.deserialize(blob!!, url)
        assertNotNull(restored)
        assertEquals(2, restored!!.size)
        assertFalse(restored[0].isVideo)
        assertNull(restored[0].videoUrl)
        assertTrue(restored[1].isVideo)
        assertEquals("https://lh3.googleusercontent.com/v1=m22", restored[1].videoUrl)
        assertEquals("https://lh3.googleusercontent.com/v1=w1280", restored[1].id)

        // Hash-collision guard rejects mismatched URL.
        assertNull(AlbumCache.deserialize(blob, "https://photos.app.goo.gl/Other"))

        // Legacy v4 blob without "vu" field still deserializes cleanly.
        val legacy = """{"url":"$url","title":"Old","photos":[{"u":"https://lh3/a=w1280","c":"","t":1,"pt":false}]}"""
        val fromLegacy = AlbumCache.deserialize(legacy, url)
        assertNotNull(fromLegacy)
        assertEquals(1, fromLegacy!!.size)
        assertNull(fromLegacy[0].videoUrl)
    }

    @Test
    fun firstPreviewIdPrefersStillPhotoAndFallsBackToVideoPoster() {
        val videoFirst =
            listOf(
                Slide("https://lh3/v1=w1280", null, Slide.NO_DATE, false, "https://lh3/v1=m22"),
                Slide("https://lh3/p1=w1280", null, Slide.NO_DATE, false, null),
            )
        assertEquals("https://lh3/p1=w1280", AlbumCache.firstPreviewId(videoFirst))

        val videoOnly =
            listOf(
                Slide("https://lh3/v1=w1280", null, Slide.NO_DATE, false, "https://lh3/v1=m22"),
            )
        assertEquals("https://lh3/v1=w1280", AlbumCache.firstPreviewId(videoOnly))
        assertNull(AlbumCache.firstPreviewId(emptyList()))
    }
}
