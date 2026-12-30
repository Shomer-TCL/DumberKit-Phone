package com.shomer.phone.theme

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.AbsListView
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ScrollingView
import androidx.core.view.WindowCompat
import androidx.core.widget.TextViewCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager.widget.ViewPager
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputLayout
import com.shomer.phone.R
import org.fossify.commons.activities.BaseSplashActivity
import org.fossify.commons.activities.CustomizationActivity
import org.fossify.commons.adapters.MyRecyclerViewAdapter
import org.fossify.commons.adapters.MyRecyclerViewListAdapter
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.getContrastColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.helpers.ACCENT_COLOR
import org.fossify.commons.helpers.BACKGROUND_COLOR
import org.fossify.commons.helpers.IS_SYSTEM_THEME_ENABLED
import org.fossify.commons.helpers.PREFS_KEY
import org.fossify.commons.helpers.PRIMARY_COLOR
import org.fossify.commons.helpers.TEXT_COLOR
import org.fossify.commons.helpers.letterBackgroundColors
import org.fossify.commons.views.MyAppCompatCheckbox
import org.fossify.commons.views.MyCompatRadioButton
import org.fossify.commons.views.MyMaterialSwitch
import org.fossify.commons.views.MySeekBar
import org.fossify.commons.views.MyTextInputLayout
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/*
 * The Shomer looks. "Follow system" (the default) stores no colors at all: Commons then takes default_*_color from
 * shomer_colors.xml, which has a light bluish white set in values and the dark slate in values-night. A theme picked by hand
 * is stored as before and always wins; the night mode of the screens then follows how dark that theme is.
 *
 * The same file is used by Contacts, Phone, Calculator and Clock.
 */

/** The colors of one look, worked out from the theme in use. */
class ShomerLook(val page: Int, val text: Int, val accent: Int, lightFocus: Int) {
    val dark = page.getContrastColor() == Color.WHITE

    /** The page is one of the two Shomer pages (whatever accent color was picked with it). */
    val shomer = page == LIGHT_PAGE || page == DARK_PAGE
    val light = page == LIGHT_PAGE
    private val shomerAccent = shomer && accent == (if (light) LIGHT_ACCENT else DARK_ACCENT)

    val card = if (light) 0xFFF1F7FD.toInt() else if (shomer) 0xFF161B22.toInt() else page
    val focusFill = if (shomerAccent) (if (light) lightFocus else 0xFF1E2A3C.toInt()) else ColorUtils.blendARGB(page, accent, 0.19f)
    val focusFillSelected = if (shomerAccent) (if (light) ColorUtils.blendARGB(lightFocus, accent, 0.15f) else 0xFF2B4268.toInt()) else ColorUtils.blendARGB(page, accent, 0.34f)
    val focusText = if (shomerAccent) (if (light) 0xFF0A2540.toInt() else Color.WHITE) else text

    /** Accent-colored lettering that also has to be read on a focused row (search matches). */
    val match = if (shomerAccent) (if (light) 0xFF164A98.toInt() else 0xFF5C9DFF.toInt()) else accent
    val hint = if (light) 0xFF56657A.toInt() else ColorUtils.setAlphaComponent(text, 0x80)
    val dim = if (light) 0xFF4C5B70.toInt() else ColorUtils.setAlphaComponent(text, 0x99)

    /** Chips, tiles and switch tracks: a blue of the page's own family in light, not the grey that faded lettering gives. */
    val chip = if (light) 0xFFD5E3F2.toInt() else ColorUtils.setAlphaComponent(text, 0x1F)
    val bar = if (light) 0xFFCFDFF0.toInt() else if (shomer) 0xFF161B22.toInt() else page
    val barText = if (light) 0xFF14202E.toInt() else if (shomer) 0xFFF2F4F7.toInt() else text

    fun sameAs(other: ShomerLook) = page == other.page && text == other.text && accent == other.accent

