package com.portalhacks.frame

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GooglePhotosSourceTest {
    @Test
    fun parseDistinguishesPhotosMotionPhotosAndVideos() {
        val html =
            buildString {
                // Normal landscape photo
                append(
                    """["AF1QipPhoto1",["https://lh3.googleusercontent.com/pw/PHOTO_A",4032,3024],""" +
                        """1779409450000,"id1",-18000000,1779474813197,null,null,2,{"15":123157}],""",
                )
                // Motion Photo (146008172) must stay a still photo, NOT a video
                append(
                    """["AF1QipMotion1",["https://lh3.googleusercontent.com/pw/MOTION_B",2688,4032],""" +
                        """1779146372619,"id2",-18000000,1781730283418,null,null,2,""" +
                        """{"146008172":[null,2946]}],""",
                )
                // True video marked with 76647426 extension
                append(
                    """["AF1QipVideo1",["https://lh3.googleusercontent.com/pw/VIDEO_C",1080,1920],""" +
                        """1793568683000,"id3",-21600000,1796562756843,null,null,2,""" +
                        """{"76647426":[73185,null,1080,1920]}],""",
                )
                // True video marked with video-downloads URL
                append(
                    """["AF1QipVideo2",["https://lh3.googleusercontent.com/pw/VIDEO_D",1920,1080],""" +
                        """1793569000000,"id4",-21600000,1796562756843,""" +
                        """"https://video-downloads.googleusercontent.com/abc"]""",
                )
            }

        val slides = GooglePhotosSource.parse(html)
        assertEquals(4, slides.size)

        assertEquals("https://lh3.googleusercontent.com/pw/PHOTO_A=w1280", slides[0].id)
        assertFalse(slides[0].portrait)
        assertFalse(slides[0].isVideo)
        assertNull(slides[0].videoUrl)

        assertEquals("https://lh3.googleusercontent.com/pw/MOTION_B=w1280", slides[1].id)
        assertTrue(slides[1].portrait)
        assertFalse(slides[1].isVideo)
        assertNull(slides[1].videoUrl)

        assertEquals("https://lh3.googleusercontent.com/pw/VIDEO_C=w1280", slides[2].id)
        assertTrue(slides[2].portrait)
        assertTrue(slides[2].isVideo)
        assertEquals("https://lh3.googleusercontent.com/pw/VIDEO_C=m22", slides[2].videoUrl)

        assertEquals("https://lh3.googleusercontent.com/pw/VIDEO_D=w1280", slides[3].id)
        assertFalse(slides[3].portrait)
        assertTrue(slides[3].isVideo)
        assertEquals("https://lh3.googleusercontent.com/pw/VIDEO_D=m22", slides[3].videoUrl)
    }

    @Test
    fun videoCandidatesFallBackFrom720pTo360p() {
        val base = "https://lh3.googleusercontent.com/pw/VID"
        assertEquals(
            listOf("$base=m22", "$base=m18"),
            VideoStreamResolver.candidates("$base=m22"),
        )
        assertEquals(
            listOf("$base=m18"),
            VideoStreamResolver.candidates("$base=m18"),
        )
    }

    @Test
    fun allowedVideoUrlEnforcesHttpsAndGoogleHosts() {
        assertTrue(
            VideoStreamResolver.isAllowedUrl("https://lh3.googleusercontent.com/pw/ABC=m22"),
        )
        assertTrue(
            VideoStreamResolver.isAllowedUrl("https://rr4---sn-abc.googlevideo.com/videoplayback?id=1"),
        )
        assertFalse(VideoStreamResolver.isAllowedUrl("http://lh3.googleusercontent.com/pw/ABC=m22"))
        assertFalse(VideoStreamResolver.isAllowedUrl("https://evil.example.com/video.mp4"))
        assertFalse(VideoStreamResolver.isAllowedUrl("https://googleusercontent.com.evil.com/x"))
        assertFalse(VideoStreamResolver.isAllowedUrl(null))
    }
}
