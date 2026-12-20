package com.shomer.phone.adapters

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.models.contacts.ContactSource
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.databinding.ItemFilterContactSourceBinding
import com.shomer.phone.helpers.ContactSourceSelection
import com.shomer.phone.helpers.applyDpadFocusHighlight

internal class FilterContactSourcesAdapter(
    val activity: SimpleActivity,
    private val contactSources: List<ContactSource>,
    private val selection: ContactSourceSelection
) : RecyclerView.Adapter<FilterContactSourcesAdapter.ViewHolder>() {

    private val countPayload = Any()
    private var countsBySource = contactSources.associate { (it.name to it.type) to it.count }
    private val duplicateLabels = contactSources.groupBy { it.publicName }
        .filterValues { rows -> rows.map(ContactSource::getFullIdentifier).distinct().size > 1 }.keys

    /** Count results change labels, not the adapter or its in-progress checkbox selections. */
    fun updateCounts(sources: List<ContactSource>) {
        val updated = sources.associate { (it.name to it.type) to it.count }
        val old = countsBySource
        countsBySource = updated
        contactSources.forEachIndexed { position, source ->
            val key = source.name to source.type
            if (old[key] != updated[key]) notifyItemChanged(position, countPayload)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemFilterContactSourceBinding.inflate(activity.layoutInflater, parent, false)
        return ViewHolder(binding.root)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val contactSource = contactSources[position]
        holder.bindView(contactSource)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it === countPayload }) {
            holder.bindCount(contactSources[position])
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    override fun getItemCount() = contactSources.size

    inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val binding = ItemFilterContactSourceBinding.bind(itemView)

        fun bindCount(contactSource: ContactSource) {
            val count = countsBySource[contactSource.name to contactSource.type] ?: -1
            val countText = if (count >= 0) " ($count)" else ""
            val label = if (contactSource.publicName in duplicateLabels)
                "${contactSource.publicName} · ${contactSource.type}" else contactSource.publicName
            binding.filterContactSourceCheckbox.text = "$label$countText"
        }

        fun bindView(contactSource: ContactSource): View {
            val sourceId = contactSource.getFullIdentifier()
            binding.apply {
                filterContactSourceCheckbox.isChecked = selection.isVisible(sourceId)
                filterContactSourceCheckbox.isFocusable = false
                filterContactSourceCheckbox.setColors(activity.getProperTextColor(), activity.getProperPrimaryColor(), activity.getProperBackgroundColor())
                bindCount(contactSource)
                filterContactSourceHolder.isFocusable = true
                filterContactSourceHolder.applyDpadFocusHighlight()
                filterContactSourceHolder.setOnClickListener {
                    val current = contactSources.getOrNull(bindingAdapterPosition)?.getFullIdentifier()
                    if (current == sourceId && selection.toggle(sourceId)) {
                        // The private source may have equivalent rows with the same persisted ID.
                        contactSources.forEachIndexed { index, source ->
                            if (source.getFullIdentifier() == sourceId) notifyItemChanged(index)
                        }
                    }
                }

                return root
            }
        }

    }
}