    companion object {
        const val LIGHT_PAGE = 0xFFE2ECF7.toInt()
        const val LIGHT_TEXT = 0xFF14202E.toInt()
        const val LIGHT_ACCENT = 0xFF1B57B0.toInt()
        const val DARK_PAGE = 0xFF0B0E13.toInt()
        const val DARK_TEXT = 0xFFF2F4F7.toInt()
        const val DARK_ACCENT = 0xFF3D8BFF.toInt()
    }
}

/** The light focus fill has its one place in shomer_theme.xml, the menu rows take it from there too. */
fun Context.shomerLook(): ShomerLook {
    val lightFocus = ContextCompat.getColor(this, R.color.shomer_light_focus)
    // the white themes keep their real accent apart, their primary color is the page itself
    return baseConfig.run { ShomerLook(backgroundColor, textColor, getProperPrimaryColor(), lightFocus) }
}

/** A screen kept open while the look changes can color what [ShomerTheme] can't know about. */
interface ShomerRecolored {
    fun onShomerLookChanged()
}

object ShomerTheme {
    private const val CHECKED = "shomer_follow_system_checked"
    private val main = Handler(Looper.getMainLooper())
    private val looks = WeakHashMap<Activity, ShomerLook>()
    private val started = LinkedHashSet<Activity>()

    /** Call once from the App's onCreate, before any screen, and after the app's own old settings were moved over. */
    fun install(app: Application, keepIconColor: Boolean = true) {
        followSystemUnlessPicked(app)
        dropFollowedColors(app)
        applyNightMode(app)

        // the circles behind initials let the page shine through: on the light one the white letters would fade
        for (i in letterBackgroundColors.indices) letterBackgroundColors[i] = letterBackgroundColors[i] or 0xFF000000

        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                dropFollowedColors(activity)
            }

