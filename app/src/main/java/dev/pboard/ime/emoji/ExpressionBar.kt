package dev.pboard.ime.emoji

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import dev.pboard.ime.theme.Dimens
import dev.pboard.ime.theme.KeyboardColors
import dev.pboard.ime.theme.KeyboardTheme
import dev.pboard.ime.view.Icons
import dev.pboard.ime.view.Symbols
import kotlin.math.abs

/** The four expression panels behind the bottom bar's tabs, in bar order. */
enum class ExpressionTab { EMOJI, GIF, STICKER, EMOTICON }

/** What the expression panels' bottom bar reports to its panel's listener. */
interface ExpressionBarListener {
    /** ABC: back to the letters. */
    fun onExpressionClose()
    /** An enabled tab other than the current one was tapped. */
    fun onExpressionTab(tab: ExpressionTab) {}
    /** A tab this field cannot use was tapped: the IME says why (Gboard shows "This app does not support images here"). */
    fun onExpressionUnavailable(tab: ExpressionTab) {}
    fun onExpressionDelete()
    /** A key-press haptic (the IME applies the user's vibration settings). */
    fun onExpressionFeedback() {}
}

/**
 * The bottom bar shared by the emoji, GIF, sticker and emoticon panels (Gboard 18.6, measured on the 392.7 dp phone):
 * 48 dp tall; "ABC" at 30.4 dp; four 60.4 x 38.2 dp pills at 97.5 + 65.5 k dp (emoji, GIF, sticker, ":-)" in 20 dp), the
 * current one in primary_fixed_dim with an on_primary_fixed_variant icon; tabs that cannot be used in this field are
 * drawn at 30 % and only say why when tapped; delete at width - 34.7 dp (repeats while held). The owning view draws it with [draw]
 * and forwards touches that start inside it to [onTouch].
 */
class ExpressionBar(private val d: Dimens, private val selected: ExpressionTab, private val enabled: Set<ExpressionTab>) {
    val height = d.dp(48f)
    var listener: ExpressionBarListener? = null

    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = android.graphics.Rect()
    private val chipR get() = d.dp(17.1f)

    /** Slots: 0 = ABC, 1..4 = the tabs in [ExpressionTab] order, 5 = delete. */
    private fun slotX(i: Int, width: Int) = when (i) {
        0 -> d.dp(30.4f)
        5 -> width - d.dp(34.7f)
        else -> d.dp(97.5f) + (i - 1) * d.dp(65.5f)
    }

    private var pressed = -1
    /** Slot of a tab this field cannot use, while a tap on it is in progress (not drawn pressed). */
    private var pressedOff = -1

    fun isEnabled(tab: ExpressionTab) = tab == selected || tab in enabled

    fun draw(canvas: Canvas, c: KeyboardColors, top: Float, width: Int) {
        fill.color = c.emojiBackground ?: c.surfaceLowest ?: c.key
        canvas.drawRect(0f, top, width.toFloat(), top + height, fill)
        val cy = top + height / 2f
        val chip = c.emojiChip ?: c.key
        text.typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        text.letterSpacing = 0f
        text.textAlign = Paint.Align.CENTER
        text.textSize = d.functionTextSize
        text.color = c.hintLabel
        if (pressed == 0) { fill.color = chip; canvas.drawCircle(slotX(0, width), cy, chipR * 1.2f, fill) }
        canvas.drawText("ABC", slotX(0, width), cy + d.functionTextSize * 0.711f / 2f, text)
        val pw = d.dp(30.2f)
        val ph = d.dp(19.1f)
        val disabled = KeyboardTheme.blend(chip, c.hintLabel, 0.3f)
        for (tab in ExpressionTab.entries) {
            val i = tab.ordinal + 1
            val x = slotX(i, width)
            val isSel = tab == selected
            fill.color = when {
                isSel -> c.emojiSelected ?: c.primary
                pressed == i && isEnabled(tab) -> KeyboardTheme.blend(chip, c.keyLabel, 0.1f)
                else -> chip
            }
            canvas.drawRoundRect(x - pw, cy - ph, x + pw, cy + ph, ph, ph, fill)
            val ink = when {
                isSel -> c.emojiSelectedIcon ?: c.popupSelectedLabel
                isEnabled(tab) -> c.hintLabel
                else -> disabled
            }
            fill.color = ink
            // GIF, sticker and delete boxes/offsets measured against Gboard 18.6 (tools/icons/score.py).
            when (tab) {
                ExpressionTab.EMOJI -> Icons.draw(canvas, Symbols.EMOJI, d.barIconBox, x, cy, fill)
                ExpressionTab.GIF -> Icons.draw(canvas, Symbols.GIF_BAR, d.m(107f), x, cy + d.m(0.6f), fill)
                ExpressionTab.STICKER -> Icons.draw(canvas, Symbols.STICKER, d.m(72.6f), x - d.m(0.5f), cy, fill)
                ExpressionTab.EMOTICON -> {
                    // 20 dp, centred on its ink (the parenthesis), like Gboard's.
                    text.textSize = d.dp(20f)
                    text.color = ink
                    text.getTextBounds(":-)", 0, 3, bounds)
                    canvas.drawText(":-)", x, cy - bounds.exactCenterY(), text)
                }
            }
        }
        if (pressed == 5) { fill.color = chip; canvas.drawCircle(slotX(5, width), cy, chipR * 1.2f, fill) }
        fill.color = c.hintLabel
        Icons.draw(canvas, Symbols.BACKSPACE, d.iconDeleteBox, slotX(5, width) - d.m(0.6f), cy + d.m(1f), fill)
    }

