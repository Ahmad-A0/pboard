package dev.pboard.net

import android.content.Context
import dev.pboard.ime.media.MediaRecents
import dev.pboard.ime.media.MediaSource

/** GIF / sticker search facade, offline build: no search. Same API as src/online. */
object MediaSearch {
    val available: Boolean get() = false

    fun source(@Suppress("UNUSED_PARAMETER") context: Context): MediaSource? = null

    fun resetHistory(context: Context) = MediaRecents.clear(context)
}