            // runs inside the screen's own super.onCreate(): after Commons set the theme, before anything is inflated
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity is BaseSplashActivity) return
                dropFollowedColors(activity)
                looks[activity] = activity.shomerLook()
                applyOverlay(activity)
                // before the screen sets up its themes
                if (activity is CustomizationActivity) activity.addShomerThemes(keepIconColor)
            }

            override fun onActivityStarted(activity: Activity) {
                started.add(activity)
                if (activity is BaseSplashActivity) return
                ShomerFocus.attach(activity)
                watchLook(activity)
            }

            override fun onActivityResumed(activity: Activity) {
                applyOverlay(activity)
                main.post {
                    checkLook(activity, true)
                    colorBarIcons(activity)
                    ShomerFocus.refresh()
                }
            }

            override fun onActivityPaused(activity: Activity) {
                // the theme screen has just stored what was picked; the screen under it comes back next
                if (activity is CustomizationActivity) {
                    dropFollowedColors(activity)
                    if (activity.isFinishing) applyNightMode(app)
                }
            }

            override fun onActivityStopped(activity: Activity) {
                started.remove(activity)
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {
                looks.remove(activity)
            }
        })
    }

    /** A screen that is kept open hears of the phone's new look through its views, after its own colors have changed. */
    private fun watchLook(activity: Activity) {
        val decor = activity.window.decorView as? ViewGroup ?: return
        if (decor.findViewById<View>(R.id.shomer_look_watch) != null) return
        val watch = object : View(activity) {
            override fun onConfigurationChanged(newConfig: Configuration?) {
                main.post { if (activity in started) checkLook(activity, false) }
            }
        }
        watch.id = R.id.shomer_look_watch
        watch.visibility = View.GONE
        decor.addView(watch, ViewGroup.LayoutParams(0, 0))
    }

    /** Dark icons in the phone's own bars on the light page; a colored top bar keeps what it asked for. */
    private fun colorBarIcons(activity: Activity) {
        if (activity.isDestroyed || activity is CustomizationActivity || activity is BaseSplashActivity) return
        val look = activity.shomerLook()
        if (look.shomer) WindowCompat.getInsetsController(activity.window, activity.window.decorView).isAppearanceLightNavigationBars = !look.dark
    }

    /** Nothing picked so far (nothing stored, or just the old dark default itself) means Follow system from now on. */
    private fun followSystemUnlessPicked(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_KEY, Context.MODE_PRIVATE)
        if (prefs.getBoolean(CHECKED, false)) return
        fun unpicked(key: String, default: Int) = !prefs.contains(key) || prefs.getInt(key, 0) == default
        val untouched = unpicked(BACKGROUND_COLOR, ShomerLook.DARK_PAGE) && unpicked(TEXT_COLOR, ShomerLook.DARK_TEXT) &&
            unpicked(PRIMARY_COLOR, ShomerLook.DARK_ACCENT)
        val editor = prefs.edit().putBoolean(CHECKED, true)
        if (untouched) editor.putBoolean(IS_SYSTEM_THEME_ENABLED, true)
        editor.apply()
    }

    /**
     * Commons stores the colors it showed even while following the system, which would freeze them. A picked accent
     * color stays; only the default blues and leftovers of the plain themes go.
     */
    fun dropFollowedColors(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_KEY, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(IS_SYSTEM_THEME_ENABLED, false)) return
        val plain = setOf(
            ShomerLook.LIGHT_ACCENT, ShomerLook.DARK_ACCENT, Color.WHITE, Color.BLACK,
            ContextCompat.getColor(context, org.fossify.commons.R.color.color_primary)
        )
        val stale = listOf(TEXT_COLOR, BACKGROUND_COLOR).filter { prefs.contains(it) } +
            listOf(PRIMARY_COLOR, ACCENT_COLOR).filter { prefs.contains(it) && prefs.getInt(it, 0) in plain }
        if (stale.isEmpty()) return
        prefs.edit().apply { stale.forEach { remove(it) } }.apply()
    }

    fun applyNightMode(context: Context) {
        val config = context.baseConfig
        val mode = when {
            config.isSystemThemeEnabled -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            config.backgroundColor.getContrastColor() == Color.WHITE -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_NO
        }
        if (AppCompatDelegate.getDefaultNightMode() != mode) AppCompatDelegate.setDefaultNightMode(mode)
    }

    /** Commons' styles are all built on the dark Material theme: lay the Shomer colors over it on the Shomer pages. */
    fun applyOverlay(activity: Activity) {
        if (activity is CustomizationActivity && activity.looksPicked()) return
        val look = activity.shomerLook()
        if (!look.shomer) return
        activity.theme.applyStyle(if (look.light) R.style.ThemeOverlay_Shomer_Light else R.style.ThemeOverlay_Shomer_Dark, true)
        when (look.accent) {
            ShomerLook.LIGHT_ACCENT -> activity.theme.applyStyle(R.style.ThemeOverlay_Shomer_AccentLight, true)
            ShomerLook.DARK_ACCENT -> activity.theme.applyStyle(R.style.ThemeOverlay_Shomer_AccentDark, true)
        }
    }

    // the theme screen shows a theme that isn't stored yet
    private fun Activity.looksPicked() = (window.peekDecorView()?.background as? ColorDrawable)?.let { it.color != baseConfig.backgroundColor } ?: false

    private fun handlesNightItself(activity: Activity) = try {
        activity.packageManager.getActivityInfo(activity.componentName, 0).configChanges and
            android.content.pm.ActivityInfo.CONFIG_UI_MODE != 0
    } catch (ignored: Exception) {
        false
    }

    private fun checkLook(activity: Activity, resumed: Boolean) {
        if (activity.isDestroyed || activity.isFinishing || activity is CustomizationActivity) return
        val old = looks[activity] ?: return
        val new = activity.shomerLook()
        if (old.sameAs(new)) return
        if (handlesNightItself(activity)) {
            looks[activity] = new
            recolor(activity, old, new)
        } else if (resumed) {
            // when only the phone's setting changed Android opens these screens anew by itself, this is for a picked theme
            activity.recreate()
        }
    }

    /** Changes the colors of an open screen and its dialogs where they stand: nothing typed, playing or ringing is touched. */
    private fun recolor(activity: Activity, old: ShomerLook, new: ShomerLook) {
        applyOverlay(activity)
        ShomerFocus.release()
        val change = Recolor(old, new)
        val decor = activity.window.decorView
        (listOf(decor) + otherWindows().filter { it.belongsTo(activity) }).forEach { change.view(it) }
        activity.window.statusBarColor = change.map(activity.window.statusBarColor)
        val bars = WindowCompat.getInsetsController(activity.window, decor)
        bars.isAppearanceLightStatusBars = !new.dark
        bars.isAppearanceLightNavigationBars = !new.dark
        (activity as? ShomerRecolored)?.onShomerLookChanged()
        ShomerFocus.refresh()
    }

    private fun View.belongsTo(activity: Activity): Boolean {
        var context: Context? = context
        while (context is android.content.ContextWrapper) {
            if (context === activity) return true
            context = context.baseContext
        }
        return false
    }

    /** Dialogs and pop-ups of this app. */
    fun otherWindows(): List<View> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
        return WindowInspector.getGlobalWindowViews().filter {
            (it.layoutParams as? WindowManager.LayoutParams)?.type != WindowManager.LayoutParams.TYPE_BASE_APPLICATION
        }
    }
}

