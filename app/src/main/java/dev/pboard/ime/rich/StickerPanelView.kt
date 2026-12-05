package dev.pboard.ime.rich

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import dev.pboard.ime.emoji.ExpressionBar
import dev.pboard.ime.media.MediaFeed
import dev.pboard.ime.media.MediaFeeds
import dev.pboard.ime.media.MediaGrid
import dev.pboard.ime.media.MediaItem
import dev.pboard.ime.media.MediaKind
import dev.pboard.ime.media.MediaLoader
import dev.pboard.ime.theme.Dimens
import dev.pboard.ime.theme.KeyboardColors
import dev.pboard.ime.theme.KeyboardTheme
import dev.pboard.ime.view.Icons
import dev.pboard.ime.view.Symbols
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

interface StickerPanelListener {
    fun onSticker(s: StickerStore.Sticker)
    fun onStickerRemove(s: StickerStore.Sticker) {}
    fun onStickerAdd()
    fun onStickerClose()
    /** Online build: a KLIPY sticker was tapped ([query]: the search it came from). */
    fun onRemoteSticker(item: MediaItem, query: String?) {}
    /** Online build: the search chip. */
    fun onStickerSearch() {}
    /** Online build: the X of the search results' query pill. */
    fun onStickerClearQuery() {}
    fun onStickerFeedback() {}
}

/** Online build: KLIPY stickers in their own tab (trending) and search results, next to the user's own. */
class RemoteStickers(val feeds: MediaFeeds, val loader: MediaLoader, val query: String?)

/**
 * The sticker panel (Gboard 18.6 layout, measured on the emulator, minus everything that needs Google's servers): the
 * emoji panel's frame (keyboard height + 124 dp) on surface_container_low; header with the back chip, an "add" button
 * (pboard: import from the photo picker; Gboard: browse more packs), the recently-sent tab and one tab per pack (its
 * first sticker), the current one on a filled circle; a 4-column grid of square white cards (94 dp at 411 dp width,
 * 13 px gaps, 8 dp corners) that scrolls; the shared expression bar ([ExpressionBar]). Without stickers the grid shows a card that explains the feature and offers "Add stickers".
 * Long-press removes a sticker. All images are the user's own, app-private.
 *
 * Online build ([remote]): a search chip after the back button and, after the packs, a KLIPY tab (trending stickers in
 * a [MediaGrid], kept apart from the user's own); a search shows its results with the query in a wide pill.
 */
