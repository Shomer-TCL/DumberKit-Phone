package com.shomer.phone.vvm

import android.content.Context

/**
 * One durable pending intent per exact enrolled source message. Only idempotent READ may retry automatically.
 * A conflict requires a fresh explicit choice; never silently retarget or batch operations.
 */
internal object MailboxMutationJournal {
    enum class Action { READ, UNREAD, DELETE }
    private fun prefs(c: Context) = c.getSharedPreferences("shomer_vvm_operations", Context.MODE_PRIVATE)
    private fun key(scope: String, id: VvmMailboxPolicy.MessageKey) = id.sourceData(scope)

    @Synchronized
    fun stage(c: Context, scope: String, message: VvmMailboxPolicy.MessageKey, action: Action): Boolean {
        val p = prefs(c)
        val key = key(scope, message)
        val previous = p.getString(key, null)
        // User can explicitly delete after a pending read; an auto mark-heard cannot replace pending delete.
        if (previous == Action.DELETE.name && action != Action.DELETE) return false
        if (previous == null && p.all.size >= 500) return false
        return p.edit().putString(key, action.name).commit()
    }

    fun pending(c: Context, sourceData: String): Boolean = VvmMailboxPolicy.MessageKey.parse(sourceData) != null &&
        prefs(c).contains(sourceData)

    @Synchronized
    fun pendingReads(c: Context, scope: String): Set<VvmMailboxPolicy.MessageKey> =
        prefs(c).all.entries.asSequence().filter { (source, action) ->
            action == Action.READ.name && VvmMailboxPolicy.sourceScope(source) == scope
        }.mapNotNull { VvmMailboxPolicy.MessageKey.parse(it.key) }.take(500).toSet()

    @Synchronized
    fun complete(c: Context, scope: String, message: VvmMailboxPolicy.MessageKey, action: Action): Boolean {
        val key = key(scope, message)
        val p = prefs(c)
        if (p.getString(key, null) != action.name) return false
        return p.edit().remove(key).commit()
    }

    /** Only after complete authenticated UID SEARCH + metadata. Remove obsolete local intent;
     * never execute it or infer that a new mailbox generation contains the same UID. */
    @Synchronized
    fun retireAbsent(c: Context, scope: String, present: Set<VvmMailboxPolicy.MessageKey>) {
        val p = prefs(c)
        val edit = p.edit()
        p.all.keys.filter { VvmMailboxPolicy.sourceScope(it) == scope &&
            VvmMailboxPolicy.MessageKey.parse(it) !in present }.forEach { edit.remove(it) }
        edit.commit()
    }

    @Synchronized
    fun revoke(c: Context, scopes: Set<String>) {
        val p = prefs(c)
        val edit = p.edit()
        p.all.keys.filter { VvmMailboxPolicy.sourceScope(it) in scopes }.forEach { edit.remove(it) }
        edit.commit()
    }
}