/** Old look to new look, color by color: whatever isn't a color of the look (photos, call green…) stays. */
private class Recolor(old: ShomerLook, private val new: ShomerLook) {
    private val exact = linkedMapOf(
        old.accent to new.accent, old.match to new.match, old.focusFill to new.focusFill, old.focusText to new.focusText,
        old.bar to new.bar, old.card to new.card, old.hint to new.hint, old.dim to new.dim, old.text to new.text, old.page to new.page
    ).filterKeys { it != Color.WHITE || old.text == Color.WHITE } // white on the accent color is white in both looks
    private val opaque = mapOf(
        (old.accent and RGB) to new.accent, (old.text and RGB) to new.text, (old.page and RGB) to new.page,
        (old.dim and RGB) to new.dim, (old.hint and RGB) to new.hint
    )

    fun map(color: Int): Int = exact[color] ?: opaque[color and RGB]?.takeIf { Color.alpha(color) != 0 }
        ?.let { (it and RGB) or (color and RGB.inv()) } ?: color

    private fun map(list: ColorStateList): ColorStateList {
        val color = list.defaultColor
        return if (map(color) == color) list else ColorStateList.valueOf(map(color))
    }

    private fun tint(image: Drawable?) {
        val filter = image?.colorFilter ?: return
        filterColor(filter)?.let { image.mutate().colorFilter = PorterDuffColorFilter(it, PorterDuff.Mode.SRC_IN) }
    }

    // a filter can't be asked for its color, but it can be compared
    private fun filterColor(filter: ColorFilter): Int? = exact.keys.plus(filterAlphas).plus(ticks.keys).firstOrNull {
        filter == PorterDuffColorFilter(it, PorterDuff.Mode.SRC_IN) || filter == PorterDuffColorFilter(it, PorterDuff.Mode.SRC_ATOP)
    }?.let { ticks[it] ?: map(it) }

    // the green tick and the red cross have a shade of their own in each look
    private val ticks: Map<Int, Int> = if (old.light == new.light) emptyMap() else mapOf(0xFF43A047 to 0xFF17652C, 0xFFE53935 to 0xFFAE231B).entries
        .associate { (dark, light) -> if (new.light) dark.toInt() to light.toInt() else light.toInt() to dark.toInt() }

    private val filterAlphas = listOf(old.text, old.accent).flatMap { color ->
        listOf(0xFF, 0x1A, 0x40, 0x80, 0xBF).map { ColorUtils.setAlphaComponent(color, it) }
    }

    /** An open menu took its card and rows from the old theme. */
    private fun menu(view: View) {
        if (view is AbsListView) {
            view.setSelector(if (new.light) R.drawable.shomer_menu_row_light else R.drawable.shomer_menu_row_dark)
        } else if (view.background != null && view.javaClass.simpleName == "PopupBackgroundView") {
            view.setBackgroundResource(if (new.light) R.drawable.shomer_menu_light else R.drawable.shomer_menu_dark)
        }
        if (view is TextView) {
            view.setTextColor(ContextCompat.getColorStateList(view.context, if (new.light) R.color.shomer_menu_text_light else R.color.shomer_menu_text_dark))
        } else if (view is ViewGroup) {
            for (i in 0 until view.childCount) menu(view.getChildAt(i))
        }
    }

