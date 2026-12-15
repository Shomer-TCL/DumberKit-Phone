package com.shomer.phone.dialogs

import android.app.Activity
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.widget.GridLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.views.MyTextView
import com.shomer.phone.R
import com.shomer.phone.helpers.LetterJumpAlphabet
import com.shomer.phone.helpers.LetterPickerInitialFocus
import com.shomer.phone.helpers.LetterPickerKey
import com.shomer.phone.helpers.applyDpadFocusHighlight
import com.shomer.phone.helpers.applyOwnedKeypadWindow

private const val COLUMNS = 7

// keypad digits and their letters, like on the phone keys
private val KEY_LETTERS = mapOf(
    KeyEvent.KEYCODE_2 to "ABC", KeyEvent.KEYCODE_3 to "DEF", KeyEvent.KEYCODE_4 to "GHI", KeyEvent.KEYCODE_5 to "JKL",
    KeyEvent.KEYCODE_6 to "MNO", KeyEvent.KEYCODE_7 to "PQRS", KeyEvent.KEYCODE_8 to "TUV", KeyEvent.KEYCODE_9 to "WXYZ",
    KeyEvent.KEYCODE_0 to LetterJumpAlphabet.OTHER, KeyEvent.KEYCODE_1 to LetterJumpAlphabet.OTHER
)

/**
 * A–Z and any present Hebrew initials for jumping in the contact list. Unavailable Latin letters
 * are greyed out and skipped by the arrows. Digits still cycle their Latin groups (2 = A, B, C…).
 */
class DpadLetterDialog(
    val activity: Activity,
    availableLetters: Set<String>,
    currentLetter: String?,
    val callback: (letter: String) -> Unit
) {
    private var dialog: AlertDialog? = null
    private val cells = LinkedHashMap<String, MyTextView>()
    private var lastDigit = -1
    private val initialFocus = LetterPickerInitialFocus()

    init {
        val letters = LetterJumpAlphabet.cells(availableLetters)
        val textColor = activity.getProperTextColor()
        val cellHeight = activity.resources.getDimensionPixelSize(R.dimen.dpad_letter_cell_height)
        val grid = GridLayout(activity).apply {
            columnCount = COLUMNS
            val padding = activity.resources.getDimensionPixelSize(org.fossify.commons.R.dimen.activity_margin)
            setPadding(padding, padding, padding, padding)
        }

        letters.forEach { letter ->
            val enabled = letter in availableLetters
            val cell = MyTextView(activity).apply {
                text = letter
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTextColor(textColor)
                isFocusable = enabled
                isClickable = enabled
                alpha = if (enabled) 1f else 0.3f
                if (enabled) {
                    applyDpadFocusHighlight()
                    setOnClickListener { select(letter) }
                }
            }

            val params = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                width = 0
                height = cellHeight
            }
            grid.addView(cell, params)
            cells[letter] = cell
        }

        // No buttons: Back or the owned dialog's Left softkey closes the grid.
        val builder = activity.getAlertDialogBuilder()
            .setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && !event.isCanceled) initialFocus.cancel()
                handleDigit(keyCode, event)
            }

        // On a 240×320 display both alphabets can be taller than the dialog; focus scrolls the grid.
        val scroll = ScrollView(activity).apply {
            isFocusable = false
            addView(grid)
        }
        activity.setupDialogStuff(scroll, builder, R.string.dpad_jump_to_letter) { alertDialog ->
            dialog = alertDialog
            alertDialog.applyOwnedKeypadWindow(activity)
            alertDialog.setOnDismissListener {
                initialFocus.cancel()
                if (dialog === alertDialog) dialog = null
            }
            val start = cells[currentLetter]?.takeIf { it.isFocusable } ?: cells.values.firstOrNull { it.isFocusable }
            grid.post {
                if (initialFocus.take(dialog === alertDialog && alertDialog.isShowing)) start?.requestFocus()
            }
        }
    }

    private fun handleDigit(keyCode: Int, event: KeyEvent): Boolean {
        val digitKey = LetterPickerKey.handsetDigitKey(keyCode) ?: return false
        val group = KEY_LETTERS[digitKey] ?: return false
        if (LetterPickerKey.shouldAdvance(event.action, event.repeatCount, event.isCanceled)) {
            val targets = cells.filterKeys { it in group.chunked(1) || it == group }.values.filter { it.isFocusable }
            if (targets.isNotEmpty()) {
                // the first press starts at the key's first letter, pressing it again moves on
                val focused = if (digitKey == lastDigit) targets.indexOfFirst { it.isFocused } else -1
                targets[(focused + 1) % targets.size].requestFocus()
            }
            lastDigit = digitKey
        }
        return true
    }

    private fun select(letter: String) {
        val showing = dialog?.takeIf { it.isShowing } ?: return
        dialog = null
        showing.dismiss()
        callback(letter)
    }
}
