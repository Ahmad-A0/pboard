package dev.pboard.ime.view

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorInt
import dev.pboard.ime.packs.PackPromptView
import dev.pboard.ime.theme.Dimens

/**
 * A question in the keys area before a feature first talks to a server (GIF / sticker search): a title, what is sent
 * where, **Not now** / **Turn on**. Same look as the pack download prompt ([PackPromptView]), real views so TalkBack
 * reads and activates every part; the back key is "Not now".
 */
@SuppressLint("ViewConstructor")
class OptInPromptView(
    context: Context,
    private val d: Dimens,
    private val style: PackPromptView.Style,
    title: String,
    body: String,
    decline: String,
    accept: String,
    private val height: Int,
    private val onAccept: () -> Unit,
    private val onDecline: () -> Unit,
) : FrameLayout(context) {

    init {
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(style.background)
        minimumHeight = height
        val gap = d.m(26f).toInt()
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = d.m(63f).toInt()
            setPadding(pad, pad, pad, d.m(42f).toInt())
        }
        val titleView = label(d.m(60f), style.text).apply { gravity = Gravity.CENTER; text = title }
        val bodyView = label(d.m(42f), style.subtext).apply { gravity = Gravity.CENTER; text = body }
        val buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        buttons.addView(button(decline, filled = false, onDecline), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, d.m(126f).toInt()))
        buttons.addView(button(accept, filled = true, onAccept), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, d.m(126f).toInt()).apply { marginStart = gap })
        panel.addView(titleView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(bodyView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
        panel.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = gap * 2 })
        addView(panel, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestFocus()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) onDecline()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun label(size: Float, @ColorInt color: Int) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        setTextColor(color)
        typeface = Typeface.create(Typeface.DEFAULT, 400, false)
    }

    private fun button(text: String, filled: Boolean, action: () -> Unit) =
        label(d.m(40f), if (filled) style.onAccent else style.accent).apply {
            this.text = text
            contentDescription = text
            typeface = Typeface.create(Typeface.DEFAULT, 500, false)
            gravity = Gravity.CENTER
            val padH = d.m(63f).toInt()
            setPadding(padH, 0, padH, 0)
            minWidth = d.m(240f).toInt()
            isClickable = true
            isFocusable = true
            val shape = GradientDrawable().apply { cornerRadius = d.m(63f); setColor(if (filled) style.accent else 0) }
            val mask = GradientDrawable().apply { cornerRadius = d.m(63f); setColor(0xFFFFFFFF.toInt()) }
            background = RippleDrawable(ColorStateList.valueOf(style.pressed), shape, mask)
            setOnClickListener { action() }
        }
}