    private fun hasMenu(view: View): Boolean = view is AbsListView || view is ViewGroup && (0 until view.childCount).any { hasMenu(view.getChildAt(it)) }

    fun view(view: View) {
        if (new.shomer && view.javaClass.simpleName == "PopupDecorView" && hasMenu(view)) return menu(view)
        if (view.id == R.id.dpad_softkey_bar) {
            view.setBackgroundColor(new.bar)
            (view as? ViewGroup)?.let { bar -> for (i in 0 until bar.childCount) (bar.getChildAt(i) as? TextView)?.setTextColor(new.barText) }
            return
        }
        when (val background = view.background) {
            is ColorDrawable -> if (map(background.color) != background.color) view.setBackgroundColor(map(background.color))
            else -> tint(background)
        }
        when (view) {
            is MyMaterialSwitch -> view.setColors(new.text, new.accent, new.page)
            is MyAppCompatCheckbox -> view.setColors(new.text, new.accent, new.page)
            is MyCompatRadioButton -> view.setColors(new.text, new.accent, new.page)
            is MySeekBar -> view.setColors(new.text, new.accent, new.page)
            is ImageView -> {
                view.colorFilter?.let { filter -> filterColor(filter)?.let { view.colorFilter = PorterDuffColorFilter(it, PorterDuff.Mode.SRC_IN) } }
                view.imageTintList?.let { view.imageTintList = map(it) }
                tint(view.drawable)
            }
            is TextView -> {
                view.setTextColor(map(view.textColors))
                view.hintTextColors?.let { view.setHintTextColor(map(it)) }
                view.linkTextColors?.let { view.setLinkTextColor(map(it)) }
                view.compoundDrawables.forEach { tint(it) }
                TextViewCompat.getCompoundDrawableTintList(view)?.let { TextViewCompat.setCompoundDrawableTintList(view, map(it)) }
            }
            is MyTextInputLayout -> view.setColors(new.text, new.accent, new.page)
            is RecyclerView -> {
                val row = view.focusedChild?.let { view.getChildAdapterPosition(it) } ?: RecyclerView.NO_POSITION
                (view.adapter as? MyRecyclerViewAdapter)?.apply {
                    updatePrimaryColor()
                    updateBackgroundColor(new.page)
                    updateTextColor(new.text)
                }
                (view.adapter as? MyRecyclerViewListAdapter<*>)?.apply {
                    updatePrimaryColor()
                    updateBackgroundColor(new.page)
                    updateTextColor(new.text)
                    notifyItemRangeChanged(0, itemCount)
                }
                view.recycledViewPool.clear()
                // the rows are filled in again: the focus stays on the same one
                if (row != RecyclerView.NO_POSITION) view.post {
                    if (view.focusedChild == null) view.findViewHolderForAdapterPosition(row)?.itemView?.requestFocus()
                }
            }
        }
        if (view is ViewGroup) for (i in 0 until view.childCount) view(view.getChildAt(i))
    }

    private companion object {
        const val RGB = 0x00FFFFFF
    }
}

