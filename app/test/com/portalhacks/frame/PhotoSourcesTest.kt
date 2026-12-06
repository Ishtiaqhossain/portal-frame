package com.portalhacks.frame

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoSourcesTest {
    @Test
    fun publicLinksAreAccepted() {
        assertTrue(PhotoSources.isPublicLink("https://photos.app.goo.gl/abc123"))
        assertTrue(PhotoSources.isPublicLink("https://www.icloud.com/sharedalbum/#B0abc"))
    }

    @Test
    fun dropboxFoldersAreNotPublicLinks() {
        // A broadcast or a QR code must not add a folder of the user's private Dropbox.
        assertTrue(PhotoSources.matches("dropbox:/"))
        assertFalse(PhotoSources.isPublicLink("dropbox:/"))
        assertFalse(PhotoSources.isPublicLink("dropbox:/Private/Scans"))
        assertFalse(ConfigReceiver.isAlbumUrl("dropbox:/Camera Uploads"))
    }

    @Test
    fun otherLinksAreRejected() {
        assertFalse(PhotoSources.isPublicLink(null))
        assertFalse(PhotoSources.isPublicLink(""))
        assertFalse(PhotoSources.isPublicLink("http://photos.app.goo.gl/abc123"))
        assertFalse(PhotoSources.isPublicLink("https://example.com/"))
    }
}
