package dev.pboard.ime.packs

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.ColorInt
import dev.pboard.R
import dev.pboard.ime.theme.Dimens
import dev.pboard.ime.theme.KeyboardColors
import dev.pboard.packs.JobPhase
import dev.pboard.packs.PackCatalog
import dev.pboard.packs.PackDownloader
import dev.pboard.packs.PackRules
import dev.pboard.packs.PackStatus
import dev.pboard.packs.statuses
import dev.pboard.settings.screens.errorText
import dev.pboard.settings.screens.problem
import dev.pboard.settings.screens.summary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The keyboard's "this needs a download" prompt (online build), drawn with real views so TalkBack reads and activates
 * every part. Gboard 18.6 downloads its on-device models in the background and shows progress in a notification
 * ("Downloading voice models"; on mobile data "Waiting for WiFi" with "Download now"); pboard asks first, then shows
 * the same states right where the feature was asked for:
 *
 *  - not downloaded: what it is and its size, **Not now** / **Download**;
 *  - on mobile data: "Download over mobile data?", **Wait for Wi-Fi** / **Download now**;
 *  - downloading: a progress bar with the percentage, **Close** (keep typing; the download goes on) / **Cancel**;
 *  - waiting for Wi-Fi: **Close** / **Download now** (over mobile data);
 *  - failed: the reason (no connection, server, damaged download, storage), **Not now** / **Retry**;
 *  - ready: [onReady] (the caller shows the feature).
 *
 * As a [card] it is a centred dialog over a scrim inside the keyboard window (like the translate language picker);
 * otherwise it fills the keys area of [height] pixels.
 */
