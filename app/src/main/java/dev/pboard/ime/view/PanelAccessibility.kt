package dev.pboard.ime.view

import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider

/**
 * One thing TalkBack can focus in a drawn panel: a button, tab, grid cell or row. [id] must stay the same for the
 * same thing while the panel shows it (e.g. a grid index plus a base). [selected] marks the current tab; [clickLabel]
 * finishes TalkBack's "double-tap to ..." hint.
 */
class A11yTarget(
    val id: Int,
    val desc: CharSequence,
    val rect: RectF,
    val className: String = android.widget.Button::class.java.name,
    val selected: Boolean? = null,
    val enabled: Boolean = true,
    val clickLabel: String? = null,
    val onClick: (() -> Unit)? = null,
)

/**
 * TalkBack for the panels drawn in one View (GIF, sticker, emoticon, media search): each [A11yTarget] becomes a virtual
 * node (explore by touch focuses it, double-tap activates it), and [scroll] (+1 / -1 page) backs the host's scroll
 * actions. The host returns this from getAccessibilityNodeProvider, forwards hover events to [onHover] and calls
 * [changed] when its content changes.
 */
class PanelAccessibility(
    private val host: View,
    private val targets: () -> List<A11yTarget>,
    private val scroll: ((Int) -> Boolean)? = null,
) : AccessibilityNodeProvider() {
    private val am = host.context.getSystemService(AccessibilityManager::class.java)
    private var focused = View.NO_ID
    private var hovered = View.NO_ID

    private val enabled get() = am?.isEnabled == true

    private fun visible(): List<A11yTarget> {
        val w = host.width.toFloat()
        val h = host.height.toFloat()
        return targets().filter { it.rect.right > 0 && it.rect.left < w && it.rect.bottom > 0 && it.rect.top < h && !it.rect.isEmpty }
    }

    override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? {
        if (id == HOST_VIEW_ID) {
            val info = AccessibilityNodeInfo.obtain(host)
            host.onInitializeAccessibilityNodeInfo(info)
            for (t in visible()) info.addChild(host, t.id)
            if (scroll != null) {
                info.isScrollable = true
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            }
            return info
        }
        val t = visible().firstOrNull { it.id == id } ?: return null
        val r = Rect().also { t.rect.roundOut(it) }
        r.intersect(0, 0, host.width, host.height)
        val info = AccessibilityNodeInfo.obtain(host, id)
        info.packageName = host.context.packageName
        info.className = t.className
        info.contentDescription = t.desc
        info.setParent(host)
        info.setBoundsInParent(r)
        val loc = IntArray(2).also { host.getLocationOnScreen(it) }
        info.setBoundsInScreen(Rect(r).apply { offset(loc[0], loc[1]) })
        info.isEnabled = t.enabled
        info.isVisibleToUser = true
        info.isFocusable = true
        info.isAccessibilityFocused = focused == id
        t.selected?.let { info.isCheckable = false; info.isSelected = it }
        if (t.onClick != null && t.enabled) {
            info.isClickable = true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, t.clickLabel))
        }
        info.addAction(
            if (focused == id) AccessibilityNodeInfo.AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS
            else AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS,
        )
        return info
    }

    override fun performAction(id: Int, action: Int, arguments: Bundle?): Boolean {
        if (id == HOST_VIEW_ID) {
            when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> return scroll?.invoke(1) ?: false
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> return scroll?.invoke(-1) ?: false
            }
            return host.performAccessibilityAction(action, arguments)
        }
        val t = visible().firstOrNull { it.id == id } ?: return false
        return when (action) {
            AccessibilityNodeInfo.ACTION_CLICK -> {
                if (!t.enabled || t.onClick == null) return false
                t.onClick.invoke()
                send(id, AccessibilityEvent.TYPE_VIEW_CLICKED)
                true
            }
            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                if (focused == id) return false
                if (focused != View.NO_ID) send(focused, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                focused = id
                host.invalidate()
                send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                true
            }
            AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                if (focused != id) return false
                focused = View.NO_ID
                send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                true
            }
            else -> false
        }
    }

    /** Explore by touch: focuses the target under the finger. Returns true when handled. */
    fun onHover(e: MotionEvent): Boolean {
        if (!enabled || am?.isTouchExplorationEnabled != true) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                val t = visible().lastOrNull { it.rect.contains(e.x, e.y) }
                val id = t?.id ?: View.NO_ID
                if (id != hovered) {
                    if (hovered != View.NO_ID) send(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
                    hovered = id
                    if (id != View.NO_ID) {
                        send(id, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
                        performAction(id, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
                    }
                }
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                if (hovered != View.NO_ID) send(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
                hovered = View.NO_ID
            }
        }
        return true
    }

    /** The panel's content changed (new page, tab, query). */
    fun changed() {
        if (!enabled) return
        val e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        e.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
        host.onInitializeAccessibilityEvent(e)
        host.parent?.requestSendAccessibilityEvent(host, e)
    }

    private fun send(id: Int, type: Int) {
        if (!enabled) return
        val t = targets().firstOrNull { it.id == id }
        val e = AccessibilityEvent.obtain(type)
        e.packageName = host.context.packageName
        e.className = t?.className ?: host.javaClass.name
        t?.desc?.let { e.contentDescription = it }
        e.setSource(host, id)
        host.parent?.requestSendAccessibilityEvent(host, e)
    }
}
