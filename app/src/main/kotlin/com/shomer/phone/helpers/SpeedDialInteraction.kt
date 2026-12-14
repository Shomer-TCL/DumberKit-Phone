package com.shomer.phone.helpers

/** Keep lookup/edit callbacks tied to the screen and the specific slot that opened them. */
internal class SpeedDialInteraction {
    enum class ContactsState { LOADING, PERMISSION_NEEDED, EMPTY, READY, UNAVAILABLE }
    enum class EditStage { CONTACT, NUMBER }
    data class Edit(val slotId: Int, val generation: Long, val stage: EditStage)

    private var loadGeneration = 0L
    private var editGeneration = 0L
    private var edit: Edit? = null
    private var returnSlot: Int? = null

    fun beginLoad(): Long = ++loadGeneration
    fun isCurrentLoad(id: Long): Boolean = loadGeneration == id
    fun invalidateLoad() { loadGeneration++ }

    fun rememberSlot(slotId: Int) { returnSlot = slotId }
    fun leaveReturnSlot() { returnSlot = null }

    fun beginEdit(slotId: Int): Edit {
        rememberSlot(slotId)
        return Edit(slotId, ++editGeneration, EditStage.CONTACT).also { edit = it }
    }

    fun chooseNumber(from: Edit): Edit? {
        if (edit != from || from.stage != EditStage.CONTACT) return null
        return from.copy(stage = EditStage.NUMBER).also { edit = it }
    }

    fun complete(expected: Edit): Boolean {
        if (edit != expected) return false
        edit = null
        return true
    }

    fun cancelEdit() { edit = null }

    fun takeReturnPosition(slotIds: List<Int>, ready: Boolean = true): Int? {
        if (!ready || edit != null) return null
        val slotId = returnSlot ?: return null
        returnSlot = null
        return slotIds.indexOf(slotId).takeIf { it >= 0 }
    }

    companion object {
        fun contactState(hasPermission: Boolean, count: Int?): ContactsState = when {
            !hasPermission -> ContactsState.PERMISSION_NEEDED
            count == null -> ContactsState.UNAVAILABLE
            count == 0 -> ContactsState.EMPTY
            else -> ContactsState.READY
        }
    }
}
