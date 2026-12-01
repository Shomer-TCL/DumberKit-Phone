package org.fossify.phone.adapters

import android.telecom.Call
import android.view.Menu
import android.view.ViewGroup
import com.bumptech.glide.Glide
import org.fossify.commons.adapters.MyRecyclerViewAdapter
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.LOWER_ALPHA
import org.fossify.commons.helpers.SimpleContactsHelper
import org.fossify.commons.models.RadioItem
import org.fossify.commons.views.MyRecyclerView
import org.fossify.phone.R
import org.fossify.phone.activities.SimpleActivity
import org.fossify.phone.databinding.ItemConferenceCallBinding
import org.fossify.phone.dialogs.DpadRadioGroupDialog
import org.fossify.phone.extensions.hasCapability
import org.fossify.phone.helpers.applyDpadFocusHighlight
import org.fossify.phone.helpers.listCardBackground
import org.fossify.phone.helpers.getCallContact

private const val SPLIT = 1
private const val END = 2

class ConferenceCallsAdapter(
    activity: SimpleActivity, recyclerView: MyRecyclerView, val data: ArrayList<Call>, itemClick: (Any) -> Unit
) : MyRecyclerViewAdapter(activity, recyclerView, itemClick) {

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

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        return createViewHolder(ItemConferenceCallBinding.inflate(layoutInflater, parent, false).root)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val call = data[position]
        holder.bindView(call, allowSingleClick = false, allowLongClick = false) { itemView, _ ->
            ItemConferenceCallBinding.bind(itemView).apply {
                getCallContact(itemView.context, call) { callContact ->
                    root.post {
                        itemConferenceCallName.text = callContact.name.ifEmpty { itemView.context.getString(R.string.unknown_caller) }
                        itemConferenceCallName.setTextColor(textColor)
                        val contactDrawable = activity.getDrawable(R.drawable.ic_person_vector)
                        contactDrawable?.applyColorFilter(textColor)
                        SimpleContactsHelper(activity).loadContactImage(
                            callContact.photoUri,
                            itemConferenceCallImage,
                            callContact.name,
                            contactDrawable
                        )
                    }
                }

                val canSeparate = call.hasCapability(Call.Details.CAPABILITY_SEPARATE_FROM_CONFERENCE)
                val canDisconnect = call.hasCapability(Call.Details.CAPABILITY_DISCONNECT_FROM_CONFERENCE)
                listOf(itemConferenceCallSplit to canSeparate, itemConferenceCallEnd to canDisconnect).forEach { (button, allowed) ->
                    button.isEnabled = allowed
                    button.alpha = if (allowed) 1.0f else LOWER_ALPHA
                    button.setColorFilter(textColor)
                    // the row is the one key stop; the small buttons are for touch only
                    button.isFocusable = false
                    button.setOnClickListener { act(call, if (button == itemConferenceCallSplit) SPLIT else END) }
                    button.setOnLongClickListener {
                        if (!it.contentDescription.isNullOrEmpty()) {
                            root.context.toast(it.contentDescription.toString())
                        }
                        true
                    }
                }

                // keys: each person is one full-width stop with a clear frame; OK lists what can be done with them
                root.background = activity.listCardBackground()
                root.isFocusable = true
                root.applyDpadFocusHighlight()
            }
        }
        // after bindView, which clears the row's click listener when single clicks are off
        holder.itemView.setOnClickListener {
            showActions(
                call,
                call.hasCapability(Call.Details.CAPABILITY_SEPARATE_FROM_CONFERENCE),
                call.hasCapability(Call.Details.CAPABILITY_DISCONNECT_FROM_CONFERENCE)
            )
        }
        bindViewHolder(holder)
    }

    private fun showActions(call: Call, canSeparate: Boolean, canDisconnect: Boolean) {
        val items = ArrayList<RadioItem>()
        if (canSeparate) items.add(RadioItem(SPLIT, activity.getString(R.string.call_split)))
        if (canDisconnect) items.add(RadioItem(END, activity.getString(R.string.end_call)))
        if (items.isEmpty()) {
            activity.toast(R.string.port_conference_no_actions)
            return
        }
        DpadRadioGroupDialog(activity, items, items.first().id) { act(call, it as Int) }
    }

    private fun act(call: Call, action: Int) {
        val index = data.indexOf(call)
        if (index == -1) return
        if (action == SPLIT) call.splitFromConference() else call.disconnect()
        data.removeAt(index)
        notifyItemRemoved(index)
        if (data.size <= 1) {
            activity.finish()
        } else {
            // the focus stays on the list, on the next person (or the last one)
            recyclerView.post { recyclerView.findViewHolderForAdapterPosition(minOf(index, data.size - 1))?.itemView?.requestFocus() }
        }
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        if (!activity.isDestroyed && !activity.isFinishing) {
            ItemConferenceCallBinding.bind(holder.itemView).apply {
                Glide.with(activity).clear(itemConferenceCallImage)
            }
        }
    }
}
