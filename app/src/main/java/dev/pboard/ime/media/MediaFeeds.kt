package dev.pboard.ime.media

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ExecutorService

/**
 * Fetches pages for [MediaFeed]s on [executor] and reports back on the main thread. A feed is trending
 * (query null) or a search (a category is a search for its query).
 */
class MediaFeeds(private val source: MediaSource, private val executor: ExecutorService, private val kind: MediaKind) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile var closed = false

    val perPage = if (kind == MediaKind.GIF) 24 else 32

    /** Loads [feed]'s next page if it can; [done] runs on the main thread after the feed changed. */
    fun more(feed: MediaFeed, done: () -> Unit) {
        if (!feed.begin()) return
        val gen = feed.generation
        val page = feed.nextPage
        val q = feed.query
        done()
        executor.execute {
            val r = runCatching {
                if (q == null) source.trending(kind, page, perPage) else source.search(kind, q, page, perPage)
            }
            main.post {
                if (closed) return@post
                r.onSuccess { feed.loaded(it, gen) }
                    .onFailure { feed.failed(it is MediaSource.Offline || !source.online(), gen) }
                done()
            }
        }
    }

    fun categories(done: (List<MediaCategory>) -> Unit) {
        executor.execute {
            val r = runCatching { source.categories(kind) }.getOrDefault(emptyList())
            main.post { if (!closed) done(r) }
        }
    }
}
