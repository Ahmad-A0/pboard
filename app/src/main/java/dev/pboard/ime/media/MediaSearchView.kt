package dev.pboard.ime.media

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import dev.pboard.ime.theme.Dimens
import dev.pboard.ime.theme.KeyboardColors
import dev.pboard.ime.view.Icons
import dev.pboard.ime.view.Symbols
import kotlin.math.abs

interface MediaSearchListener {
    /** Run the search for [query] (a suggestion row or the search key). */
    fun onMediaSearch(query: String)
    /** The ↙ arrow: put [query] into the search box to keep typing. */
    fun onMediaFill(query: String)
    fun onMediaSearchClose()
    fun onMediaSearchClear()
    fun onMediaSearchFeedback() {}
}

/**
 * GIF / sticker search, shown above the toolbar and letters while the query is typed (Gboard 18.6 layout, measured at
 * 420 dpi): header with the back button and [title]; a white card of three suggestion rows (98 px each, magnifier,
 * the typed prefix in full ink and the completion lighter, a ↙ arrow that copies the suggestion into the box; the
 * best match sits nearest the box) above the search line ("Search KLIPY" hint, caret, clear button). With an empty
 * query the rows offer popular searches.
 */
@SuppressLint("ViewConstructor")
class MediaSearchView(
    context: Context,
    private val d: Dimens,
    private val colors: KeyboardColors,
    private val title: String,
) : View(context) {
    var listener: MediaSearchListener? = null

    private var query = ""

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }
    /** Top to bottom as drawn (the caller passes best first; [show] reverses). */
    private var rows: List<String> = emptyList()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)

    private val headerH = d.m(141f)
    private val backCx = d.m(65.5f)
    private val backCy = d.m(70.5f)
    private val backD = d.m(89f)
    private val cardInset = d.m(21f)
    private val rowH = d.m(98f)
    private val cardTop = headerH
    private val cardBottom = headerH + 4 * rowH - d.m(3f)
    private val viewH = cardBottom + d.m(11f)
    private val cardRadius = d.m(42f)
    private val iconX = d.m(73f)
    private val textX = d.m(143f)
    private val textSize = d.m(47.25f)

    private fun rowCy(i: Int) = cardTop + i * rowH + (rowH - d.m(3f)) / 2f
    private val lineCy get() = rowCy(3)

    /** New query and its suggestions, best first. */
    fun show(query: String, suggestions: List<String>) {
        this.query = query
        rows = suggestions.filter { !it.equals(query, ignoreCase = true) }.take(3).reversed()
        caretShownAt = SystemClock.uptimeMillis()
        invalidate()
        a11y.changed()
    }

    // ------------------------------------------------------------------ accessibility

    private val a11y: dev.pboard.ime.view.PanelAccessibility by lazy { dev.pboard.ime.view.PanelAccessibility(this, ::a11yTargets) }

    override fun getAccessibilityNodeProvider(): android.view.accessibility.AccessibilityNodeProvider = a11y

    override fun dispatchHoverEvent(event: MotionEvent): Boolean = a11y.onHover(event) || super.dispatchHoverEvent(event)

    /** Back, each suggestion (search it) with its fill arrow, the search line ("Search KLIPY" or the query) and clear. */
    private fun a11yTargets(): List<dev.pboard.ime.view.A11yTarget> {
        val out = ArrayList<dev.pboard.ime.view.A11yTarget>()
        out += dev.pboard.ime.view.A11yTarget(1, "Close search", RectF(backCx - backD / 2f, backCy - backD / 2f, backCx + backD / 2f, backCy + backD / 2f)) { listener?.onMediaSearchClose() }
        val split = width - cardInset - d.m(110f)
        val offset = 3 - rows.size
        for ((k, q) in rows.withIndex()) {
            val i = k + offset
            val top = cardTop + i * rowH
            out += dev.pboard.ime.view.A11yTarget(10 + i, q, RectF(cardInset, top, split, top + rowH), clickLabel = "search") { listener?.onMediaSearch(q) }
            out += dev.pboard.ime.view.A11yTarget(20 + i, "Insert $q into search", RectF(split, top, width - cardInset, top + rowH)) { listener?.onMediaFill(q) }
        }
        val top = cardTop + 3 * rowH
        val lineRight = if (query.isNotEmpty()) split else width - cardInset
        out += dev.pboard.ime.view.A11yTarget(30, if (query.isEmpty()) title else "$title: $query",
            RectF(cardInset, top, lineRight, cardBottom), className = android.widget.EditText::class.java.name)
        if (query.isNotEmpty()) out += dev.pboard.ime.view.A11yTarget(2, "Clear search", RectF(split, top, width - cardInset, cardBottom)) { listener?.onMediaSearchClear() }
        return out
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), viewH.toInt())
    }

    private var caretShownAt = 0L

    override fun onDraw(canvas: Canvas) {
        val c = colors
        fill.color = if (pressed == PRESS_BACK) c.barButtonPressed else c.barButton
        canvas.drawCircle(backCx, backCy, backD / 2f, fill)
        fill.color = c.barIcon
        Icons.draw(canvas, Symbols.ARROW_BACK, d.barIconBox, backCx, backCy, fill)
        text.typeface = Typeface.DEFAULT
        text.textSize = d.m(52.5f)
        text.color = c.keyLabel
        text.textAlign = Paint.Align.LEFT
        canvas.drawText(title, d.m(137f), d.m(85f), text)

        val card = RectF(cardInset, cardTop, width - cardInset, cardBottom)
        fill.color = c.key
        canvas.drawRoundRect(card, cardRadius, cardRadius, fill)

        text.textSize = textSize
        val capH = textSize * 0.716f
        // Rows: the empty slots are left blank at the top so the best match stays next to the box.
        val offset = 3 - rows.size
        for (i in 0 until 3) {
            val cy = rowCy(i)
            fill.color = c.divider
            val divLeft = if (i == 2) card.left else textX - d.m(25f)
            canvas.drawRect(divLeft, cy + (rowH - d.m(3f)) / 2f, card.right, cy + (rowH - d.m(3f)) / 2f + d.m(3f), fill)
            val s = rows.getOrNull(i - offset) ?: continue
            if (pressed == PRESS_ROW + i) {
                fill.color = c.keyPressed
                canvas.drawRect(card.left, cy - rowH / 2f + d.m(1.5f), card.right, cy + rowH / 2f - d.m(1.5f), fill)
            }
            fill.color = c.hintLabel
            Icons.draw(canvas, Symbols.SEARCH, d.m(50f), iconX, cy, fill)
            val typed = if (query.isNotEmpty() && s.startsWith(query, ignoreCase = true)) query.length else 0
            text.color = c.keyLabel
            canvas.drawText(s, 0, typed, textX, cy + capH / 2f, text)
            text.color = c.hintLabel
            canvas.drawText(s, typed, s.length, textX + text.measureText(s, 0, typed), cy + capH / 2f, text)
            fill.color = c.hintLabel
            Icons.draw(canvas, Symbols.SOUTH_WEST, d.m(52f), width - cardInset - d.m(51f), cy, fill)
        }

        // Search line
        fill.color = c.keyLabel
        Icons.draw(canvas, Symbols.SEARCH, d.m(56f), iconX, lineCy, fill)
        val baseY = lineCy + capH / 2f
        if (query.isEmpty()) {
            text.color = c.hintLabel
            canvas.drawText(HINT, textX, baseY, text)
        } else {
            text.color = c.keyLabel
            canvas.drawText(query, textX, baseY, text)
        }
        val now = SystemClock.uptimeMillis()
        if (((now - caretShownAt) / 500) % 2 == 0L) {
            val cx = textX + (if (query.isEmpty()) 0f else text.measureText(query)) + d.m(2f)
            fill.color = c.primary
            canvas.drawRect(cx, lineCy - d.m(30f), cx + d.m(5f), lineCy + d.m(30f), fill)
        }
        postInvalidateDelayed(500 - (now - caretShownAt) % 500)
        if (query.isNotEmpty()) {
            val ccx = width - cardInset - d.m(51.5f)
            fill.color = if (pressed == PRESS_CLEAR) c.hintLabel else c.keyLabel
            canvas.drawCircle(ccx, lineCy, d.m(19.5f), fill)
            fill.color = c.key
            Icons.draw(canvas, Symbols.CLOSE, d.m(30f), ccx, lineCy, fill)
        }
    }

    // ------------------------------------------------------------------ touch

    private var pressed = 0

    private fun hit(x: Float, y: Float): Int {
        if (abs(x - backCx) < backD / 2f && abs(y - backCy) < backD / 2f) return PRESS_BACK
        if (y < cardTop || y > cardBottom) return 0
        val i = ((y - cardTop) / rowH).toInt().coerceIn(0, 3)
        if (i == 3) return if (query.isNotEmpty() && x > width - cardInset - d.m(110f)) PRESS_CLEAR else 0
        val offset = 3 - rows.size
        if (i < offset) return 0
        return if (x > width - cardInset - d.m(110f)) PRESS_FILL + i else PRESS_ROW + i
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = hit(e.x, e.y)
                if (pressed != 0) listener?.onMediaSearchFeedback()
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                val p = pressed
                pressed = 0
                if (p != 0 && hit(e.x, e.y) == p) {
                    val offset = 3 - rows.size
                    when {
                        p == PRESS_BACK -> listener?.onMediaSearchClose()
                        p == PRESS_CLEAR -> listener?.onMediaSearchClear()
                        p >= PRESS_FILL -> rows.getOrNull(p - PRESS_FILL - offset)?.let { listener?.onMediaFill(it) }
                        p >= PRESS_ROW -> rows.getOrNull(p - PRESS_ROW - offset)?.let { listener?.onMediaSearch(it) }
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { pressed = 0; invalidate() }
        }
        return true
    }

    companion object {
        const val HINT = "Search KLIPY"
        private const val PRESS_BACK = 1
        private const val PRESS_CLEAR = 2
        private const val PRESS_ROW = 10
        private const val PRESS_FILL = 20
    }
}
