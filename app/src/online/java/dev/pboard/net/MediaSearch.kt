package dev.pboard.net

import android.content.Context
import dev.pboard.BuildConfig
import dev.pboard.ime.media.MediaRecents
import dev.pboard.ime.media.MediaSource

/** GIF / sticker search facade (online build: KLIPY). Same API in src/offline, where nothing is available. */
object MediaSearch {
    /** This build can search GIFs and stickers (it has a KLIPY app key). */
    val available: Boolean get() = BuildConfig.KLIPY_KEY.isNotEmpty()

    fun source(context: Context): MediaSource? = if (available) KlipyClient.get(context) else null

    /** Clears recently sent GIFs / stickers and starts a new random KLIPY customer id. */
    fun resetHistory(context: Context) {
        MediaRecents.clear(context)
        KlipyClient.reset(context)
    }
}
