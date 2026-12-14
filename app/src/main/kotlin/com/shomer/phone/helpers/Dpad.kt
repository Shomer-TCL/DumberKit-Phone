package com.shomer.phone.helpers

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.view.ContextThemeWrapper
import androidx.appcompat.widget.PopupMenu
import androidx.core.widget.NestedScrollView
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.extensions.getColoredMaterialStatusBarColor
import org.fossify.commons.extensions.getContrastColor
import org.fossify.commons.views.MyAppBarLayout
import org.fossify.commons.extensions.getProperBackgroundColor
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.graphics.Rect
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import com.shomer.phone.R

/**
 * Helpers for keypad / D-pad phones (Qin F21, Dumber Mini, Doov R77 Pro…).
 */

/** Clearly visible highlight for the focused item, used as a View foreground. */
fun Context.dpadFocusForeground(): Drawable {
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), dpadHighlight())
        addState(intArrayOf(), ColorDrawable(0))
    }
}

/** The highlight frame itself, also for items marked by the app rather than focused (the history entry on ↑/↓). */
fun Context.dpadHighlight(): Drawable {
    val primary = getProperPrimaryColor()
    val strokeWidth = (2 * resources.displayMetrics.density).toInt().coerceAtLeast(2)
    return GradientDrawable().apply {
        // Shomer modern focus: a lighter blue-tinted fill and a 2dp accent outline
        setColor(ColorUtils.setAlphaComponent(primary, if (isDpadDarkTheme()) 0x30 else 0x38))
        setStroke(strokeWidth, primary)
        cornerRadius = DPAD_CORNER_DP * resources.displayMetrics.density
    }
}

/** Corner radius shared by the focus frame and the list cards, so the frame sits exactly on the card's edge. */
const val DPAD_CORNER_DP = 12

/**
 * A soft rounded card behind a list row (call history, conference): a faint wash of the text color over the
 * background, no state animation, so it leaves no trails while an arrow is held.
 */
fun Context.listCardBackground(): Drawable {
    return GradientDrawable().apply {
        setColor(dpadCardColor())
        cornerRadius = DPAD_CORNER_DP * resources.displayMetrics.density
    }
}

/** Card color: a faint light wash on a dark background, a near-white card on a light one (like paper on a desk). */
fun Context.dpadCardColor(): Int {
    return if (isDpadDarkTheme()) {
        ContextCompat.getColor(this, R.color.shomer_surface)
    } else {
        ColorUtils.setAlphaComponent(Color.WHITE, 0xC0)
    }
}

fun View.applyDpadFocusHighlight() {
    foreground = context.dpadFocusForeground()
    setTag(R.id.dpad_focus_prepared, true)
}

/**
 * Round frame for round items (week days, color circles) when focused: an outer ring in the text color and an inner
 * one in the background color, so it stands out on filled and empty circles alike.
 */
fun View.applyDpadRoundFocusHighlight() {
    val density = resources.displayMetrics.density
    val outer = (3 * density).toInt()
    val ring = LayerDrawable(
        arrayOf(
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke(outer, context.getProperTextColor())
            },
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke((2 * density).toInt(), context.getProperBackgroundColor())
            }
        )
    ).apply { setLayerInset(1, outer, outer, outer, outer) }

    foreground = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), ring)
        addState(intArrayOf(), ColorDrawable(0))
    }
    setTag(R.id.dpad_focus_prepared, true)
}

fun RecyclerView.focusedAdapterPosition(): Int {
    val focused = findFocus() ?: return RecyclerView.NO_POSITION
    val item = findContainingItemView(focused) ?: return RecyclerView.NO_POSITION
    return getChildAdapterPosition(item)
}

/**
 * Focuses the given row. If it needs layout first, the request is bound to the
 * original list/adapter, data, focus and window rather than a bare row number.
 */
