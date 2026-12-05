package dev.pboard.net

import android.content.Context
import dev.pboard.packs.PackDownloader

/**
 * Offline build (src/offline): no pack downloads. Packs come as pack apps installed by hand or (translation) imported
 * pack files, exactly as before the online build existed. Same API as src/online.
 */
object PackDownloads {
    /** This build can download packs. */
    const val AVAILABLE = false

    fun get(ctx: Context): PackDownloader? = null
}
