package dev.pboard.ime.media

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import dev.pboard.ime.emoji.ExpressionBar
import dev.pboard.ime.theme.Dimens
import dev.pboard.ime.theme.KeyboardColors
import dev.pboard.ime.theme.KeyboardTheme
import dev.pboard.ime.view.Icons
import dev.pboard.ime.view.Symbols
import kotlin.math.abs
import kotlin.math.max

interface GifPanelListener {
    fun onGifSend(item: MediaItem, query: String?)
    fun onGifSearch()
    /** The query pill's X: back to browsing. */
    fun onGifClearQuery() {}
    fun onGifClose()
    fun onGifFeedback() {}
}

/**
 * The GIF panel (online build), Gboard 18.6's layout measured on the 392.7 dp phone: the expression panels' frame;
 * header with the back chip and a row that scrolls sideways: the "Search KLIPY" pill, recently sent (clock, when there
 * are any), trending, then the provider's categories as text tabs (current one on a primary_fixed_dim pill). After a
 * search the row is one wide pill with the query and an X that goes back to browsing. Below, the [MediaGrid]
 * (2-column masonry, infinite scroll) and the [ExpressionBar]. Opens on recents when there are any, else trending.
 * Tapping a GIF sends it and leaves the panel open.
 */
@SuppressLint("ViewConstructor")
class GifPanelView(
    context: Context,
    private val d: Dimens,
    private val colors: KeyboardColors,
    private val bar: ExpressionBar,
    private val feeds: MediaFeeds,
    private val loader: MediaLoader,
    recents: List<MediaItem>,
    /** Non-null: show search results for this query. */
    private val query: String?,
) : View(context) {
    var listener: GifPanelListener? = null

    private val headerH = d.barHeight
    private val bottomH = bar.height
    private val contentH = d.barHeight + d.bodyHeight() + d.dp(124f) - headerH - bottomH
    private val contentBottom get() = headerH + contentH

    val grid = MediaGrid(context, this, d, colors, MediaKind.GIF, loader)
    private val handler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Browse tabs: recents (if any), trending, then categories. */
    private sealed class Tab {
        object Recents : Tab()
        object Trending : Tab()
        class Category(val c: MediaCategory) : Tab()
    }

    private val recentsFeed = MediaFeed(null).apply { setAll(recents) }
    private var tabs: List<Tab> = (if (recents.isNotEmpty()) listOf(Tab.Recents) else emptyList<Tab>()) + Tab.Trending
    private var current = 0
    private val tabFeeds = HashMap<Tab, MediaFeed>()
    private val searchFeed = query?.let { MediaFeed(it) }

    private val a11y: dev.pboard.ime.view.PanelAccessibility =
        dev.pboard.ime.view.PanelAccessibility(this, ::a11yTargets) { grid.scrollPage(it) }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        grid.onContentChanged = { a11y.changed() }
        grid.emptyText = if (query != null) "No GIFs found" else "No recent GIFs"
        grid.listener = object : MediaGrid.Listener {
            override fun onMediaTap(item: MediaItem) = listener?.onGifSend(item, query ?: (tabs.getOrNull(current) as? Tab.Category)?.c?.query) ?: Unit
            override fun onNeedMore() = load(grid.feed)
            override fun onRetry() { loader.forgetFailures(); grid.feed.retry(); load(grid.feed) }
            override fun onFeedback() { listener?.onGifFeedback() }
        }
        if (searchFeed != null) {
            grid.show(searchFeed)
            load(searchFeed)
        } else {
            select(0)
            feeds.categories { cats ->
                tabs = tabs + cats.map { Tab.Category(it) }
                tabEdges = null
                invalidate()
            }
        }
        contentDescription = if (query != null) "GIFs for $query" else "GIFs"
    }

    private fun feedFor(t: Tab): MediaFeed = when (t) {
        Tab.Recents -> recentsFeed
        Tab.Trending -> tabFeeds.getOrPut(t) { MediaFeed(null) }
        is Tab.Category -> tabFeeds.getOrPut(t) { MediaFeed(t.c.query) }
    }

    private fun select(i: Int) {
        current = i
        val f = feedFor(tabs[i])
        grid.show(f)
        if (f.isEmpty && f.hasNext) load(f)
        revealTab(i)
        invalidate()
        a11y.changed()
    }

    private fun load(f: MediaFeed) {
        if (f.hasNext) feeds.more(f) { if (grid.feed === f) grid.changed() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (headerH + contentH + bottomH).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        grid.bounds.set(0f, headerH, w.toFloat(), contentBottom)
        tabEdges = null
        revealTab(current)
    }

    // ------------------------------------------------------------------ header geometry

    private val backCx get() = d.dp(25.3f)
    private val headerCy get() = d.barCenterY
    private val chipR get() = d.dp(17.1f)
    private val rowClip get() = d.m(121f)
    private val rowLeft get() = d.m(131f)
    private val tabH get() = d.m(88f)
    private val tabPad get() = d.dp(8f)
    private var tabScroll = 0f
    private val searchLabel = "Search KLIPY"

    /** Unscrolled extents: index 0 = the search pill, then one per tab. */
    private var tabEdges: List<Pair<Float, Float>>? = null
    private fun edges(): List<Pair<Float, Float>> = tabEdges ?: run {
        text.textSize = d.dp(15f)
        text.typeface = Typeface.DEFAULT
        val out = ArrayList<Pair<Float, Float>>()
        var x = rowLeft
        val pillW = d.dp(44f) + text.measureText(searchLabel) + d.dp(16f)
        out += x to x + pillW
        x += pillW + d.m(24f)
        text.textSize = d.dp(16f)
        for (t in tabs) {
            val w = when (t) {
                is Tab.Category -> text.measureText(t.c.title) + 2 * tabPad
                else -> tabH
            }
            out += x to x + w
            x += w + d.m(3f)
        }
        out.also { tabEdges = it }
    }

    private val maxTabScroll get() = max(0f, (edges().lastOrNull()?.second ?: 0f) + d.m(8f) - width)

    /** Scrolls the row so tab [i] shows; back to the start (search pill in view) whenever the tab fits there. */
    private fun revealTab(i: Int) {
        if (width == 0) return
        val (l, r) = edges().getOrNull(i + 1) ?: return
        if (r + d.m(8f) <= width) { tabScroll = 0f; return }
        if (r - tabScroll > width) tabScroll = r - width + d.m(8f)
        if (l - tabScroll < rowClip) tabScroll = l - rowClip
        tabScroll = tabScroll.coerceIn(0f, maxTabScroll)
    }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(canvas: Canvas) {
        val c = colors
        val panel = c.emojiBackground ?: c.surfaceLowest ?: c.key
        fill.color = panel
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        grid.draw(canvas)
        drawHeader(canvas, c, panel)
        bar.draw(canvas, c, contentBottom, width)
    }

    private fun drawHeader(canvas: Canvas, c: KeyboardColors, panel: Int) {
        fill.color = panel
        canvas.drawRect(0f, 0f, width.toFloat(), headerH, fill)
        val chip = c.emojiChip ?: c.key
        val chipPressed = KeyboardTheme.blend(chip, c.keyLabel, 0.1f)
        fill.color = if (pressedHeader == PRESS_BACK) chipPressed else chip
        canvas.drawCircle(backCx, headerCy, chipR, fill)
        fill.color = c.hintLabel
        Icons.draw(canvas, Symbols.ARROW_BACK, d.barIconBox, backCx, headerCy, fill)
        if (query != null) { drawQueryPill(canvas, c, chip, chipPressed); return }

        canvas.save()
        canvas.clipRect(rowClip, 0f, width.toFloat(), headerH)
        val e = edges()
        // Search pill (Gboard: icon at 16.7 dp into the pill, 15 dp label).
        val (pl, pr) = e[0]
        val pillRect = RectF(pl - tabScroll, headerCy - chipR, pr - tabScroll, headerCy + chipR)
        fill.color = if (pressedHeader == PRESS_SEARCH) chipPressed else chip
        canvas.drawRoundRect(pillRect, chipR, chipR, fill)
        fill.color = c.hintLabel
        Icons.draw(canvas, Symbols.SEARCH, d.m(47.7f), pillRect.left + d.dp(16.6f), headerCy + d.m(1.1f), fill)
        text.typeface = Typeface.DEFAULT
        text.textAlign = Paint.Align.LEFT
        text.textSize = d.dp(15f)
        text.color = c.hintLabel
        canvas.drawText(searchLabel, pillRect.left + d.dp(30.2f), headerCy + d.dp(15f) * 0.716f / 2f, text)

        text.textSize = d.dp(16f)
        text.textAlign = Paint.Align.CENTER
        val subtle = c.emojiSubtle ?: c.hintLabel
        for ((i, t) in tabs.withIndex()) {
            val (l0, r0) = e.getOrNull(i + 1) ?: break
            val l = l0 - tabScroll
            val r = r0 - tabScroll
            if (r < rowClip || l > width) continue
            val sel = i == current
            if (sel) {
                fill.color = c.emojiSelected ?: KeyboardTheme.blend(c.background, c.primary, 0.18f)
                canvas.drawRoundRect(l, headerCy - tabH / 2f, r, headerCy + tabH / 2f, tabH / 2f, tabH / 2f, fill)
            }
            val ink = if (sel) c.emojiSelectedIcon ?: c.primary else subtle
            when (t) {
                Tab.Recents -> { fill.color = ink; Icons.draw(canvas, Symbols.RECENT, d.dp(18.3f), (l + r) / 2f, headerCy, fill) }
                Tab.Trending -> { fill.color = ink; Icons.draw(canvas, Symbols.TRENDING, d.dp(22f), (l + r) / 2f, headerCy, fill) }
                is Tab.Category -> {
                    text.color = ink
                    canvas.drawText(t.c.title, (l + r) / 2f, headerCy + d.dp(16f) * 0.36f, text)
                }
            }
        }
        canvas.restore()
    }

    private val queryPill get() = RectF(rowLeft, headerCy - chipR, width - d.m(32f), headerCy + chipR)
    private val clearCx get() = queryPill.right - d.m(58f)

    private fun drawQueryPill(canvas: Canvas, c: KeyboardColors, chip: Int, chipPressed: Int) {
        val pr = queryPill
        fill.color = chip
        canvas.drawRoundRect(pr, chipR, chipR, fill)
        fill.color = c.hintLabel
        Icons.draw(canvas, Symbols.SEARCH, d.m(47.7f), pr.left + d.dp(16.6f), headerCy + d.m(1.1f), fill)
        text.typeface = Typeface.DEFAULT
        text.textAlign = Paint.Align.LEFT
        text.textSize = d.dp(15f)
        text.color = c.keyLabel
        val maxW = clearCx - d.dp(20f) - (pr.left + d.m(101f))
        var q = query.orEmpty()
        if (text.measureText(q) > maxW) {
            while (q.isNotEmpty() && text.measureText("$q…") > maxW) q = q.dropLast(1)
            q += "…"
        }
        canvas.drawText(q, pr.left + d.m(101f), headerCy + d.dp(15f) * 0.716f / 2f, text)
        if (pressedHeader == PRESS_CLEAR) { fill.color = chipPressed; canvas.drawCircle(clearCx, headerCy, chipR * 0.9f, fill) }
        fill.color = c.hintLabel
        Icons.draw(canvas, Symbols.CLOSE, d.dp(22f), clearCx, headerCy, fill)
    }

    // ------------------------------------------------------------------ touch

    private var downX = 0f
    private var lastX = 0f
    private var dragging = false
    private var pressedHeader = -1
    private var target = 0 // 0 header, 1 grid, 2 bar

    private fun hitHeader(x: Float): Int {
        if (abs(x - backCx) < d.barButtonDiameter / 2f) return PRESS_BACK
        if (query != null) {
            return if (abs(x - clearCx) < d.dp(24f)) PRESS_CLEAR else PRESS_SEARCH
        }
        if (x < rowClip) return -1
        val e = edges()
        val ux = x + tabScroll
        if (ux in e[0].first..e[0].second) return PRESS_SEARCH
        for (i in tabs.indices) {
            val (l, r) = e.getOrNull(i + 1) ?: break
            if (ux in l..r) return i
        }
        return -1
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.x
        val y = e.y
        if (e.actionMasked == MotionEvent.ACTION_DOWN) target = when {
            y < headerH -> 0
            y > contentBottom -> 2
            else -> 1
        }
        when (target) {
            2 -> { if (e.actionMasked != MotionEvent.ACTION_MOVE) { bar.onTouch(e.actionMasked, x, width, handler); invalidate() }; return true }
            1 -> { grid.onTouch(e); return true }
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = x; lastX = x
                dragging = false
                pressedHeader = hitHeader(x)
                if (pressedHeader == PRESS_BACK || pressedHeader == PRESS_SEARCH || pressedHeader == PRESS_CLEAR) listener?.onGifFeedback()
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (query == null && downX >= rowClip && !dragging && abs(x - downX) > touchSlop) { dragging = true; pressedHeader = -1 }
                if (dragging) { tabScroll = (tabScroll + (lastX - x)).coerceIn(0f, maxTabScroll); invalidate() }
                lastX = x
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) when (val p = pressedHeader) {
                    PRESS_BACK -> listener?.onGifClose()
                    PRESS_SEARCH -> listener?.onGifSearch()
                    PRESS_CLEAR -> listener?.onGifClearQuery()
                    else -> if (p >= 0 && p != current) { listener?.onGifFeedback(); select(p) }
                }
                pressedHeader = -1
                dragging = false
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { pressedHeader = -1; dragging = false; invalidate() }
        }
        return true
    }

    // ------------------------------------------------------------------ accessibility

    override fun getAccessibilityNodeProvider(): android.view.accessibility.AccessibilityNodeProvider = a11y

    override fun dispatchHoverEvent(event: MotionEvent): Boolean = a11y.onHover(event) || super.dispatchHoverEvent(event)

    private fun a11yTargets(): List<dev.pboard.ime.view.A11yTarget> {
        val out = ArrayList<dev.pboard.ime.view.A11yTarget>()
        val r = chipR
        out += dev.pboard.ime.view.A11yTarget(100, "Hide GIF keyboard", RectF(backCx - r, headerCy - r, backCx + r, headerCy + r)) { listener?.onGifClose() }
        if (query != null) {
            val pr = queryPill
            out += dev.pboard.ime.view.A11yTarget(101, "Search KLIPY: $query", RectF(pr.left, pr.top, clearCx - d.dp(24f), pr.bottom)) { listener?.onGifSearch() }
            out += dev.pboard.ime.view.A11yTarget(102, "Clear search", RectF(clearCx - d.dp(24f), pr.top, clearCx + d.dp(24f), pr.bottom)) { listener?.onGifClearQuery() }
        } else {
            val e = edges()
            fun rect(i: Int) = RectF(maxOf(e[i].first - tabScroll, rowClip), headerCy - tabH / 2f, e[i].second - tabScroll, headerCy + tabH / 2f)
            out += dev.pboard.ime.view.A11yTarget(101, "Search KLIPY", rect(0)) { listener?.onGifSearch() }
            for ((i, t) in tabs.withIndex()) {
                if (i + 1 >= e.size) break
                val name = when (t) {
                    Tab.Recents -> "Recently sent GIFs"
                    Tab.Trending -> "Trending GIFs"
                    is Tab.Category -> t.c.title
                }
                out += dev.pboard.ime.view.A11yTarget(200 + i, name, rect(i + 1), selected = i == current) { if (i != current) select(i) }
            }
        }
        out += grid.a11yTargets(1000)
        out += bar.a11yTargets(contentBottom, width)
        return out.filter { it.rect.width() > 1f }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        handler.removeCallbacksAndMessages(null)
        bar.cancel()
        grid.stopAll()
    }

    companion object {
        private const val PRESS_BACK = -2
        private const val PRESS_SEARCH = -3
        private const val PRESS_CLEAR = -4
    }
}
