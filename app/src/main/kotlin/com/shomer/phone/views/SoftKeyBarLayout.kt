package com.shomer.phone.views

import android.content.Context
import android.util.AttributeSet
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import android.widget.TextView
import com.shomer.phone.theme.shomerLook

/** The softkey labels' bar: always in the bar colors of the look in use, whatever else recolors the screen around it. */
class SoftKeyBarLayout @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    LinearLayout(context, attrs), ViewTreeObserver.OnPreDrawListener {

    private var painted = 0

    init {
        paint()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(this)
        super.onDetachedFromWindow()
    }

    override fun onPreDraw(): Boolean {
        paint()
        return true
    }

    private fun paint() {
        val look = context.shomerLook()
        if (painted != look.bar) {
            painted = look.bar
            setBackgroundColor(look.bar)
        }
        for (i in 0 until childCount) {
            val label = getChildAt(i) as? TextView ?: continue
            if (label.currentTextColor != look.barText) label.setTextColor(look.barText)
        }
    }
}