    private fun hit(x: Float, width: Int): Int = (0..5).minByOrNull { abs(slotX(it, width) - x) } ?: -1

    /**
     * Touch inside the bar (the caller checks the y range on ACTION_DOWN and keeps sending the gesture here).
     * Returns true when the view needs a redraw.
     */
    fun onTouch(action: Int, x: Float, width: Int, handler: android.os.Handler): Boolean {
        this.handler = handler
        when (action) {
            android.view.MotionEvent.ACTION_DOWN -> {
                pressed = hit(x, width)
                val tab = ExpressionTab.entries.getOrNull(pressed - 1)
                if (tab != null && !isEnabled(tab)) { pressedOff = pressed; pressed = -1; return false }
                if (pressed == 5) {
                    listener?.onExpressionDelete()
                    handler.postDelayed(deleteRepeat, 400)
                }
                if (pressed >= 0) listener?.onExpressionFeedback()
            }
            android.view.MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(deleteRepeat)
                val p = pressed
                pressed = -1
                val off = pressedOff
                pressedOff = -1
                if (off in 1..4 && hit(x, width) == off) listener?.onExpressionUnavailable(ExpressionTab.entries[off - 1])
                when {
                    p == 0 -> listener?.onExpressionClose()
                    p in 1..4 -> {
                        val tab = ExpressionTab.entries[p - 1]
                        if (tab != selected && isEnabled(tab)) listener?.onExpressionTab(tab)
                    }
                }
            }
            android.view.MotionEvent.ACTION_CANCEL -> { handler.removeCallbacks(deleteRepeat); pressed = -1; pressedOff = -1 }
        }
        return true
    }

    private var handler: android.os.Handler? = null
    private val deleteRepeat: Runnable = object : Runnable {
        override fun run() {
            listener?.onExpressionDelete()
            handler?.postDelayed(this, 50)
        }
    }

    fun cancel() { handler?.removeCallbacks(deleteRepeat); pressed = -1; pressedOff = -1 }

    /**
     * TalkBack targets (ids [idBase]..+5) for the bar drawn at [top]: Gboard's names ("Letter keyboard", "Emoji",
     * "GIFs", "Stickers", "Emoticons", "Delete"); a tab this field cannot use says why and is disabled.
     */
    fun a11yTargets(top: Float, width: Int, idBase: Int = 1): List<dev.pboard.ime.view.A11yTarget> {
        val half = d.dp(32f)
        fun r(x: Float) = android.graphics.RectF(x - half, top, x + half, top + height)
        val out = ArrayList<dev.pboard.ime.view.A11yTarget>()
        out += dev.pboard.ime.view.A11yTarget(idBase, "Letter keyboard", r(slotX(0, width))) { listener?.onExpressionClose() }
        for (tab in ExpressionTab.entries) {
            val name = when (tab) {
                ExpressionTab.EMOJI -> "Emoji"
                ExpressionTab.GIF -> "GIFs"
                ExpressionTab.STICKER -> "Stickers"
                ExpressionTab.EMOTICON -> "Emoticons"
            }
            val ok = isEnabled(tab)
            val desc = if (ok) name else "$name, not available here"
            out += dev.pboard.ime.view.A11yTarget(idBase + 1 + tab.ordinal, desc, r(slotX(tab.ordinal + 1, width)),
                selected = tab == selected, enabled = ok) { if (tab != selected) listener?.onExpressionTab(tab) }
        }
        out += dev.pboard.ime.view.A11yTarget(idBase + 5, "Delete", r(slotX(5, width))) { listener?.onExpressionDelete() }
        return out
    }
}