fun RecyclerView.focusItem(
    position: Int = RecyclerView.NO_POSITION,
    waitForLayout: Boolean = false,
    scroll: RecyclerView.(Int) -> Unit = { scrollToPosition(it) },
    onFinished: () -> Unit = {}
): Boolean {
    rootView.cancelDpadFocusRetry()
    val originalAdapter = adapter ?: return false
    val count = originalAdapter.itemCount
    if (count == 0 || visibility != View.VISIBLE) return false

    val target = if (position in 0 until count) position else {
        (layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition()?.takeIf { it in 0 until count } ?: 0
    }

    val alreadyLaidOut = findViewHolderForAdapterPosition(target)
    if (!waitForLayout && alreadyLaidOut != null && canUseDpadList(visibleBounds = true)) {
        val focused = alreadyLaidOut.itemView.requestFocusFromTouch()
        onFinished()
        return focused
    }

    val retry = DpadFocusRetry(this, originalAdapter, target, onFinished)
    rootView.setTag(R.id.dpad_focus_retry, retry)
    retry.start(scroll)
    return true
}

internal fun View.cancelDpadFocusRetry() {
    (rootView.getTag(R.id.dpad_focus_retry) as? DpadFocusRetry)?.finish()
}

private fun RecyclerView.canUseDpadList(visibleBounds: Boolean = false): Boolean {
    if (!isAttachedToWindow || !isShown || (visibleBounds && !getGlobalVisibleRect(Rect()))) return false
    var ancestor = parent
    while (ancestor is ViewGroup) {
        if (ancestor.descendantFocusability == ViewGroup.FOCUS_BLOCK_DESCENDANTS) return false
        ancestor = ancestor.parent
    }
    return true
}

private class DpadFocusRetry(
    private val list: RecyclerView,
    private val originalAdapter: RecyclerView.Adapter<*>,
    private val position: Int,
    private val onFinished: () -> Unit
) {
    private val root = list.rootView
    private val tree = root.viewTreeObserver
    private val state = FocusRetryState(originalAdapter, currentItemId())
    private var remaining = 20
    private var finished = false
    private val attempt = Runnable { tryFocus() }

    private fun currentItemId(): Long? = if (originalAdapter.hasStableIds() && position in 0 until originalAdapter.itemCount) {
        originalAdapter.getItemId(position)
    } else null

    private val adapterObserver = object : RecyclerView.AdapterDataObserver() {
        override fun onChanged() = finish()
        override fun onItemRangeChanged(positionStart: Int, itemCount: Int) = finish()
        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = finish()
        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = finish()
        override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) = finish()
    }
    private val attachObserver = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) = finish()
    }
    private val focusObserver = ViewTreeObserver.OnGlobalFocusChangeListener { old, new ->
        val restoredByLayout = new != null && (new === list || list.findContainingItemView(new) != null) &&
            (list.isComputingLayout || list.isLayoutRequested)
        // Ignore a recycled/restored child during our own layout, not focus entering another surface.
        if (new != null && old !== new && !restoredByLayout) finish()
    }
    private val touchObserver = object : RecyclerView.SimpleOnItemTouchListener() {
        override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) list.post { finish() }
            return false
        }
    }
    private val windowObserver = ViewTreeObserver.OnWindowFocusChangeListener {
        state.windowFocusChanged(it)
        if (!state.canContinue(list.adapter, currentItemId(), true)) finish()
    }

    fun start(scroll: RecyclerView.(Int) -> Unit) {
        state.windowFocusChanged(list.hasWindowFocus())
        originalAdapter.registerAdapterDataObserver(adapterObserver)
        list.addOnAttachStateChangeListener(attachObserver)
        list.addOnItemTouchListener(touchObserver)
        tree.addOnGlobalFocusChangeListener(focusObserver)
        tree.addOnWindowFocusChangeListener(windowObserver)
        list.scroll(position)
        if (!finished) list.post(attempt)
    }

    private fun tryFocus() {
        if (!state.canContinue(list.adapter, currentItemId(), list.canUseDpadList() &&
                position in 0 until originalAdapter.itemCount)) {
            finish()
            return
        }
        val holder = list.findViewHolderForAdapterPosition(position)
        if (holder != null && list.canUseDpadList(visibleBounds = true) && state.mayRequestFocus(list.hasWindowFocus())) {
            // Detach our observers before our own focus change. Restore the temporary anchor afterwards.
            finish(restore = false)
            holder.itemView.requestFocusFromTouch()
            onFinished()
        } else if (remaining-- > 0) {
            list.postDelayed(attempt, 50L)
        } else {
            finish()
        }
    }

    fun finish(restore: Boolean = true) {
        if (finished) return
        finished = true
        state.invalidate()
        list.removeCallbacks(attempt)
        originalAdapter.unregisterAdapterDataObserver(adapterObserver)
        list.removeOnAttachStateChangeListener(attachObserver)
        list.removeOnItemTouchListener(touchObserver)
        if (tree.isAlive) {
            tree.removeOnGlobalFocusChangeListener(focusObserver)
            tree.removeOnWindowFocusChangeListener(windowObserver)
        }
        if (root.getTag(R.id.dpad_focus_retry) === this) root.setTag(R.id.dpad_focus_retry, null)
        if (restore) onFinished()
    }
}