@SuppressLint("ViewConstructor")
class StickerPanelView(
    context: Context,
    private val d: Dimens,
    private val colors: KeyboardColors,
    private val bar: ExpressionBar,
    private val remote: RemoteStickers? = null,
) : View(context) {
    var listener: StickerPanelListener? = null

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val headerH = d.barHeight
    private val bottomH = bar.height
    private val contentH = d.barHeight + d.bodyHeight() + d.dp(124f) - headerH - bottomH
    private val columns = 4
    private val gap = d.m(13f)
    private val side = d.m(28f)
    private var cell = 0f
    private val radius = d.dp(8f)

    /** Tab 0: recently sent; then one per pack. */
    private var tabs: List<List<StickerStore.Sticker>> = emptyList()
    private var tabIcons: List<StickerStore.Sticker?> = emptyList()
    private var tabNames: List<String> = emptyList()
    private var current = 0
    private var scrollY = 0f
    private val scroller = OverScroller(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val loading = HashSet<String>()
    private val loader = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** KLIPY grid (online build): trending in its tab, or the search results when [RemoteStickers.query] is set. */
    private val grid: MediaGrid? = remote?.let { r ->
        MediaGrid(context, this, d, colors, MediaKind.STICKER, r.loader).apply {
            emptyText = if (r.query != null) "No stickers found" else "No stickers"
            listener = object : MediaGrid.Listener {
                override fun onMediaTap(item: MediaItem) { this@StickerPanelView.listener?.onRemoteSticker(item, r.query) }
                override fun onNeedMore() = loadRemote()
                override fun onRetry() { r.loader.forgetFailures(); feed.retry(); loadRemote() }
                override fun onFeedback() { this@StickerPanelView.listener?.onStickerFeedback() }
            }
        }
    }
    private val remoteFeed: MediaFeed? = remote?.let { MediaFeed(it.query) }
    private val searching get() = remote?.query != null
    /** The KLIPY tab is selected (always while showing search results). */
    private val remoteShown get() = grid != null && (searching || current == tabs.size)

    private fun loadRemote() {
        val f = remoteFeed ?: return
        remote?.feeds?.more(f) { grid?.changed() }
    }

    private fun showRemote() {
        val g = grid ?: return
        val f = remoteFeed ?: return
        if (g.feed !== f) g.show(f)
        if (f.isEmpty && f.hasNext) loadRemote()
    }

    fun setData(recents: List<StickerStore.Sticker>, packs: List<StickerStore.Pack>) {
        tabs = listOf(recents) + packs.map { it.stickers }
        tabIcons = listOf<StickerStore.Sticker?>(null) + packs.map { it.stickers.firstOrNull() }
        tabNames = listOf("Recently sent stickers") + packs.map { "${it.name} stickers" }
        // Gboard opens on the recent tab when something was sent before, else on the first pack; online without any
        // stickers of the user's own, on KLIPY's trending ones.
        current = when {
            recents.isNotEmpty() -> 0
            packs.isNotEmpty() -> 1
            grid != null -> tabs.size
            else -> 0
        }
        scrollY = 0f
        if (remoteShown) showRemote()
        invalidate()
        a11y.changed()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (headerH + contentH + bottomH).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        cell = (w - 2 * side - (columns - 1) * gap) / columns
        grid?.bounds?.set(0f, headerH, w.toFloat(), headerH + contentH)
    }

    private fun panelColor(c: KeyboardColors) = c.emojiBackground ?: c.surfaceLowest ?: c.key
    private fun chipColor(c: KeyboardColors) = c.emojiChip ?: c.key
    private val items get() = tabs.getOrNull(current).orEmpty()
    private val contentTop get() = headerH
    private val contentBottom get() = headerH + contentH
    private val rows get() = ceil(items.size / columns.toFloat()).toInt()
    private val maxScroll get() = max(0f, rows * (cell + gap) + gap - contentH)

    // ------------------------------------------------------------------ drawing

    override fun onDraw(canvas: Canvas) {
        val c = colors
        if (scroller.computeScrollOffset()) { scrollY = scroller.currY.toFloat().coerceIn(0f, maxScroll); postInvalidateOnAnimation() }
        fill.color = panelColor(c)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        if (searching) drawQueryHeader(canvas, c) else drawHeader(canvas, c)
        if (remoteShown) {
            grid?.draw(canvas)
        } else {
            canvas.save()
            canvas.clipRect(0f, contentTop, width.toFloat(), contentBottom)
            if (items.isEmpty()) drawEmpty(canvas, c) else drawGrid(canvas, c)
            canvas.restore()
        }
        bar.draw(canvas, c, contentBottom, width)
    }

    private val chipR get() = d.dp(17.1f)
    private val headerCy get() = d.barCenterY
    /** Online: the search chip sits between back and add, shifting the rest one slot. */
    private val shift get() = if (grid != null) 1 else 0
    private fun headerX(i: Int) = d.dp(25.3f) + i * d.dp(40.4f)
    private fun tabX(t: Int) = headerX(2 + shift + t)

    /** Header slots: back, (search), add, then tabs (recent, packs, (KLIPY)). */
    private fun drawHeader(canvas: Canvas, c: KeyboardColors) {
        val chip = chipColor(c)
        fill.color = if (pressedHeader == PRESS_BACK) KeyboardTheme.blend(chip, c.keyLabel, 0.1f) else chip
        canvas.drawCircle(headerX(0), headerCy, chipR, fill)
        fill.color = c.hintLabel
        Icons.draw(canvas, Symbols.ARROW_BACK, d.barIconBox, headerX(0), headerCy, fill)
        if (grid != null) {
            fill.color = if (pressedHeader == PRESS_SEARCH) KeyboardTheme.blend(chip, c.keyLabel, 0.1f) else chip
            canvas.drawCircle(headerX(1), headerCy, chipR, fill)
            fill.color = c.hintLabel
            Icons.draw(canvas, Symbols.SEARCH, d.m(47.7f), headerX(1), headerCy + d.m(1.1f), fill)
        }
        fill.color = c.hintLabel
        if (pressedHeader == PRESS_ADD) { fill.color = chip; canvas.drawCircle(headerX(1 + shift), headerCy, chipR, fill); fill.color = c.hintLabel }
        Icons.draw(canvas, Symbols.ADD, d.dp(20f), headerX(1 + shift), headerCy, fill)
        if (grid != null) {
            val cx = tabX(tabs.size)
            if (current == tabs.size) {
                fill.color = c.emojiSelected ?: KeyboardTheme.blend(c.background, c.primary, 0.18f)
                canvas.drawCircle(cx, headerCy, d.dp(16.75f), fill)
            }
            fill.color = if (current == tabs.size) c.emojiSelectedIcon ?: c.primary else c.emojiSubtle ?: c.hintLabel
            Icons.draw(canvas, Symbols.TRENDING, d.dp(22f), cx, headerCy, fill)
        }
        for (t in tabs.indices) {
            val cx = tabX(t)
            if (cx - chipR > width) break
            if (t == current) {
                fill.color = c.emojiSelected ?: KeyboardTheme.blend(c.background, c.primary, 0.18f)
                canvas.drawCircle(cx, headerCy, d.dp(16.75f), fill)
            }
            val icon = tabIcons.getOrNull(t)
            val bmp = icon?.let { bitmap(it) }
            if (bmp != null) {
                val s = d.dp(24f)
                canvas.drawBitmap(bmp, null, RectF(cx - s / 2, headerCy - s / 2, cx + s / 2, headerCy + s / 2), bmpPaint)
            } else {
                fill.color = if (t == current) c.emojiSelectedIcon ?: c.primary else c.emojiSubtle ?: c.hintLabel
                Icons.draw(canvas, if (t == 0) Symbols.RECENT else Symbols.IMAGE, d.dp(18.3f), cx, headerCy, fill)
            }
        }
    }

    private val queryPill get() = RectF(d.m(131f), headerCy - chipR, width - d.m(32f), headerCy + chipR)
    private val clearCx get() = queryPill.right - d.m(58f)

    /** Search results: back, then one wide pill with the query and an X (back to browsing). */
    private fun drawQueryHeader(canvas: Canvas, c: KeyboardColors) {
        val chip = chipColor(c)
        fill.color = if (pressedHeader == PRESS_BACK) KeyboardTheme.blend(chip, c.keyLabel, 0.1f) else chip
        canvas.drawCircle(headerX(0), headerCy, chipR, fill)
        fill.color = c.hintLabel
        Icons.draw(canvas, Symbols.ARROW_BACK, d.barIconBox, headerX(0), headerCy, fill)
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
        var q = remote?.query.orEmpty()
        if (text.measureText(q) > maxW) {
            while (q.isNotEmpty() && text.measureText("$q…") > maxW) q = q.dropLast(1)
            q += "…"
        }
        canvas.drawText(q, pr.left + d.m(101f), headerCy + d.dp(15f) * 0.716f / 2f, text)
        if (pressedHeader == PRESS_CLEAR) { fill.color = KeyboardTheme.blend(chip, c.keyLabel, 0.1f); canvas.drawCircle(clearCx, headerCy, chipR * 0.9f, fill) }
        fill.color = c.hintLabel
        Icons.draw(canvas, Symbols.CLOSE, d.dp(22f), clearCx, headerCy, fill)
    }

    private fun cellRect(i: Int): RectF {
        val col = i % columns
        val row = i / columns
        val l = side + col * (cell + gap)
        val t = contentTop + gap + row * (cell + gap) - scrollY
        return RectF(l, t, l + cell, t + cell)
    }

    private fun drawGrid(canvas: Canvas, c: KeyboardColors) {
        for ((i, s) in items.withIndex()) {
            val r = cellRect(i)
            if (r.bottom < contentTop || r.top > contentBottom) continue
            fill.color = if (i == pressedIndex) c.keyPressed else c.key
            canvas.drawRoundRect(r, radius, radius, fill)
            val bmp = bitmap(s) ?: continue
            val pad = d.dp(4f)
            val box = RectF(r.left + pad, r.top + pad, r.right - pad, r.bottom - pad)
            val sc = minOf(box.width() / bmp.width, box.height() / bmp.height)
            val w = bmp.width * sc
            val h = bmp.height * sc
            canvas.drawBitmap(bmp, null, RectF(box.centerX() - w / 2, box.centerY() - h / 2, box.centerX() + w / 2, box.centerY() + h / 2), bmpPaint)
        }
    }

    private val addRect = RectF()
    private val emptyTitle get() = if (current == 0 && tabs.size > 1) "No recent stickers" else "Make your own stickers"

    private fun drawEmpty(canvas: Canvas, c: KeyboardColors) {
        val r = RectF(side, contentTop + gap, width - side, contentTop + gap + d.dp(170f))
        fill.color = c.key
        canvas.drawRoundRect(r, d.dp(16f), d.dp(16f), fill)
        text.typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        text.textSize = d.dp(16f)
        text.color = c.keyLabel
        text.textAlign = Paint.Align.LEFT
        val pad = d.dp(18f)
        val title = emptyTitle
        canvas.drawText(title, r.left + pad, r.top + pad + text.textSize, text)
        text.typeface = Typeface.DEFAULT
        text.textSize = d.dp(14f)
        text.color = c.hintLabel
        val body = EMPTY_BODY
        val l = StaticLayout.Builder.obtain(body, 0, body.length, text, (r.width() - 2 * pad).toInt())
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
        canvas.save(); canvas.translate(r.left + pad, r.top + pad + d.dp(28f)); l.draw(canvas); canvas.restore()
        text.typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        text.textSize = d.dp(14f)
        val label = "Add stickers"
        val bw = text.measureText(label) + d.dp(48f)
        addRect.set(r.right - pad - bw, r.bottom - pad - d.dp(40f), r.right - pad, r.bottom - pad)
        fill.color = if (pressedAdd) c.functionalKeyPressed else c.functionalKey
        canvas.drawRoundRect(addRect, addRect.height() / 2, addRect.height() / 2, fill)
        text.color = c.functionalIcon
        text.textAlign = Paint.Align.CENTER
        canvas.drawText(label, addRect.centerX(), addRect.centerY() + text.textSize * 0.35f, text)
    }

    /** Thumbnail from the cache, or null while it loads in the background (the view redraws when it arrives). */
    private fun bitmap(s: StickerStore.Sticker): Bitmap? {
        cache.get(s.id)?.let { return it }
        if (loading.add(s.id)) {
            val target = (cell.takeIf { it > 0 } ?: d.dp(94f)).toInt()
            loader.execute {
                val bmp = runCatching {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(s.file.path, o)
                    var sample = 1
                    while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= target) sample *= 2
                    BitmapFactory.decodeFile(s.file.path, BitmapFactory.Options().apply { inSampleSize = sample })
                }.onFailure { android.util.Log.w("PboardStickers", "thumbnail ${s.id}", it) }.getOrNull()
                if (bmp == null) android.util.Log.w("PboardStickers", "no thumbnail for ${s.file} (${s.file.length()} bytes)")
                main.post { if (bmp != null) cache.put(s.id, bmp); loading.remove(s.id); invalidate() }
            }
        }
        return null
    }

    // ------------------------------------------------------------------ touch

    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var dragging = false
    private var pressedIndex = -1
    private var pressedHeader = -1
    private var barTouch = false
    private var gridTouch = false
    private var pressedAdd = false
    private var longFired = false
    private val longPress = Runnable {
        val i = pressedIndex
        if (i >= 0) {
            longFired = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            items.getOrNull(i)?.let { listener?.onStickerRemove(it) }
            pressedIndex = -1
            invalidate()
        }
    }

    private fun hitIndex(x: Float, y: Float): Int {
        if (y < contentTop || y > contentBottom) return -1
        for (i in items.indices) if (cellRect(i).contains(x, y)) return i
        return -1
    }

    /** PRESS_* for the buttons, else the tab index (local tabs, then KLIPY at tabs.size); -1 for nothing. */
    private fun hitHeader(x: Float, y: Float): Int {
        if (y > headerH) return -1
        if (abs(x - headerX(0)) < d.dp(20f)) return PRESS_BACK
        if (searching) return if (abs(x - clearCx) < d.dp(24f)) PRESS_CLEAR else -1
        if (grid != null && abs(x - headerX(1)) < d.dp(20f)) return PRESS_SEARCH
        if (abs(x - headerX(1 + shift)) < d.dp(20f)) return PRESS_ADD
        val n = tabs.size + if (grid != null) 1 else 0
        for (t in 0 until n) if (abs(x - tabX(t)) < d.dp(20f)) return t
        return -1
    }


    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) barTouch = e.y > contentBottom
        if (barTouch) {
            if (e.actionMasked != MotionEvent.ACTION_MOVE) { bar.onTouch(e.actionMasked, e.x, width, main); invalidate() }
            return true
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) gridTouch = remoteShown && e.y >= contentTop
        if (gridTouch) { grid?.onTouch(e); return true }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scroller.forceFinished(true)
                downX = e.x; downY = e.y; lastY = e.y; dragging = false; longFired = false
                pressedIndex = hitIndex(e.x, e.y)
                pressedHeader = hitHeader(e.x, e.y)
                pressedAdd = items.isEmpty() && addRect.contains(e.x, e.y)
                if (pressedIndex >= 0) main.postDelayed(longPress, 500)
                if (pressedIndex >= 0 || pressedHeader != -1 || pressedAdd) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(e.y - downY) > touchSlop && downY in contentTop..contentBottom) {
                    dragging = true; pressedIndex = -1; main.removeCallbacks(longPress)
                }
                if (dragging) { scrollY = (scrollY - (e.y - lastY)).coerceIn(0f, maxScroll); invalidate() }
                lastY = e.y
            }
            MotionEvent.ACTION_UP -> {
                main.removeCallbacks(longPress)
                if (!dragging && !longFired) {
                    val i = pressedIndex
                    when {
                        i >= 0 && hitIndex(e.x, e.y) == i -> items.getOrNull(i)?.let { listener?.onSticker(it) }
                        pressedAdd -> listener?.onStickerAdd()
                        pressedHeader == PRESS_BACK -> listener?.onStickerClose()
                        pressedHeader == PRESS_ADD -> listener?.onStickerAdd()
                        pressedHeader == PRESS_SEARCH -> listener?.onStickerSearch()
                        pressedHeader == PRESS_CLEAR -> listener?.onStickerClearQuery()
                        pressedHeader >= 0 -> selectTab(pressedHeader)
                    }
                }
                pressedIndex = -1; pressedHeader = -1; pressedAdd = false; dragging = false
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                main.removeCallbacks(longPress)
                pressedIndex = -1; pressedHeader = -1; pressedAdd = false; dragging = false
                invalidate()
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        main.removeCallbacksAndMessages(null)
        bar.cancel()
        grid?.stopAll()
        loader.shutdown()
    }

    private fun selectTab(t: Int) {
        current = t
        scrollY = 0f
        if (remoteShown) showRemote()
        invalidate()
        a11y.changed()
    }

    // ------------------------------------------------------------------ accessibility

    private val a11y: dev.pboard.ime.view.PanelAccessibility by lazy {
        dev.pboard.ime.view.PanelAccessibility(this, ::a11yTargets) { dir ->
            if (remoteShown) grid?.scrollPage(dir) == true
            else {
                val to = (scrollY + dir * contentH * 0.8f).coerceIn(0f, maxScroll)
                (to != scrollY).also { if (it) { scrollY = to; invalidate(); a11y.changed() } }
            }
        }
    }

    override fun getAccessibilityNodeProvider(): android.view.accessibility.AccessibilityNodeProvider = a11y

    override fun dispatchHoverEvent(event: MotionEvent): Boolean = a11y.onHover(event) || super.dispatchHoverEvent(event)

    private fun a11yTargets(): List<dev.pboard.ime.view.A11yTarget> {
        val out = ArrayList<dev.pboard.ime.view.A11yTarget>()
        fun chip(x: Float) = RectF(x - d.dp(20f), headerCy - chipR, x + d.dp(20f), headerCy + chipR)
        out += dev.pboard.ime.view.A11yTarget(100, "Hide sticker keyboard", chip(headerX(0))) { listener?.onStickerClose() }
        if (searching) {
            val pr = queryPill
            out += dev.pboard.ime.view.A11yTarget(101, "Search KLIPY: ${remote?.query.orEmpty()}", RectF(pr.left, pr.top, clearCx - d.dp(24f), pr.bottom)) { listener?.onStickerSearch() }
            out += dev.pboard.ime.view.A11yTarget(102, "Clear search", RectF(clearCx - d.dp(24f), pr.top, clearCx + d.dp(24f), pr.bottom)) { listener?.onStickerClearQuery() }
        } else {
            if (grid != null) out += dev.pboard.ime.view.A11yTarget(101, "Search KLIPY stickers", chip(headerX(1))) { listener?.onStickerSearch() }
            out += dev.pboard.ime.view.A11yTarget(103, "Add stickers", chip(headerX(1 + shift))) { listener?.onStickerAdd() }
            val n = tabs.size + if (grid != null) 1 else 0
            for (t in 0 until n) {
                val name = tabNames.getOrNull(t) ?: "Trending stickers from KLIPY"
                out += dev.pboard.ime.view.A11yTarget(200 + t, name, chip(tabX(t)), selected = t == current) { if (t != current) selectTab(t) }
            }
        }
        if (remoteShown) out += grid!!.a11yTargets(1000)
        else if (items.isEmpty()) {
            out += dev.pboard.ime.view.A11yTarget(105, "$emptyTitle. $EMPTY_BODY",
                RectF(side, contentTop + gap, width - side, if (addRect.isEmpty) contentBottom else addRect.top),
                className = android.widget.TextView::class.java.name)
            if (!addRect.isEmpty) out += dev.pboard.ime.view.A11yTarget(104, "Add stickers from your photos", RectF(addRect)) { listener?.onStickerAdd() }
        } else {
            for (i in items.indices) {
                val r = RectF(cellRect(i))
                if (r.bottom < contentTop || r.top > contentBottom) continue
                r.intersect(0f, contentTop, width.toFloat(), contentBottom)
                val st = items[i]
                out += dev.pboard.ime.view.A11yTarget(1000 + i, "Sticker ${i + 1} of ${items.size}", r, clickLabel = "send") { listener?.onSticker(st) }
            }
        }
        out += bar.a11yTargets(contentBottom, width)
        return out
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = if (searching) "Stickers for ${remote?.query}" else "Stickers"
        grid?.onContentChanged = { a11y.changed() }
        if (searching) { current = 0; showRemote() }
    }

    companion object {
        private const val PRESS_BACK = -10
        private const val PRESS_ADD = -11
        private const val PRESS_SEARCH = -12
        private const val PRESS_CLEAR = -13
        private const val EMPTY_BODY = "Add images from your photos. They stay on this device and are sent only to the app you choose."
    }
}
