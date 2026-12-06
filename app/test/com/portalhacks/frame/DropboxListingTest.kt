package com.portalhacks.frame

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class DropboxListingTest {
    private fun utc(
        y: Int,
        mo: Int,
        d: Int,
        h: Int = 0,
        mi: Int = 0,
        s: Int = 0,
    ): Long =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(y, mo - 1, d, h, mi, s)
        }.timeInMillis

    @Test
    fun pkceChallengeMatchesRfc7636Example() {
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            Pkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
    }

    @Test
    fun fileDateReadsCommonCameraNames() {
        assertEquals(utc(2024, 7, 12, 14, 33, 21), DropboxListing.fileDate("2024-07-12 14.33.21.jpg"))
        assertEquals(utc(2024, 7, 12, 14, 33, 21), DropboxListing.fileDate("IMG_20240712_143321.jpg"))
        assertEquals(utc(2024, 7, 12, 14, 33, 21), DropboxListing.fileDate("PXL_20240712_143321123.jpg"))
        assertNull(DropboxListing.fileDate("IMG_1234.jpg"))
        assertNull(DropboxListing.fileDate("2024-13-45 99.99.99.jpg"))
    }

    @Test
    fun folderDateReadsYearMonthAndDay() {
        assertEquals(utc(2024, 7, 12), DropboxListing.folderDate("2024-07-12"))
        assertEquals(utc(2024, 7, 1), DropboxListing.folderDate("2024-07 Lisbon"))
        assertEquals(utc(2023, 1, 1), DropboxListing.folderDate("2023"))
        assertNull(DropboxListing.folderDate("Family"))
        assertNull(DropboxListing.folderDate("123456"))
        assertNull(DropboxListing.folderDate("2024-02-31"))
    }

    @Test
    fun timeOfPrefersFileNameThenNearestFolderThenClientModified() {
        val tz = 3_600_000L
        assertEquals(
            utc(2024, 7, 12, 14, 33, 21),
            DropboxListing.timeOf("/Photos/2023/2024-07-12 14.33.21.jpg", "2020-01-01T00:00:00Z", tz),
        )
        assertEquals(
            utc(2024, 7, 1),
            DropboxListing.timeOf("/Photos/2024/2024-07 Lisbon/IMG_1234.jpg", "2020-01-01T00:00:00Z", tz),
        )
        assertEquals(
            utc(2020, 1, 1, 1),
            DropboxListing.timeOf("/Photos/Family/IMG_1234.jpg", "2020-01-01T00:00:00Z", tz),
        )
        assertEquals(Slide.NO_DATE, DropboxListing.timeOf("/IMG_1234.jpg", "", tz))
    }

    @Test
    fun slidesKeepsOnlyImageFilesNewestFirst() {
        fun file(
            id: String,
            path: String,
        ) = JSONObject()
            .put(".tag", "file").put("id", id).put("name", path.substringAfterLast('/'))
            .put("path_display", path).put("client_modified", "2020-01-01T00:00:00Z")
        val entries =
            JSONArray()
                .put(JSONObject().put(".tag", "folder").put("name", "2024-07").put("path_display", "/P/2024-07"))
                .put(file("id:old", "/P/2023-05/a.jpg"))
                .put(file("id:new", "/P/2024-07/b.HEIC"))
                .put(file("id:video", "/P/2024-07/c.mp4"))
                .put(file("id:doc", "/P/2024-07/notes.txt"))

        val slides = DropboxListing.slides(entries, 0L)

        assertEquals(listOf("dropbox:id:new", "dropbox:id:old"), slides.map { it.id })
        assertEquals(utc(2024, 7, 1), slides[0].timeMs)
    }

    @Test
    fun albumUrlAndPathRoundTrip() {
        assertEquals("", DropboxSource.pathOf("dropbox:/"))
        assertEquals("/Photos/Family", DropboxSource.pathOf("dropbox:/Photos/Family"))
        assertEquals("dropbox:/", DropboxSource.albumUrl(""))
        assertEquals("dropbox:/Photos", DropboxSource.albumUrl("/Photos"))
        assertEquals(true, DropboxSource.matches("dropbox:/Photos"))
        assertEquals(false, DropboxSource.matches("dropbox:id:abc"))
    }

    @Test
    fun headerSafeEscapesNonAscii() {
        assertEquals("""{"path":"/Fotos/S\u00e3o Paulo"}""", DropboxApi.headerSafe("""{"path":"/Fotos/São Paulo"}"""))
    }
}
