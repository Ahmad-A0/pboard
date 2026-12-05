package dev.pboard.ime.emoji

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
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
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

interface EmoticonPanelListener {
    fun onEmoticon(text: String)
    fun onEmoticonClose()
    fun onEmoticonFeedback() {}
}

/**
 * The emoticon (":-)") panel, Gboard 18.6 layout measured on the 392.7 dp phone at 420 dpi: the expression panels'
 * frame (keyboard height + 124 dp on surface_container_low); header with the back chip, a recents tab (clock) and one
 * text tab per category (16 dp labels, the current one on a primary_fixed_dim pill), the tabs scrolling sideways; one
 * category per page (tapping a tab switches the page, there is no sideways paging) in a 4-column grid of text faces
 * (63.2 dp rows, 20 dp text shrunk to fit long kaomoji) that scrolls vertically; the shared [ExpressionBar]. A tap
 * types the face and keeps the panel open. The panel opens on recents when there are any, else on the first category.
 */
@SuppressLint("ViewConstructor")
class EmoticonPanelView(
    context: Context,
    private val d: Dimens,
    private val colors: KeyboardColors,
    private val bar: ExpressionBar,
    private val categories: List<EmoticonCategory>,
    recents: List<String>,
) : View(context) {
    var listener: EmoticonPanelListener? = null

    private val headerH = d.barHeight
    private val bottomH = bar.height
    private val contentH = d.barHeight + d.bodyHeight() + d.dp(124f) - headerH - bottomH
    private val contentTop get() = headerH
    private val contentBottom get() = headerH + contentH

    // Grid: 4 columns 5 dp from the edges, cells 10 dp apart (tap areas = cells), 63.2 dp rows.
    private val columns = 4
    private val side = d.m(13f)
    private val gap = d.m(26f)
    private val rowH = d.m(166f)
    private val maxText = d.dp(20f)
    private val pitch get() = (width - 2 * side + gap) / columns

    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Page 0 = recents, then the categories. */
    private val pages: List<List<String>> = listOf(recents) + categories.map { it.items }
    private var page = if (recents.isNotEmpty()) 0 else 1
    private var scrollY = 0f
    private val scroller = OverScroller(context)
    private var velocity: VelocityTracker? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val handler = Handler(Looper.getMainLooper())

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }

    // ------------------------------------------------------------------ accessibility

    private val a11y: dev.pboard.ime.view.PanelAccessibility by lazy {
        dev.pboard.ime.view.PanelAccessibility(this, ::a11yTargets) { dir ->
            val to = (scrollY + dir * contentH * 0.8f).coerceIn(0f, maxScroll)
            (to != scrollY).also { if (it) { scrollY = to; invalidate(); a11yChanged() } }
        }
    }

    private fun a11yChanged() = a11y.changed()

    override fun getAccessibilityNodeProvider(): android.view.accessibility.AccessibilityNodeProvider = a11y

    override fun dispatchHoverEvent(event: MotionEvent): Boolean = a11y.onHover(event) || super.dispatchHoverEvent(event)

    private fun a11yTargets(): List<dev.pboard.ime.view.A11yTarget> {
        val out = ArrayList<dev.pboard.ime.view.A11yTarget>()
        out += dev.pboard.ime.view.A11yTarget(100, "Hide emoticons",
            RectF(backCx - chipR, headerCy - chipR, backCx + chipR, headerCy + chipR)) { listener?.onEmoticonClose() }
        for ((i, e) in tabEdges.withIndex()) {
            val name = if (i == 0) "Recently used emoticons" else categories[i - 1].title
            val r = RectF(maxOf(e.first - tabScroll, tabsClip), headerCy - tabH / 2f, e.second - tabScroll, headerCy + tabH / 2f)
            if (r.width() > 1f) out += dev.pboard.ime.view.A11yTarget(200 + i, name, r, selected = i == page) { selectPage(i) }
        }
        val list = items
        if (list.isEmpty()) {
            out += dev.pboard.ime.view.A11yTarget(999, "You haven't used any emoticons yet",
                RectF(0f, contentTop, width.toFloat(), contentBottom), className = android.widget.TextView::class.java.name)
        }
        val p = pitch
        for (i in list.indices) {
            val top = contentTop + (i / columns) * rowH - scrollY
            if (top + rowH < contentTop) continue
            if (top > contentBottom) break
            val left = side + (i % columns) * p
            val r = RectF(left, maxOf(top, contentTop), left + p - gap, minOf(top + rowH, contentBottom))
            val s = list[i]
            out += dev.pboard.ime.view.A11yTarget(1000 + i, EmoticonData.spoken(s), r, clickLabel = "insert") { listener?.onEmoticon(s) }
        }
        out += bar.a11yTargets(contentBottom, width)
        return out
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (headerH + contentH + bottomH).toInt())
    }

    private val items get() = pages[page]
    private val maxScroll get() = max(0f, ceil(items.size / columns.toFloat()) * rowH - contentH)

    // ------------------------------------------------------------------ header geometry

    private val backCx get() = d.dp(25.3f)
    private val headerCy get() = d.barCenterY
    private val chipR get() = d.dp(17.1f)
    private val tabsClip get() = d.m(131f)
    private val tabH get() = d.m(88f)
    private val tabPad get() = d.dp(8f)
    private var tabScroll = 0f

    /** Left / right edge of every tab before scrolling (tab 0 = the recents clock). */
    private val tabEdges: List<Pair<Float, Float>> by lazy {
        text.textSize = d.dp(16f)
        text.typeface = Typeface.DEFAULT
        val out = ArrayList<Pair<Float, Float>>()
        var x = tabsClip
        out += x to x + tabH
        x += tabH + d.m(11f)
        for (c in categories) {
            val w = text.measureText(c.title) + 2 * tabPad
            out += x to x + w
            x += w + d.m(3f)
        }
        out
    }
    private val maxTabScroll get() = max(0f, (tabEdges.lastOrNull()?.second ?: 0f) + d.m(8f) - width)

    private fun revealTab(i: Int) {
        val (l, r) = tabEdges[i]
        if (r - tabScroll > width) tabScroll = r - width + d.m(8f)
        if (l - tabScroll < tabsClip) tabScroll = l - tabsClip
        tabScroll = tabScroll.coerceIn(0f, maxTabScroll)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { if (w > 0) revealTab(page) }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(canvas: Canvas) {
        val c = colors
        if (scroller.computeScrollOffset()) {
            scrollY = scroller.currY.toFloat().coerceIn(0f, maxScroll)
            postInvalidateOnAnimation()
        }
        val panel = c.emojiBackground ?: c.surfaceLowest ?: c.key
        fill.color = panel
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        drawGrid(canvas, c)
        drawHeader(canvas, c, panel)
        bar.draw(canvas, c, contentBottom, width)
    }

    private fun drawHeader(canvas: Canvas, c: KeyboardColors, panel: Int) {
        fill.color = panel
        canvas.drawRect(0f, 0f, width.toFloat(), headerH, fill)
        val chip = c.emojiChip ?: c.key
        fill.color = if (pressedHeader == PRESS_BACK) KeyboardTheme.blend(chip, c.keyLabel, 0.1f) else chip
        canvas.drawCircle(backCx, headerCy, chipR, fill)
        fill.color = c.hintLabel
        Icons.draw(canvas, Symbols.ARROW_BACK, d.barIconBox, backCx, headerCy, fill)
        canvas.save()
        canvas.clipRect(tabsClip, 0f, width.toFloat(), headerH)
        text.textSize = d.dp(16f)
        text.typeface = Typeface.DEFAULT
        text.textAlign = Paint.Align.CENTER
        val subtle = c.emojiSubtle ?: c.hintLabel
        for ((i, e) in tabEdges.withIndex()) {
            val l = e.first - tabScroll
            val r = e.second - tabScroll
            if (r < tabsClip || l > width) continue
            val sel = i == page
            if (sel) {
                fill.color = c.emojiSelected ?: KeyboardTheme.blend(c.background, c.primary, 0.18f)
                canvas.drawRoundRect(l, headerCy - tabH / 2f, r, headerCy + tabH / 2f, tabH / 2f, tabH / 2f, fill)
            }
            val ink = if (sel) c.emojiSelectedIcon ?: c.primary else subtle
            if (i == 0) {
                fill.color = ink
                Icons.draw(canvas, Symbols.RECENT, d.dp(18.3f), (l + r) / 2f, headerCy, fill)
            } else {
                text.color = ink
                canvas.drawText(categories[i - 1].title, (l + r) / 2f, headerCy + d.dp(16f) * 0.36f, text)
            }
        }
        canvas.restore()
    }

    private fun drawGrid(canvas: Canvas, c: KeyboardColors) {
        canvas.save()
        canvas.clipRect(0f, contentTop, width.toFloat(), contentBottom)
        val list = items
        if (list.isEmpty()) {
            text.textAlign = Paint.Align.CENTER
            text.typeface = Typeface.DEFAULT
            text.textSize = d.dp(16f)
            text.color = c.hintLabel
            canvas.drawText("You haven't used any emoticons yet", width / 2f, contentTop + contentH / 2f, text)
            canvas.restore()
            return
        }
        text.typeface = Typeface.DEFAULT
        text.textAlign = Paint.Align.CENTER
        val p = pitch
        val cellW = p - gap
        val first = max(0, (scrollY / rowH).toInt() * columns)
        for (i in first until list.size) {
            val row = i / columns
            val top = contentTop + row * rowH - scrollY
            if (top > contentBottom) break
            val left = side + (i % columns) * p
            if (i == pressedIndex) {
                fill.color = c.keyPressed
                val r = RectF(left, top + d.dp(6f), left + cellW, top + rowH - d.dp(6f))
                canvas.drawRoundRect(r, d.dp(12f), d.dp(12f), fill)
            }
            val s = list[i]
            text.textSize = maxText
            val w = text.measureText(s)
            val fit = cellW - d.dp(8f)
            if (w > fit) text.textSize = maxText * fit / w
            text.color = c.keyLabel
            val fm = text.fontMetrics
            canvas.drawText(s, left + cellW / 2f, top + rowH / 2f - (fm.ascent + fm.descent) / 2f, text)
        }
        canvas.restore()
    }

    // ------------------------------------------------------------------ touch

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private var pressedIndex = -1
    private var pressedHeader = -1
    private var barTouch = false

    private fun hitItem(x: Float, y: Float): Int {
        if (y < contentTop || y > contentBottom) return -1
        val row = ((y - contentTop + scrollY) / rowH).toInt()
        val col = ((x - side) / pitch).toInt().coerceIn(0, columns - 1)
        val i = row * columns + col
        return if (i in items.indices) i else -1
    }

    private fun hitTab(x: Float): Int = tabEdges.indexOfFirst { x + tabScroll in it.first..it.second }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.x
        val y = e.y
        if (e.actionMasked == MotionEvent.ACTION_DOWN) barTouch = y > contentBottom
        if (barTouch) {
            if (e.actionMasked != MotionEvent.ACTION_MOVE) { bar.onTouch(e.actionMasked, x, width, handler); invalidate() }
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scroller.forceFinished(true)
                velocity?.recycle()
                velocity = VelocityTracker.obtain().also { it.addMovement(e) }
                downX = x; downY = y; lastX = x; lastY = y
                dragging = false
                pressedIndex = -1
                pressedHeader = -1
                if (y < headerH) {
                    pressedHeader = when {
                        abs(x - backCx) < d.barButtonDiameter / 2f -> PRESS_BACK
                        x >= tabsClip -> hitTab(x).takeIf { it >= 0 } ?: -1
                        else -> -1
                    }
                    if (pressedHeader == PRESS_BACK) listener?.onEmoticonFeedback()
                } else {
                    pressedIndex = hitItem(x, y)
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                if (downY < headerH) {
                    if (downX >= tabsClip && !dragging && abs(x - downX) > touchSlop) { dragging = true; pressedHeader = -1 }
                    if (dragging) { tabScroll = (tabScroll + (lastX - x)).coerceIn(0f, maxTabScroll); invalidate() }
                } else {
                    if (!dragging && abs(y - downY) > touchSlop) { dragging = true; pressedIndex = -1 }
                    if (dragging) { scrollY = (scrollY + (lastY - y)).coerceIn(0f, maxScroll); invalidate() }
                }
                lastX = x; lastY = y
            }
            MotionEvent.ACTION_UP -> {
                when {
                    dragging && downY >= headerH -> velocity?.let {
                        it.computeCurrentVelocity(1000)
                        scroller.fling(0, scrollY.toInt(), 0, -it.yVelocity.toInt(), 0, 0, 0, maxScroll.toInt())
                    }
                    dragging -> {}
                    pressedHeader == PRESS_BACK -> listener?.onEmoticonClose()
                    pressedHeader >= 0 -> {
                        listener?.onEmoticonFeedback()
                        selectPage(pressedHeader)
                    }
                    pressedIndex >= 0 && hitItem(x, y) == pressedIndex -> items.getOrNull(pressedIndex)?.let {
                        listener?.onEmoticonFeedback()
                        listener?.onEmoticon(it)
                    }
                }
                reset()
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }

    private fun selectPage(i: Int) {
        if (i !in pages.indices) return
        page = i
        scroller.forceFinished(true)
        scrollY = 0f
        revealTab(i)
        invalidate()
        a11yChanged()
    }

    private fun reset() {
        pressedIndex = -1
        pressedHeader = -1
        dragging = false
        velocity?.recycle()
        velocity = null
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        handler.removeCallbacksAndMessages(null)
        bar.cancel()
    }

    companion object {
        private const val PRESS_BACK = -2
    }
}