@SuppressLint("ViewConstructor")
class PackPromptView(
    context: Context,
    private val d: Dimens,
    private val style: Style,
    private val dl: PackDownloader,
    private val pkg: String,
    private val title: String,
    /** Body text given the formatted size (null while the index is loading). */
    private val text: (String?) -> String,
    private val card: Boolean,
    height: Int,
    private val onReady: () -> Unit,
    /** Not now / Hide / Close / back key / a tap outside the card. */
    private val onClose: () -> Unit,
) : FrameLayout(context) {
    data class Style(
        @ColorInt val background: Int,
        @ColorInt val surface: Int,
        @ColorInt val text: Int,
        @ColorInt val subtext: Int,
        @ColorInt val accent: Int,
        @ColorInt val onAccent: Int,
        @ColorInt val pressed: Int,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var status: PackStatus = PackStatus.Checking
    private var askMetered = false
    private var readyFired = false

    private val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val pad = d.m(63f).toInt()
        setPadding(pad, pad, pad, d.m(42f).toInt())
        if (card) background = GradientDrawable().apply { setColor(style.surface); cornerRadius = d.m(73.5f) }
    }
    private val titleView = label(d.m(60f), style.text, bold = false).apply { gravity = Gravity.CENTER }
    private val bodyView = label(d.m(42f), style.subtext).apply { gravity = Gravity.CENTER }
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(style.accent)
        indeterminateTintList = ColorStateList.valueOf(style.accent)
        progressBackgroundTintList = ColorStateList.valueOf(style.pressed)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val statusView = label(d.m(40f), style.subtext).apply {
        gravity = Gravity.CENTER
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
    private val secondary = button(filled = false)
    private val primary = button(filled = true)

    init {
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
        val gap = d.m(26f).toInt()
        panel.addView(titleView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(bodyView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
        panel.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = gap * 2 })
        panel.addView(statusView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = gap / 2 })
        buttons.addView(secondary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, d.m(126f).toInt()))
        buttons.addView(primary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, d.m(126f).toInt()).apply { marginStart = gap })
        panel.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = gap * 2 })
        if (card) {
            setBackgroundColor(SCRIM)
            val w = minOf(d.m(898f).toInt(), resources.displayMetrics.widthPixels - d.m(84f).toInt())
            addView(panel, LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        } else {
            setBackgroundColor(style.background)
            minimumHeight = height
            addView(panel, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        titleView.text = title
        render()
    }

    private val fixedHeight = if (card) 0 else height

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (fixedHeight > 0) super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(fixedHeight, MeasureSpec.EXACTLY))
        else super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        dl.refresh()
        scope.launch {
            dl.statuses(context, listOf(pkg)).collect { m ->
                status = m[pkg] ?: PackStatus.Checking
                if (status !is PackStatus.NotDownloaded) askMetered = false
                render()
            }
        }
        requestFocus()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        scope.cancel()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        // a tap on the scrim outside the card closes it
        if (card && e.actionMasked == MotionEvent.ACTION_UP &&
            (e.x < panel.left || e.x > panel.right || e.y < panel.top || e.y > panel.bottom)) onClose()
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) onClose()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun size(b: Long) = Formatter.formatShortFileSize(context, b)

    private fun render() {
        val s = status
        val c = context
        progress.visibility = GONE
        statusView.visibility = GONE
        bodyView.visibility = VISIBLE
        primary.visibility = VISIBLE
        var heading = title
        when {
            s is PackStatus.Installed -> {
                if (!readyFired) { readyFired = true; post(onReady) }
                return
            }
            askMetered && s is PackStatus.NotDownloaded -> {
                titleView.text = c.getString(R.string.pack_metered_title)
                bodyView.text = c.getString(R.string.pack_metered_text, PackCatalog.title(c, pkg), size(s.info.sizeBytes))
                set(secondary, c.getString(R.string.pack_action_wait_wifi)) { start(allowMetered = false) }
                set(primary, c.getString(R.string.pack_action_download_now)) { start(allowMetered = true) }
                return
            }
            s is PackStatus.Checking -> {
                bodyView.text = text(null)
                progress.visibility = VISIBLE
                progress.isIndeterminate = true
                set(secondary, c.getString(R.string.pack_action_not_now), onClose)
                primary.visibility = GONE
            }
            s is PackStatus.NotDownloaded -> {
                bodyView.text = text(size(s.info.sizeBytes))
                set(secondary, c.getString(R.string.pack_action_not_now), onClose)
                set(primary, c.getString(R.string.pack_action_download)) { download() }
            }
            s is PackStatus.Active -> {
                // title, bar, state and buttons only: the description would push the buttons out of the keys area
                bodyView.visibility = GONE
                heading = PackCatalog.title(c, pkg) // the question is answered
                progress.visibility = VISIBLE
                val p = s.job.percent
                progress.isIndeterminate = !(p >= 0 && s.job.phase == JobPhase.DOWNLOADING)
                if (!progress.isIndeterminate) progress.progress = p
                statusView.visibility = VISIBLE
                statusView.text = summary(c, pkg, s) + if (s.job.phase == JobPhase.INSTALLING) "" else "\n" + c.getString(R.string.pack_prompt_keep_typing)
                set(secondary, c.getString(R.string.pack_action_close), onClose)
                when (s.job.phase) {
                    JobPhase.INSTALLING -> primary.visibility = GONE
                    // as Gboard's "Waiting for WiFi" notification: go ahead over mobile data
                    JobPhase.WAITING_FOR_WIFI -> set(primary, c.getString(R.string.pack_action_download_now)) { start(allowMetered = true) }
                    else -> set(primary, c.getString(R.string.pack_action_cancel)) { dl.cancel(pkg) }
                }
            }
            s is PackStatus.Failed -> {
                bodyView.text = errorText(c, s.error, s.info?.sizeBytes)
                set(secondary, c.getString(R.string.pack_action_not_now), onClose)
                set(primary, c.getString(R.string.pack_action_retry)) { if (s.info == null) dl.refresh(force = true) else download() }
            }
            s is PackStatus.Unavailable -> {
                bodyView.text = problem(c, s)
                set(secondary, c.getString(R.string.pack_action_close), onClose)
                primary.visibility = GONE
            }
        }
        titleView.text = heading
    }

    private fun download() {
        dl.dismiss(pkg)
        when (PackRules.canStart(dl.network())) {
            PackRules.Start.ASK_METERED -> { askMetered = true; render() }
            else -> start(allowMetered = false) // without a connection this records the error shown with Retry
        }
    }

    private fun start(allowMetered: Boolean) {
        askMetered = false
        dl.start(pkg, allowMetered)
        render()
    }

    private fun label(size: Float, @ColorInt color: Int, bold: Boolean = false) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        setTextColor(color)
        typeface = Typeface.create(Typeface.DEFAULT, if (bold) 500 else 400, false)
    }

    private fun button(filled: Boolean) = label(d.m(40f), if (filled) style.onAccent else style.accent).apply {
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
    }

    private fun set(b: TextView, label: String, action: () -> Unit) {
        b.visibility = VISIBLE
        b.text = label
        b.contentDescription = label
        b.setOnClickListener { action() }
    }

    companion object {
        /** 32 % black, as behind the language picker. */
        const val SCRIM = 0x52000000

        /** Keyboard colours: the panel on the keyboard background, the accent as the voice panel's listening mic. */
        fun keyboardStyle(k: KeyboardColors) = Style(
            background = k.background, surface = k.popupBackground, text = k.keyLabel,
            subtext = (k.keyLabel and 0x00FFFFFF) or 0xC0000000.toInt(),
            accent = k.primary, onAccent = k.popupSelectedLabel, pressed = k.keyPressed,
        )
    }
}
