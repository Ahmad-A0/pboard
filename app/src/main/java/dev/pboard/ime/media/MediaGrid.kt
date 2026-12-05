package dev.pboard.ime.media

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import dev.pboard.ime.theme.Dimens
import dev.pboard.ime.theme.KeyboardColors
import dev.pboard.ime.theme.KeyboardTheme
import dev.pboard.ime.view.Icons
import dev.pboard.ime.view.Symbols
import kotlin.math.abs
import kotlin.math.max

/**
 * The scrolling result grid of the GIF and sticker panels, drawn by its [host] view inside [bounds]. GIFs: Gboard
 * 18.6's 2-column masonry (each item at its own aspect ratio in the shortest column; 32 px sides, 22 px gaps, 5 px
 * corners at 420 dpi) on placeholder cards that show the provider's blurred preview until the image arrives.
 * Stickers: 4 columns of square white cards like the local sticker grid. Previews load only while visible (plus half
 * a screen ahead) and are cancelled when they scroll away; animations stop off screen. Near the end the next page is
 * requested ([onNeedMore]). Loading, empty, error and offline states fill the area, the last two with "Try again".
 */
class MediaGrid(
    context: Context,
    private val host: View,
    private val d: Dimens,
    private val colors: KeyboardColors,
    private val kind: MediaKind,
    private val loader: MediaLoader,
) {
    interface Listener {
        fun onMediaTap(item: MediaItem)
        fun onNeedMore()
        fun onRetry()
        fun onFeedback() {}
    }

    var listener: Listener? = null
    /** Items, state or scroll position changed (the host refreshes its accessibility tree). */
    var onContentChanged: (() -> Unit)? = null
    val bounds = RectF()

    var feed: MediaFeed = MediaFeed(null)
        private set
    /** Message when [feed] is done and empty (e.g. "No recent GIFs"). */
    var emptyText = "No results"

    private val columns = if (kind == MediaKind.GIF) 2 else 4
    private val side = if (kind == MediaKind.GIF) d.m(32f) else d.m(28f)
    private val gap = if (kind == MediaKind.GIF) d.m(22f) else d.m(13f)
    private val radius = if (kind == MediaKind.GIF) d.m(5f) else d.dp(8f)
    private val colWidth get() = (bounds.width() - 2 * side - (columns - 1) * gap) / columns

    private var cells: List<Masonry.Cell> = emptyList()
    private var laidOutWidth = 0f
    private var scrollY = 0f
    private val scroller = OverScroller(context)
    private var velocity: VelocityTracker? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val r = RectF()

    fun show(feed: MediaFeed) {
        this.feed = feed
        scroller.forceFinished(true)
        scrollY = 0f
        relayout()
        host.invalidate()
        onContentChanged?.invoke()
    }

    /** The feed changed (a page arrived or the state moved). */
    fun changed() {
        relayout()
        host.invalidate()
        onContentChanged?.invoke()
    }

    private fun relayout() {
        val w = colWidth
        if (w <= 0) { cells = emptyList(); return }
        val aspects = feed.items.map { if (kind == MediaKind.GIF) it.aspect else 1f }
        // Pages only append: keep the cells already placed unless the width changed.
        val keep = if (laidOutWidth == w && cells.size <= aspects.size) cells else emptyList()
        cells = Masonry.place(aspects, columns, w, gap, keep)
        laidOutWidth = w
    }

    private val topPad get() = if (kind == MediaKind.GIF) d.m(11f) else gap
    private val contentH get() = topPad + Masonry.contentHeight(cells) + gap + if (feed.state == MediaFeed.State.LOADING && feed.items.isNotEmpty()) skeletonH else 0f
    private val skeletonH get() = colWidth * 0.8f + gap
    private val maxScroll get() = max(0f, contentH - bounds.height())

    private fun cellRect(i: Int, out: RectF): RectF {
        val c = cells[i]
        val l = bounds.left + side + c.column * (colWidth + gap)
        val t = bounds.top + topPad + c.top - scrollY
        out.set(l, t, l + colWidth, t + c.height)
        return out
    }

    fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        if (laidOutWidth != colWidth) relayout()
        if (scroller.computeScrollOffset()) {
            scrollY = scroller.currY.toFloat().coerceIn(0f, maxScroll)
            host.postInvalidateOnAnimation()
        }
        val c = colors
        canvas.save()
        canvas.clipRect(bounds)
        val first = feed.items.isEmpty()
        when {
            first && feed.state == MediaFeed.State.OFFLINE -> drawMessage(canvas, c, Symbols.CLOUD_OFF, OFFLINE_TITLE, OFFLINE_BODY, true)
            first && feed.state == MediaFeed.State.ERROR -> drawMessage(canvas, c, Symbols.CLOUD_OFF, ERROR_TITLE, ERROR_BODY, true)
            first && feed.state == MediaFeed.State.LOADING -> drawSkeleton(canvas, c, bounds.top + topPad)
            feed.isExhaustedEmpty -> drawMessage(canvas, c, Symbols.SEARCH_OFF, emptyText, null, false)
            else -> drawItems(canvas, c)
        }
        canvas.restore()
        maybeNeedMore()
    }

    private val visibleUrls = HashSet<String>()

    private fun drawItems(canvas: Canvas, c: KeyboardColors) {
        val target = colWidth.toInt()
        val ahead = bounds.height() / 2
        val keep = HashSet<String>()
        val nowVisible = HashSet<String>()
        val card = cardColor(c)
        for (i in cells.indices) {
            val m = feed.items[i]
            val rr = cellRect(i, r)
            val url = m.preview?.url ?: continue
            if (rr.bottom < bounds.top - ahead || rr.top > bounds.bottom + ahead) continue
            keep += url
            val drawable = loader.get(url)
            if (drawable == null) loader.request(url, target)
            if (rr.bottom < bounds.top || rr.top > bounds.bottom) continue
            nowVisible += url
            clip.reset()
            clip.addRoundRect(rr, radius, radius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)
            if (kind == MediaKind.STICKER) {
                fill.color = if (i == pressed) c.keyPressed else c.key
                canvas.drawRect(rr, fill)
                if (drawable != null) drawFitted(canvas, drawable, rr, d.dp(6f))
            } else {
                fill.color = card
                canvas.drawRect(rr, fill)
                if (drawable != null) {
                    drawable.setBounds(rr.left.toInt(), rr.top.toInt(), rr.right.toInt(), rr.bottom.toInt())
                    drawable.draw(canvas)
                } else {
                    loader.blur(m.blur)?.let { canvas.drawBitmap(it, null, rr, blurPaint) }
                }
                if (i == pressed) { fill.color = 0x33000000; canvas.drawRect(rr, fill) }
            }
            canvas.restore()
            if (drawable is AnimatedImageDrawable && !drawable.isRunning) drawable.start()
        }
        // Stop animations that left the screen; cancel loads far away.
        for (u in visibleUrls) if (u !in nowVisible) (loader.get(u) as? AnimatedImageDrawable)?.stop()
        visibleUrls.clear(); visibleUrls.addAll(nowVisible)
        loader.cancelAllExcept(keep)
        if (feed.state == MediaFeed.State.LOADING) drawSkeleton(canvas, c, bounds.top + topPad + Masonry.contentHeight(cells) + gap - scrollY, rows = 1)
        else if (feed.state == MediaFeed.State.ERROR || feed.state == MediaFeed.State.OFFLINE) drawMoreFailed(canvas, c)
    }

    private val blurPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private fun drawFitted(canvas: Canvas, dr: Drawable, box: RectF, pad: Float) {
        val iw = dr.intrinsicWidth.coerceAtLeast(1)
        val ih = dr.intrinsicHeight.coerceAtLeast(1)
        val bw = box.width() - 2 * pad
        val bh = box.height() - 2 * pad
        val s = minOf(bw / iw, bh / ih)
        val w = iw * s
        val h = ih * s
        dr.setBounds((box.centerX() - w / 2).toInt(), (box.centerY() - h / 2).toInt(), (box.centerX() + w / 2).toInt(), (box.centerY() + h / 2).toInt())
        dr.draw(canvas)
    }

    private fun cardColor(c: KeyboardColors): Int {
        val panel = c.emojiBackground ?: c.surfaceLowest ?: c.key
        return KeyboardTheme.blend(panel, c.key, 0.55f)
    }

    /** Placeholder cards while the first page loads (or one row under the list while the next page loads). */
    private fun drawSkeleton(canvas: Canvas, c: KeyboardColors, top: Float, rows: Int = 4) {
        fill.color = if (kind == MediaKind.STICKER) KeyboardTheme.blend(c.key, c.emojiBackground ?: c.key, 0.5f) else cardColor(c)
        val w = colWidth
        val aspects = if (kind == MediaKind.GIF) listOf(0.75f, 1.0f, 0.9f, 0.7f, 0.8f, 1.1f, 0.85f, 0.7f) else List(columns * rows) { 1f }
        val cs = Masonry.place(aspects.take(if (kind == MediaKind.GIF) rows * 2 else columns * rows), columns, w, gap)
        for (cell in cs) {
            val l = bounds.left + side + cell.column * (w + gap)
            val t = top + cell.top
            if (t > bounds.bottom) continue
            r.set(l, t, l + w, t + cell.height)
            canvas.drawRoundRect(r, radius, radius, fill)
        }
    }

    private val retryRect = RectF()

    private fun drawMessage(canvas: Canvas, c: KeyboardColors, icon: String, title: String, body: String?, retry: Boolean) {
        val cx = bounds.centerX()
        var y = bounds.top + bounds.height() * 0.28f
        fill.color = c.hintLabel
        Icons.draw(canvas, icon, d.dp(36f), cx, y, fill)
        y += d.dp(40f)
        text.typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        text.textSize = d.dp(16f)
        text.color = c.keyLabel
        text.textAlign = Paint.Align.CENTER
        canvas.drawText(title, cx, y, text)
        if (body != null) {
            text.typeface = Typeface.DEFAULT
            text.textSize = d.dp(14f)
            text.color = c.hintLabel
            text.textAlign = Paint.Align.LEFT
            val w = (bounds.width() - 2 * d.dp(40f)).toInt()
            val l = StaticLayout.Builder.obtain(body, 0, body.length, text, w).setAlignment(Layout.Alignment.ALIGN_CENTER).build()
            canvas.save(); canvas.translate(cx - w / 2f, y + d.dp(10f)); l.draw(canvas); canvas.restore()
            y += d.dp(10f) + l.height
        }
        if (retry) drawRetry(canvas, c, cx, y + d.dp(36f)) else retryRect.setEmpty()
    }

    private fun drawRetry(canvas: Canvas, c: KeyboardColors, cx: Float, cy: Float) {
        text.typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        text.textSize = d.dp(14f)
        text.textAlign = Paint.Align.CENTER
        val label = "Try again"
        val w = text.measureText(label) + d.dp(48f)
        val h = d.dp(40f)
        retryRect.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
        fill.color = if (pressedRetry) c.functionalKeyPressed else c.functionalKey
        canvas.drawRoundRect(retryRect, h / 2, h / 2, fill)
        text.color = c.functionalIcon
        canvas.drawText(label, cx, cy + text.textSize * 0.35f, text)
    }

    /** A failed next page: a "Try again" pill under the list. */
    private fun drawMoreFailed(canvas: Canvas, c: KeyboardColors) {
        val y = bounds.top + topPad + Masonry.contentHeight(cells) + gap + d.dp(28f) - scrollY
        if (y - d.dp(20f) > bounds.bottom) { retryRect.setEmpty(); return }
        drawRetry(canvas, c, bounds.centerX(), y)
    }

    private fun maybeNeedMore() {
        if (feed.items.isEmpty() || !feed.hasNext || feed.state != MediaFeed.State.IDLE) return
        if (scrollY + bounds.height() * 2f > contentH) host.post { listener?.onNeedMore() }
    }

    // ------------------------------------------------------------------ touch (the host forwards gestures that start in bounds)

    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var dragging = false
    private var pressed = -1
    private var pressedRetry = false

    private fun hit(x: Float, y: Float): Int {
        if (feed.items.isEmpty()) return -1
        for (i in cells.indices) if (cellRect(i, r).contains(x, y)) return i
        return -1
    }

    fun onTouch(e: MotionEvent) {
        val x = e.x
        val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scroller.forceFinished(true)
                velocity?.recycle()
                velocity = VelocityTracker.obtain().also { it.addMovement(e) }
                downX = x; downY = y; lastY = y
                dragging = false
                pressedRetry = !retryRect.isEmpty && retryRect.contains(x, y)
                pressed = if (pressedRetry) -1 else hit(x, y)
                host.invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                if (!dragging && abs(y - downY) > touchSlop) { dragging = true; pressed = -1; pressedRetry = false }
                if (dragging) { scrollY = (scrollY + (lastY - y)).coerceIn(0f, maxScroll); host.invalidate() }
                lastY = y
            }
            MotionEvent.ACTION_UP -> {
                when {
                    dragging -> velocity?.let {
                        it.computeCurrentVelocity(1000)
                        scroller.fling(0, scrollY.toInt(), 0, -it.yVelocity.toInt(), 0, 0, 0, maxScroll.toInt())
                        host.postInvalidateOnAnimation()
                    }
                    pressedRetry && retryRect.contains(x, y) -> { listener?.onFeedback(); listener?.onRetry() }
                    pressed >= 0 && hit(x, y) == pressed -> feed.items.getOrNull(pressed)?.let {
                        listener?.onFeedback()
                        listener?.onMediaTap(it)
                    }
                }
                reset()
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
    }

    private fun reset() {
        if (dragging) onContentChanged?.invoke()
        pressed = -1
        pressedRetry = false
        dragging = false
        velocity?.recycle()
        velocity = null
        host.invalidate()
    }

    /**
     * TalkBack targets: each visible cell (its title, "double-tap to send"; ids [idBase] + index) and, in the error
     * states, the "Try again" button; the message itself while there is nothing to list.
     */
    fun a11yTargets(idBase: Int): List<dev.pboard.ime.view.A11yTarget> {
        val out = ArrayList<dev.pboard.ime.view.A11yTarget>()
        val noun = if (kind == MediaKind.GIF) "GIF" else "Sticker"
        if (feed.items.isNotEmpty() && cells.size == feed.items.size) {
            for (i in cells.indices) {
                val rr = RectF(cellRect(i, r))
                if (rr.bottom < bounds.top || rr.top > bounds.bottom) continue
                rr.intersect(bounds)
                val m = feed.items[i]
                val desc = m.title.takeIf { it.isNotBlank() }?.let { if (it.contains(noun, ignoreCase = true)) it else "$it, $noun" } ?: noun
                out += dev.pboard.ime.view.A11yTarget(idBase + i, desc, rr, clickLabel = "send") { listener?.onMediaTap(m) }
            }
        } else {
            val msg = when {
                feed.state == MediaFeed.State.OFFLINE -> "$OFFLINE_TITLE. $OFFLINE_BODY"
                feed.state == MediaFeed.State.ERROR -> "$ERROR_TITLE. $ERROR_BODY"
                feed.state == MediaFeed.State.LOADING -> "Loading"
                feed.isExhaustedEmpty -> emptyText
                else -> null
            }
            val bottom = if (retryRect.isEmpty) bounds.bottom else retryRect.top
            if (msg != null) out += dev.pboard.ime.view.A11yTarget(idBase - 2, msg,
                RectF(bounds.left, bounds.top, bounds.right, bottom), className = android.widget.TextView::class.java.name)
        }
        if (!retryRect.isEmpty && (feed.state == MediaFeed.State.ERROR || feed.state == MediaFeed.State.OFFLINE)) {
            out += dev.pboard.ime.view.A11yTarget(idBase - 1, "Try again", RectF(retryRect)) { listener?.onRetry() }
        }
        return out
    }

    /** Accessibility scroll by a page; false at the end. */
    fun scrollPage(dir: Int): Boolean {
        val to = (scrollY + dir * bounds.height() * 0.8f).coerceIn(0f, maxScroll)
        if (to == scrollY) return false
        scrollY = to
        host.invalidate()
        onContentChanged?.invoke()
        return true
    }

    /** Index of the item under ([x], [y]) for accessibility, or -1. */
    fun itemAt(x: Float, y: Float) = hit(x, y)

    /** Stops every animation (panel closing). */
    fun stopAll() {
        for (u in visibleUrls) (loader.get(u) as? AnimatedImageDrawable)?.stop()
        visibleUrls.clear()
    }

    private companion object {
        const val OFFLINE_TITLE = "You're offline"
        const val OFFLINE_BODY = "Connect to the internet to search GIFs and stickers"
        const val ERROR_TITLE = "Couldn't load"
        const val ERROR_BODY = "Something went wrong. Check your connection and try again."
    }
}
