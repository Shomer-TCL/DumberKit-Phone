package com.shomer.phone.vvm

import android.content.Context

/**
 * One durable pending intent per exact enrolled source message. No background retries.
 * A conflict requires a fresh explicit choice; never silently retarget or batch operations.
 */
internal object MailboxMutationJournal {
    enum class Action { READ, DELETE }
    private fun prefs(c: Context) = c.getSharedPreferences("shomer_vvm_operations", Context.MODE_PRIVATE)
    private fun key(scope: String, id: VvmMailboxPolicy.MessageKey) = id.sourceData(scope)

    @Synchronized
    fun stage(c: Context, scope: String, message: VvmMailboxPolicy.MessageKey, action: Action): Boolean {
        val p = prefs(c)
        val key = key(scope, message)
        val previous = p.getString(key, null)
        // User can explicitly delete after a pending read; an auto mark-heard cannot replace pending delete.
        if (previous == Action.DELETE.name && action == Action.READ) return false
        if (previous == null && p.all.size >= 500) return false
        return p.edit().putString(key, action.name).commit()
    }

    fun pending(c: Context, sourceData: String): Boolean = VvmMailboxPolicy.MessageKey.parse(sourceData) != null &&
        prefs(c).contains(sourceData)

    @Synchronized
    fun complete(c: Context, scope: String, message: VvmMailboxPolicy.MessageKey, action: Action): Boolean {
        val key = key(scope, message)
        val p = prefs(c)
        if (p.getString(key, null) != action.name) return false
        return p.edit().remove(key).commit()
    }

    @Synchronized
    fun revoke(c: Context, scopes: Set<String>) {
        val p = prefs(c)
        val edit = p.edit()
        p.all.keys.filter { VvmMailboxPolicy.sourceScope(it) in scopes }.forEach { edit.remove(it) }
        edit.commit()
    }
}
