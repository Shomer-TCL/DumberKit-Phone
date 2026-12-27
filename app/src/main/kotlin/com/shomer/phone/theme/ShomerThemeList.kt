package com.shomer.phone.theme

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import com.shomer.phone.R
import org.fossify.commons.activities.CustomizationActivity
import org.fossify.commons.models.MyTheme

/*
 * The theme list of Commons' color screen: "Follow system", "Shomer Light" and "Shomer Dark" come first, all of
 * Commons' own themes follow as they were.
 *
 * Commons' themes (light, dark, white…) each come with their own launcher icon color: picking one of them turns the
 * icon green, and a theme is only recognized again (instead of "Custom") while the icon has that color. The Shomer
 * themes always, and the others with keepIcon, take over the icon's current color, so the icon keeps the one picked.
 */

private const val FOLLOW_SYSTEM = 7 // Commons' own number for it
private const val SHOMER_LIGHT = 8
private const val SHOMER_DARK = 9

/** Called before the screen sets up its themes, while Commons' own theme list is still empty. */
@SuppressLint("DiscouragedPrivateApi")
internal fun CustomizationActivity.addShomerThemes(keepIcon: Boolean) {
    try {
        val themesField = CustomizationActivity::class.java.getDeclaredField("predefinedThemes").apply { isAccessible = true }
        val iconField = CustomizationActivity::class.java.getDeclaredField("curAppIconColor").apply { isAccessible = true }
        themesField.set(this, ShomerThemes(this, keepIcon) { iconField.getInt(this) })
    } catch (ignored: Exception) {
        // not reachable in this Commons version: only its own themes
    }
}

private class ShomerThemes(context: Context, private val keepIcon: Boolean, private val currentIconColor: () -> Int) :
    LinkedHashMap<Int, MyTheme>() {
    private val iconColors = context.resources.getIntArray(org.fossify.commons.R.array.md_app_icon_colors)
    private val iconColorIds = context.resources.obtainTypedArray(org.fossify.commons.R.array.md_app_icon_colors).let { array ->
        IntArray(array.length()) { array.getResourceId(it, 0) }.also { array.recycle() }
    }

    /** The color resource of the icon's current color, if it's one of the selectable icon colors. */
    private fun iconColorId(): Int? = iconColorIds.getOrNull(iconColors.indexOf(currentIconColor()))?.takeIf { it != 0 }

    // "Custom" has no colors of its own (all 0), it's left alone
    private fun MyTheme.withIcon(key: Int): MyTheme {
        if (appIconColorId == 0 || !keepIcon && key != SHOMER_LIGHT && key != SHOMER_DARK) return this
        val id = iconColorId() ?: return this
        return if (appIconColorId == id) this else copy(appIconColorId = id)
    }

    // the icon color can change while the screen is open, so the themes follow it whenever they are looked at
    private fun followIcon() = keys.toList().forEach { key -> super.get(key)?.let { super.put(key, it.withIcon(key)) } }

    override fun put(key: Int, value: MyTheme): MyTheme? {
        if (key != FOLLOW_SYSTEM) return super.put(key, value.withIcon(key))
        // from Android 12 on Commons follows the wallpaper colors here
        val follow = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) value else MyTheme(
            R.string.shomer_follow_system, org.fossify.commons.R.color.default_text_color, org.fossify.commons.R.color.default_background_color,
            org.fossify.commons.R.color.default_primary_color, value.appIconColorId
        )
        val before = super.put(key, follow.withIcon(key))
        val icon = value.appIconColorId
        super.put(SHOMER_LIGHT, MyTheme(R.string.shomer_light, R.color.shomer_light_text, R.color.shomer_light_page, R.color.shomer_light_accent, icon).withIcon(SHOMER_LIGHT))
        super.put(SHOMER_DARK, MyTheme(R.string.shomer_dark, R.color.shomer_dark_text, R.color.shomer_dark_page, R.color.shomer_dark_accent, icon).withIcon(SHOMER_DARK))
        return before
    }

    override fun get(key: Int): MyTheme? {
        followIcon()
        return super.get(key)
    }

    override val entries: MutableSet<MutableMap.MutableEntry<Int, MyTheme>>
        get() {
            followIcon()
            return super.entries
        }
}