/** Light or dark theme for popups/dialogs, following the app's background color (or Material You). */
fun Context.isDpadDarkTheme(): Boolean = getProperBackgroundColor().getContrastColor() == Color.WHITE

/** The answer / Save green: darker on a light screen, so it reads there too. */
fun Context.dpadSaveGreen(): Int =
    ContextCompat.getColor(this, if (isDpadDarkTheme()) R.color.dpad_save_green else R.color.port_save_green_on_light)

/** The hang up / Cancel red: darker on a light screen, so it reads there too. */
fun Context.dpadCancelRed(): Int =
    ContextCompat.getColor(this, if (isDpadDarkTheme()) R.color.dpad_cancel_red else R.color.port_cancel_red_on_light)

/**
 * The status bar (time, battery, signal) always shows, in [color], with dark icons on a light color and light icons on
 * a dark one, so the time can be read on every screen, during a call too.
 */
fun Activity.showStatusBar(color: Int) {
    window.statusBarColor = color
    WindowInsetsControllerCompat(window, window.decorView).apply {
        show(WindowInsetsCompat.Type.statusBars())
        isAppearanceLightStatusBars = color.getContrastColor() != Color.WHITE
    }
}

fun Context.dpadPopupTheme(): Int = if (isDpadDarkTheme()) R.style.DpadPopupOverlay_Dark else R.style.DpadPopupOverlay_Light

/** A popup menu matching the app's light/dark colors (the plain one is always dark). */
fun Context.dpadPopupMenu(anchor: View) = PopupMenu(ContextThemeWrapper(this, dpadPopupTheme()), anchor)

/**
 * Top bar for keypad phones: always filled with the colored top bar color (instead of turning colored only when
 * scrolled), 40dp high with a smaller title, and no back arrow (the phone has a Back key).
 */
fun BaseSimpleActivity.dpadCompactTopBar(appBar: MyAppBarLayout, scrollingView: NestedScrollView?) {
    scrollingView?.setOnScrollChangeListener(null as NestedScrollView.OnScrollChangeListener?)
    appBar.toolbar?.apply {
        navigationIcon = null
        layoutParams = layoutParams.apply { height = resources.getDimensionPixelSize(R.dimen.dpad_toolbar_height) }
        minimumHeight = 0
        setTitleTextAppearance(context, R.style.DpadTopBarTitle)
    }
    updateTopBarColors(appBar, getColoredMaterialStatusBarColor())
}

/**
 * One-line text fields in dialogs keep the up/down arrows for the text cursor, so the focus never got to the rows or
 * buttons below them: move the focus with up/down instead (left/right still move the cursor).
 */
fun View.moveFocusOnUpDown() {
    setOnKeyListener { view, keyCode, event ->
        val direction = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            else -> return@setOnKeyListener false
        }
        val next = view.focusSearch(direction) ?: if (direction == View.FOCUS_DOWN) {
            (view.rootView as? android.view.ViewGroup)?.let { root ->
                android.view.FocusFinder.getInstance().findNextFocus(root, view, View.FOCUS_FORWARD)
            }
        } else null
        if (next == null || next == view) {
            return@setOnKeyListener false
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            next.requestFocus()
        }
        true
    }
}
