package dev.pboard.ime.media

import java.io.IOException

/**
 * GIF / sticker search as the panels see it. Implemented only in the online build (src/online, KLIPY); the offline
 * build has none (dev.pboard.net.MediaSearch returns null). All calls block and run on background threads; network
 * failures throw [IOException] ([Offline] when there is no connection at all).
 */
interface MediaSource {
    class Offline : IOException("offline")

    /** [page] is 1-based. */
    fun trending(kind: MediaKind, page: Int, perPage: Int): MediaPage
    fun search(kind: MediaKind, query: String, page: Int, perPage: Int): MediaPage
    fun categories(kind: MediaKind): List<MediaCategory>
    fun autocomplete(query: String, limit: Int): List<String>

    /** The bytes of a media URL from the provider (previews and the file to send); at most [maxBytes]. */
    fun download(url: String, maxBytes: Int): ByteArray

    /** Tells the provider an item was sent (its share trigger, which ranks results); best effort. */
    fun shared(item: MediaItem, query: String?)

    /** A connection is available right now. */
    fun online(): Boolean
}

/** Where each item sits in a masonry grid of [columns] columns: the next item goes to the shortest column. */
object Masonry {
    class Cell(val column: Int, val top: Float, val height: Float)

    /**
     * Places items with the given [aspects] (height / width) in columns [colWidth] wide, [gap] apart vertically.
     * [start] continues an earlier placement (its cells and column heights) so pages append without moving anything.
     */
    fun place(aspects: List<Float>, columns: Int, colWidth: Float, gap: Float, start: List<Cell> = emptyList()): List<Cell> {
        val heights = FloatArray(columns)
        for (c in start) heights[c.column] = maxOf(heights[c.column], c.top + c.height + gap)
        val out = ArrayList<Cell>(start.size + aspects.size)
        out.addAll(start)
        for (i in start.size until aspects.size) {
            var col = 0
            for (k in 1 until columns) if (heights[k] < heights[col] - 0.5f) col = k
            val h = colWidth * aspects[i].coerceIn(0.4f, 2.5f)
            out += Cell(col, heights[col], h)
            heights[col] += h + gap
        }
        return out
    }

    fun contentHeight(cells: List<Cell>): Float = cells.maxOfOrNull { it.top + it.height } ?: 0f
}

/**
 * A paged result list (trending, a category or a search): accumulated [items] (duplicates across pages dropped),
 * whether more pages exist, and the load state. Pure; the panel fetches pages and reports them here.
 */
class MediaFeed(val query: String?) {
    enum class State { IDLE, LOADING, ERROR, OFFLINE }

    val items = ArrayList<MediaItem>()
    private val seen = HashSet<String>()
    var nextPage = 1
        private set
    var hasNext = true
        private set
    var state = State.IDLE
        private set
    /** Bumped on every reset so late responses for an older request are dropped. */
    var generation = 0
        private set

    val isEmpty get() = items.isEmpty()
    /** Done loading with nothing to show. */
    val isExhaustedEmpty get() = items.isEmpty() && !hasNext && state == State.IDLE

    /** Starts loading the next page; false if one is already loading or there is none. */
    fun begin(): Boolean {
        if (state == State.LOADING || !hasNext) return false
        state = State.LOADING
        return true
    }

    /** A page arrived; returns how many new items were appended. */
    fun loaded(page: MediaPage, generation: Int = this.generation): Int {
        if (generation != this.generation) return 0
        var added = 0
        for (m in page.items) if (seen.add(m.slug)) { items += m; added++ }
        nextPage = page.page + 1
        // An empty page ends the list even when the provider says there is more.
        hasNext = page.hasNext && page.items.isNotEmpty()
        state = State.IDLE
        return added
    }

    fun failed(offline: Boolean, generation: Int = this.generation) {
        if (generation != this.generation) return
        state = if (offline) State.OFFLINE else State.ERROR
    }

    /** Retry after a failure: back to idle so [begin] can run again. */
    fun retry() { if (state == State.ERROR || state == State.OFFLINE) state = State.IDLE }

    fun reset() {
        items.clear(); seen.clear(); nextPage = 1; hasNext = true; state = State.IDLE; generation++
    }

    /** A fixed list (recents): no paging. */
    fun setAll(list: List<MediaItem>) {
        reset()
        for (m in list) if (seen.add(m.slug)) items += m
        hasNext = false
    }
}
