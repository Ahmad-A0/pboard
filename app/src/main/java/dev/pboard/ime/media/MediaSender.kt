package dev.pboard.ime.media

import android.content.Context
import java.io.File

/**
 * Sending a GIF / sticker from search: the chosen file is downloaded from the provider into a temporary app-private
 * file (cache/media, exposed only through the FileProvider with a per-commit read grant) and committed with the media
 * URL as the link. Only the last few sent files are kept (an app may read an attachment only when its message goes).
 */
object MediaSender {
    private const val DIR = "media"
    private const val MAX_SEND_BYTES = 8 * 1024 * 1024
    private const val KEEP = 8

    class Prepared(val file: File, val mime: String, val rendition: Rendition)

    /** Blocking (background thread): picks the file for [mimes], downloads it, returns null if nothing fits. */
    fun prepare(context: Context, source: MediaSource, item: MediaItem, mimes: List<String>): Prepared? {
        val (r, mime) = item.sendRendition(mimes) ?: return null
        val bytes = source.download(r.url, MAX_SEND_BYTES)
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP - 1)?.forEach { it.delete() }
        val ext = mime.substringAfter('/').let { if (it == "jpeg") "jpg" else it }
        val safe = item.slug.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(60).ifEmpty { "media" }
        val f = File(dir, "$safe.$ext")
        f.writeBytes(bytes)
        return Prepared(f, mime, r)
    }

    /** Removes the temporary file (e.g. when the keyboard goes away). */
    fun clear(context: Context) {
        File(context.cacheDir, DIR).listFiles()?.forEach { it.delete() }
    }
}
