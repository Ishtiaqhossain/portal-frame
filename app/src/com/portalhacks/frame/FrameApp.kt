package com.portalhacks.frame

import android.app.Application
import android.content.Context

/**
 * Keeps the application [Context] for code that has no Context of its own, for example
 * [PhotoProvider.fetch] in [DropboxSource], which must read the stored Dropbox token.
 */
class FrameApp : Application() {
    override fun onCreate() {
        super.onCreate()
        appContext = applicationContext
    }

    companion object {
        lateinit var appContext: Context
            private set
    }
}
