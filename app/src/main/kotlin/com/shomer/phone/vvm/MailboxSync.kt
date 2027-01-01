package com.shomer.phone.vvm

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.telecom.PhoneAccountHandle
import com.shomer.phone.helpers.LegacyVvm
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics as Diag
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics.Event
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Event-driven, per-approved-scope sync. No STATUS requests, carrier enrollment, or automatic deletes. */
internal object MailboxSync {
    enum class State { UNSUPPORTED, NEEDS_SETUP, CHECKING, REVIEW_HOST, SYNCING, READY, OFFLINE, NEEDS_ATTENTION }
    data class Snapshot(val state: State, val lastSyncMs: Long?, val unread: Int?, val pending: Boolean)
    private const val JOB_ID = 0x53484D56
    private const val PREFS = "shomer_vvm_sync_v1"
    private const val SCHEDULED_DUE = "scheduled_due"
    private val lock = Any()
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val notificationQueued = AtomicBoolean(false)
    private val foregroundQueued = AtomicBoolean(false)
    private val scheduleQueued = AtomicBoolean(false)
    private val active = HashMap<String, MailboxCancel>()
    private var job: JobRun? = null

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun validScope(scope: String) = scope.length == 32 && scope.all { it in '0'..'9' || it in 'a'..'f' }
    private fun read(c: Context, scope: String): MailboxSyncPolicy.Record {
        if (!validScope(scope)) return MailboxSyncPolicy.Record()
        val parts = prefs(c).getString(scope, null)?.split(',') ?: return MailboxSyncPolicy.Record()
        if (parts.size != 8) return MailboxSyncPolicy.Record()
        val values = parts.map { it.toLongOrNull() ?: return MailboxSyncPolicy.Record() }
        if (values.size != 8 || values[0] < 0 || values[1] < 0 || values[2] < 0 ||
            values[3] !in -1L..VvmMailboxPolicy.MAX_MESSAGES.toLong() || values[4] < 0 ||
            values[5] !in 0L..MailboxSyncPolicy.MAX_RETRIES.toLong() || values[6] !in 0L..1L || values[7] < 0)
            return MailboxSyncPolicy.Record()
        return MailboxSyncPolicy.Record(values[0], values[1], values[2], values[3].toInt(), values[4], values[5].toInt(), values[6] == 1L, values[7])
    }
    private fun save(c: Context, scope: String, item: MailboxSyncPolicy.Record): Boolean =
        validScope(scope) && prefs(c).edit().putString(scope, listOf(item.generation, item.complete,
            item.lastSync, item.unread.toLong(), item.due, item.failures.toLong(), if (item.attention) 1L else 0L, item.lastAttempt).joinToString(",")).commit()

    fun addListener(context: Context, listener: () -> Unit): Closeable {
        listeners.add(listener)
        return Closeable { listeners.remove(listener) }
    }

    fun changed() {
        if (!notificationQueued.compareAndSet(false, true)) return
        main.post {
            notificationQueued.set(false)
            listeners.forEach { listener -> runCatching(listener) }
        }
    }

    fun state(context: Context, account: PhoneAccountHandle): Snapshot {
        val c = context.applicationContext
        val scope = MailboxEnrollment.approvedSession(c, account)?.scope
        if (scope == null) {
            val state = when (MailboxEnrollment.status(c, account)) {
                MailboxEnrollment.Status.REVIEW_HOST -> State.REVIEW_HOST
                MailboxEnrollment.Status.WAITING -> State.CHECKING
                MailboxEnrollment.Status.NONE -> if (MailboxEnrollment.manager(c, account) == null) State.UNSUPPORTED else State.NEEDS_SETUP
                else -> State.NEEDS_ATTENTION
            }
            return Snapshot(state, null, null, false)
        }
        return synchronized(lock) {
            val item = read(c, scope)
            val syncing = active.containsKey(scope)
            val state = when {
                syncing -> State.SYNCING
                item.attention -> State.NEEDS_ATTENTION
                item.failures > 0 -> State.OFFLINE
                item.pending || item.lastSync == 0L -> State.SYNCING
                else -> State.READY
            }
            Snapshot(state, item.lastSync.takeIf { it > 0 }, item.unread.takeIf { it >= 0 }, item.pending || syncing)
        }
    }

    /** Called by UI when opened/stale or manual Refresh. Only already approved credentials are usable. */
    fun request(context: Context, account: PhoneAccountHandle, force: Boolean = false) {
        val c = context.applicationContext
        val session = MailboxEnrollment.approvedSession(c, account) ?: run { changed(); return }
        // User Refresh while the same account is already syncing is coalesced.
        if (synchronized(lock) { active.containsKey(session.scope) }) { changed(); return }
        enqueue(c, session.scope, immediate = force, fresh = force, foreground = true)
        kickForeground(c)
    }

