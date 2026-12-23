package com.shomer.phone.helpers

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.shomer.phone.R

/**
 * Keeps the TCL flip "MenuBar" out of every window of the app, the call screen included.
 *
 * On this ROM each `Activity.setContentView()` adds TCL's own soft-key strip, an `android.widget.MenuBar`
 * (id 0x01020062, full width, gravity bottom), as the last, top-most child of the activity's DecorView. Its labels
 * are filled only by apps that call TCL's private MenuBar API, so for us it is a "dead" strip over the bottom of the
 * window, on top of our own soft-key labels. It reports no insets; immersive flags don't remove it.
 *
 * The fix the other Shomer apps use (Siddur, PureFlip Helper):
 * 1. request TCL's window feature 15 (FEATURE_NO_MENUBAR) before the content is set;
 * 2. call `Activity.removeMenuBar()` after it;
 * 3. a layout-time guard sets any MenuBar that shows up again to GONE.
 * The theme's navigationBarColor is transparent too, so a MenuBar that survives all three is see-through.
 * On any other phone each step is a no-op: an unused feature bit, a missing method, no matching view.
 */
internal object TclMenuBar {
    /** TCL addition to Window: FEATURE_MENUBAR = 14, FEATURE_NO_MENUBAR = 15. */
    const val FEATURE_NO_MENUBAR = 15

    /** com.android.internal.R.id.decor_menu_bar */
    const val MENUBAR_ID = 0x01020062

    /** Wires the three steps into every activity of the app. */
    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) = beforeContent(activity)
            override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) = afterContent(activity)
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) = afterContent(activity)
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /** Before setContentView. */
    fun beforeContent(activity: Activity) {
        try {
            activity.requestWindowFeature(FEATURE_NO_MENUBAR)
        } catch (_: Throwable) {
        }
    }

    /** After setContentView; safe to call again (one layout guard per window). */
    fun afterContent(activity: Activity) {
        try {
            Activity::class.java.getMethod("removeMenuBar").invoke(activity)
        } catch (_: Throwable) {
        }
        hide(activity)
        try {
            val decor = activity.window?.peekDecorView() ?: return
            if (decor.getTag(R.id.tcl_menu_bar_guard) != null) return
            decor.setTag(R.id.tcl_menu_bar_guard, true)
            decor.viewTreeObserver.addOnGlobalLayoutListener(ViewTreeObserver.OnGlobalLayoutListener { hide(activity) })
        } catch (_: Throwable) {
        }
    }

    /** Hides every TCL MenuBar in the window; returns how many were visible. */
    fun hide(activity: Activity): Int {
        val decor = try {
            activity.window?.peekDecorView()
        } catch (_: Throwable) {
            null
        } ?: return 0
        return hideIn(decor)
    }

    private fun hideIn(view: View): Int {
        if (isMenuBar(view)) {
            if (view.visibility == View.GONE) return 0
            view.visibility = View.GONE
            return 1
        }
        var hidden = 0
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) hidden += hideIn(view.getChildAt(i))
        }
        return hidden
    }

    fun isMenuBar(view: View): Boolean {
        var type: Class<*>? = view.javaClass
        while (type != null) {
            if (type.name == "android.widget.MenuBar") return true
            type = type.superclass
        }
        return view.id == MENUBAR_ID && view.javaClass.name.contains("MenuBar")
    }
}
