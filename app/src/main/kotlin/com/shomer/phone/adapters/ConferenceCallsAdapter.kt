package com.shomer.phone.adapters

import android.telecom.Call
import android.view.Menu
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import com.bumptech.glide.Glide
import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.databinding.ItemConferenceCallBinding
import com.shomer.phone.dialogs.DpadRadioGroupDialog
import com.shomer.phone.extensions.getStateCompat
import com.shomer.phone.extensions.hasCapability
import com.shomer.phone.helpers.applyDpadFocusHighlight
import com.shomer.phone.helpers.applyOwnedKeypadWindow
import com.shomer.phone.helpers.getCallerDisplay
import com.shomer.phone.helpers.callerKey
import com.shomer.phone.helpers.getCallContact
import com.shomer.phone.helpers.getCallerPlaceholder
import com.shomer.phone.helpers.listCardBackground
import org.fossify.commons.adapters.MyRecyclerViewAdapter
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.LOWER_ALPHA
import org.fossify.commons.models.RadioItem
import org.fossify.commons.views.MyRecyclerView
import java.util.WeakHashMap

private const val SPLIT = 1
private const val END = 2

class ConferenceCallsAdapter(
    activity: SimpleActivity, recyclerView: MyRecyclerView, val data: ArrayList<Call>,
    private val currentConference: () -> Call?
) : MyRecyclerViewAdapter(activity, recyclerView, {}) {
    companion object {
        internal fun participants(call: Call): List<Call> =
            call.children.filter { live(it) && it.parent === call }

        private fun live(call: Call) =
            call.getStateCompat() !in listOf(Call.STATE_DISCONNECTING, Call.STATE_DISCONNECTED)
    }

    private data class RowRevision(val call: Call, val state: Int, val caps: Int, val caller: Any)
    private data class Bound(val call: Call, val marker: Long)
    private var revisionCounter = 0L
    private val bound = WeakHashMap<ViewHolder, Bound>()
    private var rows = revision(data)
    private var actions: DpadRadioGroupDialog? = null
    private var confirmation: AlertDialog? = null
    private var requested: Pair<Call, Call>? = null

    private fun revision(calls: List<Call>) = calls.map {
        RowRevision(it, it.getStateCompat(), it.details.callCapabilities, callerKey(it))
    }

    internal fun updateParticipants(current: List<Call>): Boolean {
        val next = revision(current)
        if (next == rows) return false
        rows = next
        if (requested?.let { (parent, child) -> currentConference() !== parent || current.none { it === child } } == true)
            requested = null
        if (!data.zip(current).all { (a, b) -> a === b } || data.size != current.size) closeDialogs()
        data.clear()
        data.addAll(current)
        notifyDataSetChanged()
        return true
    }

    internal fun closeDialogs() {
        actions?.dismiss()
        confirmation?.dismiss()
        actions = null
        confirmation = null
    }

    override fun actionItemPressed(id: Int) {}
    override fun getActionMenuId(): Int = 0
    override fun getIsItemSelectable(position: Int): Boolean = false
    override fun getItemCount(): Int = data.size
    override fun getItemKeyPosition(key: Int): Int = -1
    override fun getItemSelectionKey(position: Int): Int? = null
    override fun getSelectableItemCount(): Int = data.size
    override fun onActionModeCreated() {}
    override fun onActionModeDestroyed() {}
    override fun prepareActionMode(menu: Menu) {}

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        createViewHolder(ItemConferenceCallBinding.inflate(layoutInflater, parent, false).root)

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val call = data[position]
        val parent = currentConference()
        val expected = Bound(call, ++revisionCounter)
        val key = callerKey(call)
        bound[holder] = expected
        holder.bindView(call, allowSingleClick = false, allowLongClick = false) { itemView, _ ->
            ItemConferenceCallBinding.bind(itemView).apply {
                val fallback = getCallerPlaceholder(activity, call)
                Glide.with(activity).clear(itemConferenceCallImage)
                itemConferenceCallName.text = fallback.name
                itemConferenceCallName.setTextColor(textColor)
                itemConferenceCallImage.setImageResource(R.drawable.ic_person_vector)
                getCallContact(itemView.context, call) { contact ->
                    if (bound[holder] !== expected || parent == null || !valid(parent, call) ||
                        callerKey(call) != key) return@getCallContact
                    itemConferenceCallName.text = contact.name
                    if (contact.photoUri.isNotBlank())
                        Glide.with(activity).load(contact.photoUri).circleCrop().into(itemConferenceCallImage)
                }

                listOf(itemConferenceCallSplit to SPLIT, itemConferenceCallEnd to END).forEach { (button, action) ->
                    val allowed = parent != null && available(parent, call, action)
                    button.isEnabled = allowed
                    button.alpha = if (allowed) 1.0f else LOWER_ALPHA
                    button.setColorFilter(textColor)
                    button.isFocusable = false
                    button.setOnClickListener { if (parent != null && bound[holder] === expected) choose(parent, call, action) }
                }
                root.background = activity.listCardBackground()
                root.isFocusable = true
                root.applyDpadFocusHighlight()
            }
        }
        holder.itemView.setOnClickListener { if (parent != null && bound[holder] === expected) showActions(parent, call) }
        bindViewHolder(holder)
    }

    private fun valid(parent: Call, child: Call): Boolean = !activity.isDestroyed && !activity.isFinishing &&
        currentConference() === parent && live(parent) && live(child) && child.parent === parent &&
        parent.children.any { it === child }

    private fun available(parent: Call, child: Call, action: Int): Boolean =
        valid(parent, child) && child.hasCapability(
            if (action == SPLIT) Call.Details.CAPABILITY_SEPARATE_FROM_CONFERENCE
            else Call.Details.CAPABILITY_DISCONNECT_FROM_CONFERENCE
        )

    private fun showActions(parent: Call, child: Call) {
        if (actions?.isShowing() == true || confirmation?.isShowing == true || requested != null) return
        val items = ArrayList<RadioItem>()
        if (available(parent, child, SPLIT)) items.add(RadioItem(SPLIT, activity.getString(R.string.call_split)))
        if (available(parent, child, END)) items.add(RadioItem(END, activity.getString(R.string.end_call)))
        if (items.isEmpty()) {
            activity.toast(R.string.port_conference_no_actions)
            return
        }
        actions = DpadRadioGroupDialog(activity, items, -1, R.string.conference) { choose(parent, child, it as Int) }
    }

    private fun choose(parent: Call, child: Call, action: Int) {
        if (!available(parent, child, action) || !isForeground()) return
        if (action == SPLIT) request(parent, child, SPLIT) else {
            val label = getCallerDisplay(activity, child).name
            val dialog = AlertDialog.Builder(activity).setTitle(R.string.end_call)
                .setMessage(activity.getString(R.string.port_end_conference_participant, label))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ -> request(parent, child, END) }.create()
            confirmation = dialog
            dialog.show()
            dialog.applyOwnedKeypadWindow(activity)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
                isFocusableInTouchMode = true
                requestFocus()
            }
        }
    }

    private fun isForeground() = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    private fun request(parent: Call, child: Call, action: Int) {
        if (requested != null || !available(parent, child, action) || !isForeground()) return
        val marker = parent to child
        requested = marker
        try {
            if (action == SPLIT) child.splitFromConference() else child.disconnect()
            // Wait for Telecom to report the participant update before changing a row/focus.
            recyclerView.postDelayed({
                if (requested === marker) {
                    requested = null
                    if (valid(parent, child) && isForeground())
                        activity.toast(R.string.port_call_action_not_confirmed)
                }
            }, 3_000L)
        } catch (_: RuntimeException) {
            requested = null
            activity.toast(R.string.port_call_action_not_available)
        }
    }

    override fun onViewRecycled(holder: ViewHolder) {
        bound.remove(holder)
        super.onViewRecycled(holder)
        if (!activity.isDestroyed && !activity.isFinishing) {
            Glide.with(activity).clear(ItemConferenceCallBinding.bind(holder.itemView).itemConferenceCallImage)
        }
    }
}