    /** A real user mutation invalidates an older snapshot; unsuccessful network operations
     * use scheduled recovery rather than immediately repeating the same failed connection. */
    fun mutationChanged(context: Context, account: PhoneAccountHandle, confirmed: Boolean, permanent: Boolean) {
        val c = context.applicationContext
        val session = MailboxEnrollment.approvedSession(c, account) ?: return
        if (permanent) {
            synchronized(lock) {
                val old = read(c, session.scope)
                val requested = MailboxSyncPolicy.enqueue(old, System.currentTimeMillis(), immediate = true, fresh = true)
                save(c, session.scope, MailboxSyncPolicy.fail(requested, requested.generation, System.currentTimeMillis(), true))
            }
            changed()
        } else {
            enqueue(c, session.scope, immediate = confirmed, fresh = true)
            if (confirmed) kickForeground(c) else schedule(c)
        }
    }

    fun serviceConnected(context: Context, account: PhoneAccountHandle) {
        val c = context.applicationContext
        val session = MailboxEnrollment.approvedSession(c, account) ?: return
        enqueue(c, session.scope, immediate = false, fresh = false)
        schedule(c)
    }

    /** Protected, validated carrier event: invalidate older in-flight snapshots before legacy publish. */
    fun carrierSignal(context: Context, account: PhoneAccountHandle, publishLegacy: (Boolean) -> Unit) {
        val c = context.applicationContext
        val session = MailboxEnrollment.approvedSession(c, account)
        if (session == null) { publishLegacy(false); return }
        val guard = MailboxEnrollment.approvalGuard(c, account, session)
        synchronized(lock) {
            // Serialize generation invalidation and the immediate legacy notification against
            // the complete snapshot commit. No enrollment lock is acquired in this section.
            val stillApproved = guard()
            if (stillApproved) enqueue(c, session.scope, immediate = false, fresh = true)
            publishLegacy(stillApproved)
        }
        schedule(c)
    }

    private fun enqueue(c: Context, scope: String, immediate: Boolean, fresh: Boolean, foreground: Boolean = false) {
        val updated = synchronized(lock) {
            val before = read(c, scope)
            val after = MailboxSyncPolicy.enqueue(before, System.currentTimeMillis(), immediate, fresh, foreground)
            after != before && save(c, scope, after)
        }
        if (updated) {
            Diag.record(c, Event.MAILBOX_SYNC_QUEUED)
            changed()
        }
    }

    /** Boot, package replacement, radio/carrier config and default-dialer lifecycle. */
    fun requestAll(context: Context) {
        val c = context.applicationContext
        executor.execute {
            verified(c).forEach { (_, session) -> enqueue(c, session.scope, immediate = false, fresh = false) }
            scheduleNext(c)
            changed()
        }
    }

    /** Called after approval; message receiver never approves a host silently. */
    fun enrolled(context: Context, account: PhoneAccountHandle) {
        val c = context.applicationContext
        changed()
        executor.execute { request(c, account, force = true) }
    }

    fun enrollmentPending() {
        changed()
        main.postDelayed({ changed() }, VvmMailboxPolicy.STATUS_WINDOW_MS + 250L)
    }

    /** Called inside enrollment's monitor; do not reacquire it while holding our lock. */
    fun revoke(context: Context, scopes: Set<String>) {
        val c = context.applicationContext
        synchronized(lock) {
            scopes.filter(::validScope).forEach { scope ->
                active.remove(scope)?.cancel()
                prefs(c).edit().remove(scope).commit()
            }
        }
        changed()
        schedule(c)
    }

    private fun verified(c: Context) = MailboxEnrollment.eligibleAccounts(c).mapNotNull { a ->
        MailboxEnrollment.approvedSession(c, a)?.let { a to it }
    }.distinctBy { it.second.scope }

    private fun schedule(c: Context) {
        if (!scheduleQueued.compareAndSet(false, true)) return
        executor.execute {
            scheduleQueued.set(false)
            scheduleNext(c)
        }
    }

