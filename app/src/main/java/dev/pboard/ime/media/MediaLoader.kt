package dev.pboard.ime.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.util.LruCache
import java.nio.ByteBuffer
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Loads the panels' preview images: fetched through the [MediaSource] (the provider's own URLs, nothing re-hosted),
 * decoded off the main thread with ImageDecoder (animated GIF / WebP become AnimatedImageDrawable, which the render
 * thread animates), kept in a bounded in-memory LRU only (no disk cache). Requests run newest first on a small pool;
 * the grid cancels the ones that scroll out of view. [onLoaded] runs on the main thread.
 */
class MediaLoader(private val source: MediaSource, private val onLoaded: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())

    private class Entry(val drawable: Drawable, val bytes: Int)

    private val cache = object : LruCache<String, Entry>(MAX_CACHE) {
        override fun sizeOf(key: String, value: Entry) = value.bytes
        override fun entryRemoved(evicted: Boolean, key: String, old: Entry, new: Entry?) {
            (old.drawable as? AnimatedImageDrawable)?.stop()
        }
    }
    private val blurCache = LruCache<String, Bitmap>(256)
    private val failed = HashSet<String>()
    private val pending = HashMap<String, Future<*>>()

    // Newest request first: what was just scrolled into view loads before what scrolled past.
    private val pool = ThreadPoolExecutor(3, 3, 5, TimeUnit.SECONDS, object : LinkedBlockingDeque<Runnable>() {
        override fun offer(e: Runnable) = offerFirst(e)
    }).apply { allowCoreThreadTimeOut(true) }

    @Volatile private var closed = false

    /** The decoded image for [url], or null (then [request] it). */
    fun get(url: String): Drawable? = cache.get(url)?.drawable

    fun hasFailed(url: String) = url in failed

    /** The tiny inline placeholder for a `data:` URI, decoded on first use (about 1 kB, a few hundred µs). */
    fun blur(dataUri: String?): Bitmap? {
        if (dataUri == null) return null
        blurCache.get(dataUri)?.let { return it }
        val comma = dataUri.indexOf(',')
        if (comma < 0) return null
        val bmp = runCatching {
            val bytes = Base64.decode(dataUri.substring(comma + 1), Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull() ?: return null
        blurCache.put(dataUri, bmp)
        return bmp
    }

    /** Loads [url] scaled to at most [targetWidth] px wide, unless it is cached, loading or failed. */
    fun request(url: String, targetWidth: Int) {
        if (closed || cache.get(url) != null || url in pending || url in failed) return
        pending[url] = pool.submit {
            val result = runCatching {
                val bytes = source.download(url, MAX_PREVIEW_BYTES)
                if (Thread.currentThread().isInterrupted) return@runCatching null
                decode(bytes, targetWidth)
            }
            main.post {
                pending.remove(url)
                if (closed) return@post
                val d = result.getOrNull()
                if (d != null) {
                    cache.put(url, d)
                    onLoaded()
                } else if (result.isFailure && result.exceptionOrNull() !is InterruptedException) {
                    Log.w(TAG, "preview failed: ${result.exceptionOrNull()?.javaClass?.simpleName}")
                    failed += url
                    onLoaded()
                }
            }
        }
    }

    /** Stops loading [url] (it scrolled out of view). */
    fun cancel(url: String) {
        pending.remove(url)?.cancel(true)
    }

    /** Cancels every request except [keep]. */
    fun cancelAllExcept(keep: Set<String>) {
        val it = pending.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key !in keep) { e.value.cancel(true); it.remove() }
        }
    }

    /** A failed preview may be tried again (retry button). */
    fun forgetFailures() = failed.clear()

    fun close() {
        closed = true
        pending.values.forEach { it.cancel(true) }
        pending.clear()
        pool.shutdownNow()
        cache.evictAll()
    }

    private fun decode(bytes: ByteArray, targetWidth: Int): Entry {
        var w = 0
        var h = 0
        val d = ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { dec, info, _ ->
            w = info.size.width
            h = info.size.height
            if (targetWidth in 1 until w) {
                h = (h * targetWidth / w.toFloat()).toInt().coerceAtLeast(1)
                w = targetWidth
                dec.setTargetSize(w, h)
            }
        }
        if (d is AnimatedImageDrawable) d.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
        // Animated images keep the compressed data plus about two frames.
        val frames = if (d is AnimatedImageDrawable) 2 else 1
        return Entry(d, w * h * 4 * frames + if (d is AnimatedImageDrawable) bytes.size else 0)
    }

    companion object {
        private const val TAG = "PboardMedia"
        private const val MAX_CACHE = 40 * 1024 * 1024
        private const val MAX_PREVIEW_BYTES = 4 * 1024 * 1024
    }
}