/** Ring of the focused item. It looks its colors up when it draws, so it is right after the look changed too. */
open class ShomerRing(private val context: Context, private val oval: Boolean = false) : Drawable() {
    private val density = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (2 * density).toInt().coerceAtLeast(2).toFloat()
    }
    private val box = RectF()

    override fun draw(canvas: Canvas) {
        if (android.R.attr.state_focused !in state && !always) return
        val look = context.shomerLook()
        paint.color = if (oval) look.text else look.accent.takeIf { ColorUtils.calculateContrast(it, look.focusFill) >= 1.5 } ?: look.text
        box.set(bounds)
        box.inset(paint.strokeWidth / 2, paint.strokeWidth / 2)
        if (oval) canvas.drawOval(box, paint) else canvas.drawRoundRect(box, 6 * density, 6 * density, paint)
    }

    open val always = false
    override fun isStateful() = true
    override fun onStateChange(state: IntArray): Boolean {
        invalidateSelf()
        return true
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Fill behind the focused item; takes the place (and the size and padding) of its own background. */
private class ShomerFill(private val context: Context, val original: Drawable?) : Drawable() {
    private val radius = 6 * context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    override fun draw(canvas: Canvas) {
        val look = context.shomerLook()
        val selected = android.R.attr.state_selected in state || android.R.attr.state_activated in state || android.R.attr.state_pressed in state
        paint.color = if (selected) look.focusFillSelected else look.focusFill
        box.set(bounds)
        canvas.drawRoundRect(box, radius, radius, paint)
    }

    override fun isStateful() = true
    override fun onStateChange(state: IntArray): Boolean {
        invalidateSelf()
        return true
    }

    override fun getMinimumWidth() = original?.minimumWidth ?: 0
    override fun getMinimumHeight() = original?.minimumHeight ?: 0
    override fun getPadding(padding: Rect) = original?.getPadding(padding) ?: false
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/**
 * The focused item of every screen, dialog and pop-up: solid fill behind it, ring around it, and all its lettering in
 * the focus text color. Its own colors come back when the focus moves on. A view tagged [keepOwn] brings its own frame.
 */
object ShomerFocus {
    private val WHITE_ICON = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
    // each window root holds its painter, so both go together
    private val painters = ArrayList<WeakReference<Painter>>()
    private val main = Handler(Looper.getMainLooper())

    fun keepOwn(view: View) = view.setTag(R.id.shomer_own_focus, true)

    fun attach(activity: Activity) {
        val decor = activity.window.decorView
        if (attachRoot(decor)) {
            val look = object : Runnable {
                override fun run() {
                    if (activity.isDestroyed || decor.hasWindowFocus() || !decor.isAttachedToWindow) return
                    ShomerTheme.otherWindows().forEach { root ->
                        if (attachRoot(root)) dressDialog(root)
                    }
                    main.postDelayed(this, 120)
                }
            }
            decor.viewTreeObserver.addOnWindowFocusChangeListener { focused ->
                main.removeCallbacks(look)
                if (!focused) main.post(look)
            }
        }
    }

    /** Also for windows the app puts up itself. */
    fun attachRoot(root: View): Boolean {
        if (root.getTag(R.id.shomer_painter) != null) return false
        val painter = Painter(root)
        root.setTag(R.id.shomer_painter, painter)
        painters.removeAll { it.get() == null }
        painters.add(WeakReference(painter))
        return true
    }

    // Commons' dialogs are painted in the page color: the Shomer pages have a card color for them
    private fun dressDialog(root: View) {
        val look = root.context.shomerLook()
        if (!look.shomer || root.javaClass.simpleName != "DecorView") return
        val background = root.background ?: return
        if (background.colorFilter == PorterDuffColorFilter(look.page, PorterDuff.Mode.SRC_IN)) {
            background.mutate().colorFilter = PorterDuffColorFilter(look.card, PorterDuff.Mode.SRC_IN)
        }
    }

    fun release() = painters.mapNotNull { it.get() }.forEach { it.release() }

    fun refresh() = painters.mapNotNull { it.get() }.forEach { it.refresh() }

    private class Painter(private val root: View) : ViewTreeObserver.OnGlobalFocusChangeListener, ViewTreeObserver.OnPreDrawListener,
        ViewTreeObserver.OnGlobalLayoutListener {
        private var current: View? = null
        private var undo: (() -> Unit)? = null
        private var keepFill: (() -> Unit)? = null
        private val texts = LinkedHashMap<TextView, ColorStateList>()
        private val icons = LinkedHashMap<ImageView, ColorFilter>()
        private val faded = LinkedHashMap<TextView, Float>()
        private var focusColors: ColorStateList? = null
        private var focusIcon: ColorFilter? = null

        init {
            root.viewTreeObserver.addOnGlobalFocusChangeListener(this)
            root.viewTreeObserver.addOnPreDrawListener(this)
            root.viewTreeObserver.addOnGlobalLayoutListener(this)
            root.post { refresh() }
        }

        override fun onGlobalFocusChanged(oldFocus: View?, newFocus: View?) = show(newFocus)

        override fun onGlobalLayout() {
            val look = root.context.shomerLook()
            if (look.shomer) tidy(root, look)
        }

        override fun onPreDraw(): Boolean {
            if (current?.isFocused == false || current?.isAttachedToWindow == false) release()
            if (current == null) show(root.findFocus())
            current?.let {
                keepFill?.invoke()
                letter(it, it, it.context.shomerLook())
            }
            return true
        }

        fun refresh() {
            release()
            onGlobalLayout()
            show(root.findFocus())
            root.invalidate()
        }

        private fun show(view: View?) {
            if (view === current) return
            release()
            if (view == null || !view.isAttachedToWindow) return
            if (!takes(view)) {
                // a scrolled text or list as a whole, or an item with a frame of its own: no grey sheet over it
                view.defaultFocusHighlightEnabled = false
                return
            }
            current = view
            val focusText = view.context.shomerLook().focusText
            focusColors = ColorStateList.valueOf(focusText)
            focusIcon = PorterDuffColorFilter(focusText, PorterDuff.Mode.SRC_IN)
            undo = paint(view)
            letter(view, view, view.context.shomerLook())
        }

        fun release() {
            val view = current ?: return
            current = null
            undo?.invoke()
            undo = null
            keepFill = null
            val ours = focusColors
            texts.forEach { (text, colors) -> if (text.textColors === ours) text.setTextColor(colors) }
            texts.clear()
            icons.forEach { (icon, filter) -> if (icon.colorFilter === focusIcon) icon.colorFilter = filter }
            icons.clear()
            faded.forEach { (text, alpha) -> if (text.alpha == 1f) text.alpha = alpha }
            faded.clear()
            view.invalidate()
        }

        private fun takes(view: View) = view !== root && view !is AbsListView && view !is ScrollView && view !is HorizontalScrollView &&
            view !is ScrollingView && view !is ViewPager && view.getTag(R.id.shomer_own_focus) == null

        private fun paint(view: View): () -> Unit {
            val look = view.context.shomerLook()
            if (view is FloatingActionButton) return ring(view, true)
            if (view is MaterialButton) {
                val tint = view.backgroundTintList
                val stroke = view.strokeColor
                val width = view.strokeWidth
                view.backgroundTintList = ColorStateList.valueOf(look.focusFill)
                view.strokeColor = ColorStateList.valueOf(look.accent)
                view.strokeWidth = (2 * view.resources.displayMetrics.density).toInt()
                return {
                    view.backgroundTintList = tint
                    view.strokeColor = stroke
                    view.strokeWidth = width
                }
            }
            val box = generateSequence(view.parent) { it.parent }.take(3).firstOrNull { it is TextInputLayout } as? TextInputLayout
            if (view is EditText && box != null) {
                val fill = box.boxBackgroundColor
                val label = box.hintTextColor
                val stroke = box.boxStrokeColor
                // Commons tints the whole box in the accent color, which would hide the fill
                val tint = view.backgroundTintList
                view.backgroundTintList = null
                box.boxBackgroundColor = look.focusFill
                box.boxStrokeColor = look.accent
                box.hintTextColor = ColorStateList.valueOf(look.match)
                // the screen may color the box anew while it is being typed in
                keepFill = { if (view.backgroundTintList != null) view.backgroundTintList = null }
                return {
                    box.boxBackgroundColor = fill
                    box.boxStrokeColor = stroke
                    view.backgroundTintList = tint
                    box.hintTextColor = label
                }
            }

            var original = view.background
            var fill = ShomerFill(view.context, original)
            val highlight = view.defaultFocusHighlightEnabled
            // Android would lay its own grey over the fill
            view.defaultFocusHighlightEnabled = false
            view.fillWith(fill)
            // a list that fills its row in again puts the row's own card back while it has the focus
            keepFill = {
                if (view.background !== fill) {
                    original = view.background
                    fill = ShomerFill(view.context, original)
                    view.fillWith(fill)
                }
            }
            val unring = ring(view, false)
            val hints = (view as? TextView)?.hintTextColors
            if (view is EditText) view.setHintTextColor(ColorUtils.blendARGB(look.focusFill, look.focusText, 0.85f))
            return {
                unring()
                view.defaultFocusHighlightEnabled = highlight
                if (view.background === fill) view.fillWith(original)
                if (view is EditText && hints != null) view.setHintTextColor(hints)
            }
        }

        private fun View.fillWith(drawable: Drawable?) {
            val padding = Rect(paddingLeft, paddingTop, paddingRight, paddingBottom)
            background = drawable
            setPadding(padding.left, padding.top, padding.right, padding.bottom)
        }

        private fun ring(view: View, oval: Boolean): () -> Unit {
            val original = view.foreground
            if (original is ShomerRing) return {}
            val ring = object : ShomerRing(view.context, oval) {
                override val always = true
            }
            val shown = if (original == null || original is RippleDrawable) ring else LayerDrawable(arrayOf(original, ring))
            view.foreground = shown
            return { if (view.foreground === shown) view.foreground = original }
        }

        /** All lettering of the focused item, again before each frame: lists fill their rows in while they have the focus. */
        private fun letter(view: View, focused: View, look: ShomerLook) {
            if (view is TextView) {
                val ours = focusColors ?: return
                if (view.textColors !== ours && (view === focused || !isBadge(view))) {
                    texts[view] = view.textColors
                    view.setTextColor(ours)
                }
                // the small second lines are faded: not on the fill
                if (view.isEnabled && view.alpha in 0.35f..0.99f && look.light) {
                    faded[view] = view.alpha
                    view.alpha = 1f
                }
            } else if (view is ImageView) {
                // white icons (top bars) on a light fill
                if (view !is FloatingActionButton && look.light && view.colorFilter == WHITE_ICON) {
                    icons[view] = WHITE_ICON
                    view.colorFilter = focusIcon
                }
            } else if (view is ViewGroup) {
                for (i in 0 until view.childCount) letter(view.getChildAt(i), focused, look)
            }
        }

        // lettering on a filled spot of its own (initials, counters) is read on that, not on the focus fill
        private fun isBadge(view: TextView): Boolean = when (val background = view.background) {
            is GradientDrawable, is LayerDrawable -> true
            is ColorDrawable -> background.alpha > 0x80
            else -> false
        }

        /** Commons fades lettering, hints and switches to half the text color, too faint on the light page (and a little on the dark one). */
        private fun tidy(view: View, look: ShomerLook) {
            if (!look.light) {
                if (view is TextView && view.isEnabled && view.alpha in 0.35f..0.55f) view.alpha = 0.6f
            } else when (view) {
                is MaterialSwitch -> {
                    val off = intArrayOf(-android.R.attr.state_checked)
                    val on = intArrayOf(android.R.attr.state_checked)
                    val line = view.trackDecorationTintList
                    if (line != null && line.getColorForState(off, 0) != look.dim) {
                        view.trackDecorationTintList = ColorStateList(arrayOf(off, on), intArrayOf(look.dim, line.getColorForState(on, look.accent)))
                        view.trackTintList?.let { track ->
                            view.trackTintList = ColorStateList(arrayOf(off, on), intArrayOf(look.chip, track.getColorForState(on, look.accent)))
                        }
                        val thumb = view.thumbTintList
                        view.thumbTintList = ColorStateList(arrayOf(off, on), intArrayOf(look.dim, thumb?.getColorForState(on, Color.WHITE) ?: Color.WHITE))
                    }
                }
                is TextInputLayout -> {
                    val label = view.defaultHintTextColor
                    if (label != null && Color.alpha(label.defaultColor) != 0xFF) view.defaultHintTextColor = ColorStateList.valueOf(look.hint)
                }
                is TextView -> {
                    val hint = view.hintTextColors
                    if (view !== current && hint != null && !view.hint.isNullOrEmpty() && Color.alpha(hint.defaultColor) != 0xFF) view.setHintTextColor(look.hint)
                    if (view.isEnabled && view.alpha in 0.35f..0.74f) view.alpha = 0.88f // thin lettering fades more than its number says
                }
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) tidy(view.getChildAt(i), look)
        }
    }
}