    private fun scheduleNext(c: Context) {
        val scopes = verified(c).map { it.second.scope }
        synchronized(lock) {
            if (job != null) return
            val manager = c.getSystemService(JobScheduler::class.java) ?: return
            val now = System.currentTimeMillis()
            val delay = scopes.mapNotNull { scope ->
                var r = read(c, scope)
                // A clock rollback cannot postpone pending work for days.
                if (r.scheduled && r.due > now + MailboxSyncPolicy.MAX_DELAY_MS) {
                    r = r.copy(due = now + MailboxSyncPolicy.MAX_DELAY_MS)
                    save(c, scope, r)
                }
                if (!r.scheduled) null else MailboxSyncPolicy.delay(r, now)
            }.minOrNull()
            if (delay == null) {
                runCatching { manager.cancel(JOB_ID) }
                prefs(c).edit().remove(SCHEDULED_DUE).apply()
                return
            }
            val target = now + delay
            val previously = prefs(c).getLong(SCHEDULED_DUE, 0)
            if (previously > 0L && previously <= target && manager.getPendingJob(JOB_ID) != null) return
            runCatching {
                val scheduled = manager.schedule(JobInfo.Builder(JOB_ID, ComponentName(c, MailboxSyncJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setMinimumLatency(delay)
                    .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .setPersisted(true).build())
                if (scheduled == JobScheduler.RESULT_SUCCESS) prefs(c).edit().putLong(SCHEDULED_DUE, target).apply()
            }
        }
    }

    private fun kickForeground(c: Context) {
        if (!foregroundQueued.compareAndSet(false, true)) return
        executor.execute {
            foregroundQueued.set(false)
            try { drain(c, null) } finally { scheduleNext(c) }
        }
    }

    internal class JobRun {
        private val stopped = AtomicBoolean(false)
        private var cancel: MailboxCancel? = null
        @Synchronized fun attach(value: MailboxCancel) {
            cancel = value
            if (stopped.get()) value.cancel()
        }
        @Synchronized fun stop() { stopped.set(true); cancel?.cancel() }
        fun active() = !stopped.get()
    }

    fun startJob(context: Context, token: JobRun, finished: () -> Unit) {
        val c = context.applicationContext
        synchronized(lock) {
            job?.stop(); job = token
            prefs(c).edit().remove(SCHEDULED_DUE).apply()
        }
        executor.execute {
            try { if (token.active()) drain(c, token) }
            finally {
                main.post {
                    synchronized(lock) {
                        if (job !== token) return@post
                        job = null
                    }
                    finished()
                    schedule(c)
                }
            }
        }
    }

    fun stopJob(context: Context, token: JobRun) {
        token.stop()
        synchronized(lock) { if (job === token) job = null }
        // JobScheduler retries a stopped job under its own network/backoff constraints.
    }

    private fun drain(c: Context, token: JobRun?) {
        verified(c).forEach { (account, session) ->
            if (token?.active() == false) return
            val scope = session.scope
            val cancellation = MailboxCancel()
            val generation = synchronized(lock) {
                val item = read(c, scope)
                if (active.containsKey(scope)) return@forEach
                val claimed = MailboxSyncPolicy.claim(item, System.currentTimeMillis()) ?: return@forEach
                if (!save(c, scope, claimed)) return@forEach
                active[scope] = cancellation
                item.generation
            }
            token?.attach(cancellation)
            changed()
            try {
                val result = MailboxProvider.refreshSnapshot(c, account, cancellation)
                // Verify exact consent outside scheduler lock, then use cheap guard inside commit.
                if (!cancellation.active() || MailboxEnrollment.approvedSession(c, account) != session) return@forEach
                val guard = MailboxEnrollment.approvalGuard(c, account, session)
                synchronized(lock) {
                    if (active[scope] !== cancellation || !cancellation.active() || !guard()) return@forEach
                    val old = read(c, scope)
                    val complete = MailboxSyncPolicy.complete(old, generation, result.unread, System.currentTimeMillis())
                    if (complete == null) {
                        Diag.record(c, Event.MAILBOX_SYNC_SUPERSEDED)
                        return@forEach
                    }
                    val next = if (result.pendingReads) MailboxSyncPolicy.fail(complete.copy(complete = old.complete, failures = old.failures),
                        generation, System.currentTimeMillis(), permanent = false) else complete
                    if (save(c, scope, next)) {
                        // New carrier generation cannot interleave before the unread publication.
                        LegacyVvm.applyMailboxSnapshot(c, account, result.unread)
                        Diag.record(c, Event.MAILBOX_SYNC_AUTHORITATIVE)
                    }
                }
            } catch (e: Exception) {
                if (cancellation.active() && MailboxEnrollment.approvedSession(c, account) == session) {
                    synchronized(lock) {
                        if (active[scope] === cancellation) {
                            val old = read(c, scope)
                            val permanent = (e as? MailboxNetwork.Failure)?.permanent == true
                            val next = MailboxSyncPolicy.fail(old, generation, System.currentTimeMillis(), permanent)
                            if (next != old) {
                                save(c, scope, next)
                                Diag.record(c, if (next.attention) Event.MAILBOX_SYNC_ATTENTION else Event.MAILBOX_SYNC_BACKOFF)
                            }
                        }
                    }
                }
            } finally {
                synchronized(lock) { if (active[scope] === cancellation) active.remove(scope) }
                changed()
            }
        }
    }
}
