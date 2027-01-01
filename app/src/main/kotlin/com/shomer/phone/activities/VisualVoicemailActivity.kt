package com.shomer.phone.activities

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.shomer.phone.R
import com.shomer.phone.dialogs.DpadRadioGroupDialog
import com.shomer.phone.extensions.startCallIntent
import com.shomer.phone.helpers.*
import com.shomer.phone.helpers.VisualVoicemail.Voicemail
import com.shomer.phone.models.AudioRoute
import com.shomer.phone.theme.shomerLook
import com.shomer.phone.theme.ShomerFocus
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import com.shomer.phone.vvm.MailboxEnrollment
import com.shomer.phone.vvm.MailboxSync
import org.fossify.commons.helpers.PERMISSION_SEND_SMS
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.RadioItem
import java.io.Closeable
import java.util.Calendar

/** Full-screen, activity-owned voicemail. No network or mutation is triggered merely by opening a player. */
open class VisualVoicemailActivity : SimpleActivity() {
    companion object {
        private const val ACCOUNT = "mailbox.account"
        private const val SETTINGS = "mailbox.settings"
        fun open(activity: Activity, account: PhoneAccountHandle? = null, settings: Boolean = false) {
            activity.startActivity(Intent(activity, VisualVoicemailActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                account?.let { putExtra(ACCOUNT, it) }
                putExtra(SETTINGS, settings)
            })
        }
    }

    /** Debug-only subclasses may replace this interface; production is always the live implementation. */
    internal interface Access {
        fun accounts(): List<PhoneAccountHandle>
        fun state(account: PhoneAccountHandle): MailboxSync.Snapshot
        fun host(account: PhoneAccountHandle): String?
        fun check(account: PhoneAccountHandle): Boolean
        fun allow(account: PhoneAccountHandle, host: String): Boolean
        fun forget(account: PhoneAccountHandle)
        fun refresh(account: PhoneAccountHandle, force: Boolean)
        fun observe(listener: () -> Unit): Closeable
        fun load(): Result<List<Voicemail>>
        fun matches(message: Voicemail, account: PhoneAccountHandle): Boolean
        fun pending(message: Voicemail): Boolean
        fun valid(message: Voicemail): Boolean
        fun pin(message: Voicemail): Closeable = Closeable {}
        fun audio(message: Voicemail): android.net.Uri
        fun download(message: Voicemail): Boolean
        fun mark(message: Voicemail, read: Boolean): Boolean
        fun delete(message: Voicemail): Boolean
        fun call(account: PhoneAccountHandle?): Boolean
        fun smsAllowed(): Boolean
    }
    internal open fun access(): Access = object : Access {
        override fun accounts() = MailboxEnrollment.eligibleAccounts(this@VisualVoicemailActivity)
        override fun state(account: PhoneAccountHandle) = MailboxSync.state(this@VisualVoicemailActivity, account)
        override fun host(account: PhoneAccountHandle) = MailboxEnrollment.hostToReview(this@VisualVoicemailActivity, account)
        override fun check(account: PhoneAccountHandle) = MailboxEnrollment.requestStatus(this@VisualVoicemailActivity, account)
        override fun allow(account: PhoneAccountHandle, host: String) = MailboxEnrollment.approveHost(this@VisualVoicemailActivity, account, host)
        override fun forget(account: PhoneAccountHandle) = MailboxEnrollment.forget(this@VisualVoicemailActivity, account)
        override fun refresh(account: PhoneAccountHandle, force: Boolean) = MailboxSync.request(this@VisualVoicemailActivity, account, force)
        override fun observe(listener: () -> Unit) = MailboxSync.addListener(this@VisualVoicemailActivity, listener)
        override fun load() = VisualVoicemail.load(this@VisualVoicemailActivity)
        override fun matches(message: Voicemail, account: PhoneAccountHandle) = VisualVoicemail.accountMatches(message, account)
        override fun pending(message: Voicemail) = VisualVoicemail.pending(this@VisualVoicemailActivity, message)
        override fun valid(message: Voicemail) = VisualVoicemail.canStillPlay(this@VisualVoicemailActivity, message)
        override fun pin(message: Voicemail) = VisualVoicemail.pinAudio(this@VisualVoicemailActivity, message)
        override fun audio(message: Voicemail) = message.uriFor(this@VisualVoicemailActivity)
        override fun download(message: Voicemail) = VisualVoicemail.requestDownload(this@VisualVoicemailActivity, message)
        override fun mark(message: Voicemail, read: Boolean) = if (read) VisualVoicemail.markRead(this@VisualVoicemailActivity, message)
            else VisualVoicemail.markUnread(this@VisualVoicemailActivity, message)
        override fun delete(message: Voicemail) = VisualVoicemail.delete(this@VisualVoicemailActivity, message)
        override fun call(account: PhoneAccountHandle?) = VisualVoicemail.callVoicemail(this@VisualVoicemailActivity, account)
        override fun smsAllowed() = checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
    }

    override val leftSoftkeyIsMenu = false
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var source: Access
    private lateinit var root: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var title: TextView
    private lateinit var topBar: LinearLayout
    private lateinit var left: TextView
    private lateinit var center: TextView
    private lateinit var right: TextView
    private lateinit var scroll: ScrollView
    private var progress: ProgressBar? = null
    private var currentTime: TextView? = null
    private var length: TextView? = null
    private var playGlyph: TextView? = null
    private var playbackHint: TextView? = null
    private var listener: Closeable? = null
    private var active = false
    private var mailboxSettings = false
    private var accounts = emptyList<PhoneAccountHandle>()
    private var selectedAccount: PhoneAccountHandle? = null
    private var setupAccount: PhoneAccountHandle? = null
    private var rows = emptyList<Voicemail>()
    private var visibleRows = emptyList<Voicemail>()
    private var selectedId: Long? = null
    private var selectedPosition = 0
    private var displayedOffset = 0
    private var unheardOnly = false
    private var loaded = false
    private var readFailed = false
    private var reading = false
    private var readAgain = false
    private var actionBusy = false
    private var dataGeneration = 0
    private var openMessage: Voicemail? = null
    private var playerIdentityValidated = false
    private var autoplay = false
    private var downloading = false
    private var playerError: String? = null
    private var speaker = true
    private var contactSnapshot: PhoneContactsIndex.Snapshot? = null
    private var publicNames: CallerNames? = null
    private val player = MailboxUiPlayer()
    private val focusedRows = linkedMapOf<Long, View>()
        private var lastRenderedState: List<MailboxSync.Snapshot> = emptyList()
    private var nextStateCheck = 0L
    private val callListener = object : CallManagerListener {
        override fun onStateChanged() { if (CallManager.getPrimaryCall() != null) interruptPlayback() }
        override fun onPrimaryCallChanged(call: Call) { interruptPlayback() }
        override fun onAudioStateChanged(audioState: AudioRoute) = Unit
    }
    private val contactListener: (PhoneContactsIndex.Change) -> Unit = { change ->
        adoptNames((change as? PhoneContactsIndex.Change.ProjectionReplaced)?.snapshot)
        if (active && openMessage == null) render()
        if (change is PhoneContactsIndex.Change.SourceInvalidated) loadNames()
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private val palette get() = shomerLook()
    private var stateByAccount = emptyMap<PhoneAccountHandle, MailboxSync.Snapshot>()
    private var hosts = emptyMap<PhoneAccountHandle, String?>()
    private var pendingIds = emptySet<Long>()
    private var audioPin: Closeable? = null
    private val states get() = accounts.mapNotNull { stateByAccount[it] }
    private fun stateOf(account: PhoneAccountHandle) = stateByAccount[account]?.state
    private fun releasePin() {runCatching {audioPin?.close()};audioPin=null}
    private fun ensurePin(row:Voicemail) {if(audioPin==null)audioPin=source.pin(row)}

    private fun name(row: Voicemail): String =
        contactSnapshot?.takeIf { PhoneContactsIndex.isCurrent(this, it) }
            ?.let { publicNames?.name(row.number) }?.takeIf { it.isNotBlank() }
            ?: row.number.ifBlank { getString(R.string.unknown_caller) }
    private fun sim(row: Voicemail) = accounts.indexOfFirst { source.matches(row, it) }.takeIf { it >= 0 }?.let { "SIM ${it + 1}" }
    private fun duration(seconds: Long): String = "%d:%02d".format(seconds.coerceAtLeast(0) / 60, seconds.coerceAtLeast(0) % 60)
    private fun time(date: Long) = DateUtils.formatDateTime(this, date, DateUtils.FORMAT_SHOW_TIME)
    private fun day(date: Long): String {
        if (DateUtils.isToday(date)) return "Today"
        val previous = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        val other = Calendar.getInstance().apply { timeInMillis = date }
        if (previous.get(Calendar.YEAR) == other.get(Calendar.YEAR) && previous.get(Calendar.DAY_OF_YEAR) == other.get(Calendar.DAY_OF_YEAR)) return "Yesterday"
        return DateUtils.formatDateTime(this, date, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
    }
    private fun text(value: String, size: Float = 14f, color: Int = palette.text, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color)
        includeFontPadding = false; gravity = Gravity.CENTER_VERTICAL
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun circle(fill: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }
    private fun tape(size: Int, fill: Int, tint: Int) = ImageView(this).apply {
        setImageResource(R.drawable.ic_voicemail_tape)
        setColorFilter(tint); background = circle(fill)
        setPadding(dp(size/5), dp(size/5), dp(size/5), dp(size/5))
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }
    private fun footerLabel(value: String, gravityValue: Int): TextView = text(value, 14f, palette.barText, true).apply {
        gravity = gravityValue or Gravity.CENTER_VERTICAL; setPadding(dp(6), 0, dp(6), 0)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        source = access()
        selectedId = savedInstanceState?.getLong("selected", -1)?.takeIf { it >= 0 }
        unheardOnly = savedInstanceState?.getBoolean("unheard") == true
        acceptIntent(intent)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(palette.page)
            isFocusableInTouchMode = true; defaultFocusHighlightEnabled = false
            // A focus sink is not an actionable card. No whole-page blue focus wash.
            ShomerFocus.keepOwn(this)
        }
        topBar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(palette.bar) }
        title = text("Visual Voicemail", 16f, palette.barText, true).apply {
            id = R.id.vvm_title; setPadding(dp(7),0,dp(7),0); setBackgroundColor(palette.bar)
            maxLines=1;ellipsize=TextUtils.TruncateAt.END
        }
        topBar.addView(title, LinearLayout.LayoutParams(-1,dp(32)))
        root.addView(topBar, LinearLayout.LayoutParams(-1,-2))
        scroll = ScrollView(this).apply { isFillViewport = true; isFocusable = false; clipToPadding = false }
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4),dp(4),dp(4),dp(4)) }
        scroll.addView(body, android.widget.FrameLayout.LayoutParams(-1,-2))
        root.addView(scroll, LinearLayout.LayoutParams(-1,0,1f))
        val footer = LinearLayout(this).apply { id=R.id.vvm_footer; setBackgroundColor(palette.bar); orientation = LinearLayout.HORIZONTAL }
        left = footerLabel("Options", Gravity.START); center = footerLabel("Play", Gravity.CENTER); right = footerLabel("Back", Gravity.END)
        footer.addView(left, LinearLayout.LayoutParams(0,dp(32),1f)); footer.addView(center,LinearLayout.LayoutParams(0,dp(32),1f)); footer.addView(right,LinearLayout.LayoutParams(0,dp(32),1f))
        root.addView(footer,LinearLayout.LayoutParams(-1,dp(32)))
        left.setOnClickListener { options() }; center.setOnClickListener { primary() }; right.setOnClickListener { goBack() }
        setContentView(root)
        // Match Phone's own fixed toolbar and softkeys: a wrap-content top bar
        // takes status padding, a bottom margin moves labels above Android nav.
        setupEdgeToEdge(padTopSystem = listOf(topBar), moveBottomSystem = listOf(footer))
        showStatusBar(palette.bar)
        render()
    }
    private fun acceptIntent(intent: Intent) {
        mailboxSettings = intent.getBooleanExtra(SETTINGS, false)
        accounts = source.accounts()
        selectedAccount = intent.getParcelableExtra<PhoneAccountHandle>(ACCOUNT)?.takeIf { it in accounts }
        setupAccount = selectedAccount ?: accounts.firstOrNull()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent); interruptPlayback(); openMessage = null
        acceptIntent(intent); if (active) refresh(false); render()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState); selectedId?.let { outState.putLong("selected",it) }; outState.putBoolean("unheard",unheardOnly)
    }
    override fun onResume() {
        super.onResume(); active = true; dataGeneration++
        val previousAccounts=accounts
        accounts = source.accounts()
        if (previousAccounts != accounts) {rows=emptyList();loaded=false;openMessage=null;selectedId=null;stateByAccount=emptyMap();hosts=emptyMap();pendingIds=emptySet()}
        setupAccount = setupAccount?.takeIf { it in accounts } ?: accounts.firstOrNull()
        selectedAccount = selectedAccount?.takeIf { it in accounts }
        listener = source.observe { handler.post { if (active) reload() } }
        CallManager.addListener(callListener); PhoneContactsIndex.addListener(contactListener); loadNames()
        if(openMessage!=null)drawPlayerScreen() else render(); refresh(false); reload(); handler.post(ticker)
    }
    override fun onPause() {
        active = false; dataGeneration++; listener?.close(); listener = null
        CallManager.removeListener(callListener); PhoneContactsIndex.removeListener(contactListener); contactSnapshot = null; publicNames=null; playerIdentityValidated = false
        handler.removeCallbacks(ticker); interruptPlayback()
        super.onPause()
    }
    override fun onDestroy() { handler.removeCallbacksAndMessages(null); player.stop(); releasePin(); super.onDestroy() }
    private fun adoptNames(snapshot: PhoneContactsIndex.Snapshot?) {
        if (contactSnapshot === snapshot && publicNames != null) return
        contactSnapshot=snapshot;publicNames=null
        if (snapshot==null) return
        if (!snapshot.hasPhoneLocalPrivate && snapshot.privateRows.isEmpty()) {
            publicNames=snapshot.callers;return
        }
        // Reuse public entries from the authorized index. Never retain companion/private labels.
        val entries=snapshot.list.filter {!it.privateProvider && !it.contact.isPrivate()}.map {it.contact}
        ensureBackgroundThread {
            val names=RecentsHelper(applicationContext).callerNames(entries)
            runOnUiThread {
                if (active && contactSnapshot===snapshot && PhoneContactsIndex.isCurrent(this,snapshot)) {
                    publicNames=names;if(openMessage==null)render() else drawPlayerScreen()
                }
            }
        }
    }
    private fun loadNames() {
        adoptNames(PhoneContactsIndex.currentRetainedSnapshot(this))
        PhoneContactsIndex.load(this, this, { active }) { snap ->
            if (active) { adoptNames(snap); if (openMessage == null) render() }
        }
    }
    private val ticker = object : Runnable {
        override fun run() {
            if (!active) return
            if (openMessage != null && player.ownsAudio) updatePlayer()
            val now=android.os.SystemClock.uptimeMillis()
            if (now>=nextStateCheck && openMessage==null && !dialogShowing) {
                nextStateCheck=now+2000
                if (states.any {it.state==MailboxSync.State.CHECKING} || states.isEmpty()) reload()
            }
            if (CallManager.getPrimaryCall() != null) interruptPlayback()
            handler.postDelayed(this, 500)
        }
    }
    private fun refresh(force: Boolean) {
        // Backend independently verifies approval; request is a no-op for unapproved lines.
        val eligible = accounts.filter { selectedAccount == null || selectedAccount == it }
        ensureBackgroundThread { eligible.forEach { source.refresh(it, force) } }
    }
    private fun reload() {
        if (!active) return
        if (reading) { readAgain = true; return }
        reading = true
        val generation = dataGeneration
        val currentAccounts = accounts.toList()
        ensureBackgroundThread {
            val result = source.load()
            val sampledStates = currentAccounts.mapNotNull { account -> runCatching { account to source.state(account) }.getOrNull() }.toMap()
            val sampledHosts = sampledStates.filterValues {it.state==MailboxSync.State.REVIEW_HOST}.keys.associateWith {account -> runCatching {source.host(account)}.getOrNull()}
            val pending = result.getOrNull().orEmpty().filter { runCatching {source.pending(it)}.getOrDefault(false) }.map {it.id}.toSet()
            runOnUiThread {
                reading = false
                if (active && dataGeneration == generation) {
                    loaded = result.isSuccess
                    readFailed = result.isFailure
                    stateByAccount=sampledStates;hosts=sampledHosts;pendingIds=pending
                    if (result.isSuccess) rows = result.getOrThrow()
                    // The player keeps an immutable identity. Never play a reused row ID.
                    openMessage?.let { old ->
                        val same = rows.firstOrNull { it.id == old.id && it.identity == old.identity }
                        if (same == null && loaded) { interruptPlayback(); openMessage = null }
                        else if (same != null) {
                            openMessage = same; playerIdentityValidated = true
                            if (autoplay && same.hasContent && !downloading) startPlayback(same)
                        }
                    }
                    if (!dialogShowing && openMessage == null) render()
                }
                if (readAgain && active) { readAgain = false; reload() }
            }
        }
    }
    private fun stateLine(snapshot: List<MailboxSync.Snapshot>): String {
        val relevant = if (selectedAccount == null) snapshot else listOfNotNull(stateByAccount[selectedAccount!!])
        val last = relevant.mapNotNull { it.lastSyncMs }.maxOrNull()
        val unread = visibleRows.count { !it.isRead }
        val label = when {
            readFailed || relevant.any { it.state == MailboxSync.State.OFFLINE } -> "Offline" + (last?.let { " · Last synced ${time(it)}" } ?: "")
            relevant.any { it.state == MailboxSync.State.SYNCING } -> "Connecting to carrier…"
            relevant.any { it.state == MailboxSync.State.NEEDS_ATTENTION } -> "Mailbox needs attention"
            relevant.any { it.state == MailboxSync.State.READY } -> {
                val synced = if (last == null) "Connected" else if (System.currentTimeMillis()-last < 120_000) "Synced now" else "Last synced ${time(last)}"
                if (unread > 0) "$unread unheard · $synced" else synced
            }
            else -> if (rows.isNotEmpty()) "$unread unheard · Saved messages" else "Voicemail"
        }
        return "●  $label"
    }
    private fun resetBody() {
        body.removeAllViews(); focusedRows.clear(); progress = null; currentTime = null; length = null; playGlyph = null; playbackHint = null
        root.setBackgroundColor(palette.page); topBar.setBackgroundColor(palette.bar); title.setBackgroundColor(palette.bar); title.setTextColor(palette.barText)
    }
    private fun render() {
        if (!::body.isInitialized || isFinishing || isDestroyed || dialogShowing) return
        val oldScroll = scroll.scrollY
        resetBody()
        if (openMessage != null) { drawPlayer(openMessage!!); return }
        title.text = "Visual Voicemail"; left.text = "Options"; center.text = ""; right.text = "Back"
        val snapshot = states; lastRenderedState = snapshot
        if (snapshot.isEmpty() && accounts.isNotEmpty()) {empty("Loading messages…","Checking mailbox status.");return}
        visibleRows = rows.filter { selectedAccount == null || source.matches(it, selectedAccount!!) }.filter { !unheardOnly || !it.isRead }
        val account = setupAccount
        val state = account?.let(::stateOf)
        val connected = snapshot.any { it.state in setOf(MailboxSync.State.READY, MailboxSync.State.SYNCING, MailboxSync.State.OFFLINE) }
        if ((mailboxSettings || !connected && visibleRows.isEmpty()) && account != null) {
            when (state) {
                MailboxSync.State.CHECKING -> { empty("Checking your mailbox…","Waiting for the carrier.\nThis usually takes a moment."); right.text="Cancel"; return }
                MailboxSync.State.REVIEW_HOST -> { reviewHost(account); return }
                MailboxSync.State.NEEDS_SETUP, MailboxSync.State.NEEDS_ATTENTION -> {
                    empty("Connect your mailbox","Listen directly in Phone without dialing. Your existing carrier mailbox is checked using SMS and mobile data.")
                    accountCard(account, if (state == MailboxSync.State.NEEDS_ATTENTION) "Check again" else "Check existing mailbox")
                    center.text = "Connect"; return
                }
                else -> if (mailboxSettings) {
                    empty("Carrier mailbox","SIM ${accounts.indexOf(account)+1} · ${if (connected) "Connected" else "Unavailable"}")
                    center.text = if (connected) "Inbox" else ""
                    return
                }
            }
        }
        if (!connected && visibleRows.isEmpty() && accounts.isEmpty()) {
            empty("Visual Voicemail unavailable","You can still call your voicemail. Connect a supported SIM to use this mailbox.")
            center.text = "Call voicemail"; return
        }
        body.addView(text(stateLine(snapshot),12f,palette.dim,true).apply {
            setPadding(dp(3),0,dp(3),0)
            val dot = if(snapshot.any { it.state == MailboxSync.State.OFFLINE || it.state == MailboxSync.State.NEEDS_ATTENTION })
                dpadCancelRed() else if(snapshot.any { it.state == MailboxSync.State.READY }) dpadSaveGreen() else palette.dim
            this.text=SpannableString(this.text).apply {setSpan(ForegroundColorSpan(dot),0,1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)}
        },LinearLayout.LayoutParams(-1,dp(22)))
        if (snapshot.any { it.state == MailboxSync.State.OFFLINE } && visibleRows.isNotEmpty()) {
            body.addView(text("Saved messages · Retry automatically",11f,palette.dim).apply {
                gravity=Gravity.CENTER; background=listCardBackground()
            },LinearLayout.LayoutParams(-1,dp(30)))
        }
        if (visibleRows.isEmpty()) {
            when {
                !loaded && !readFailed || snapshot.any { it.state == MailboxSync.State.SYNCING } -> empty("Loading messages…","No manual refresh needed.")
                readFailed || snapshot.any { it.state == MailboxSync.State.OFFLINE || it.state == MailboxSync.State.NEEDS_ATTENTION } -> empty("Could not sync messages","You can still call voicemail.")
                unheardOnly && rows.isNotEmpty() -> empty("No unheard voicemails","Show all messages in Options.")
                snapshot.any { it.state == MailboxSync.State.READY } -> empty("No voicemails","New messages appear here.")
                else -> empty("Visual Voicemail unavailable","You can still call voicemail.")
            }
            return
        }
        center.text = "Play"
        var previousDay = ""
        val indexOfSelected = visibleRows.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 }
            ?: selectedPosition.coerceIn(0,visibleRows.lastIndex)
        if (indexOfSelected !in displayedOffset until displayedOffset+32) displayedOffset = (indexOfSelected/32)*32
        displayedOffset = displayedOffset.coerceAtMost((visibleRows.lastIndex/32)*32)
        if (visibleRows.size > 32) body.addView(text("${displayedOffset+1}–${(displayedOffset+32).coerceAtMost(visibleRows.size)} of ${visibleRows.size}",11f,palette.dim))
        visibleRows.drop(displayedOffset).take(32).forEachIndexed { offset,row ->
            val index=displayedOffset+offset
            val group = day(row.date)
            if (group != previousDay) {
                previousDay = group
                body.addView(text(group,12f,palette.text,true).apply { setPadding(dp(3),0,0,0) },LinearLayout.LayoutParams(-1,dp(20)))
            }
            val card = LinearLayout(this).apply {
                orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL
                background=listCardBackground(); isFocusable=true; isClickable=true; applyDpadFocusHighlight(); setPadding(dp(4),dp(3),dp(4),dp(3))
            }
            card.addView(tape(25,if(row.isRead) palette.chip else palette.accent,if(row.isRead)palette.accent else android.graphics.Color.WHITE))
            val labels=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(6),0,dp(3),0) }
            labels.addView(text(name(row),14f,palette.text,!row.isRead).apply { maxLines=1; ellipsize=TextUtils.TruncateAt.END },LinearLayout.LayoutParams(-1,dp(20)))
            val sub=listOfNotNull(time(row.date),sim(row),if(row.id in pendingIds) "Change pending" else if(snapshot.any {it.state==MailboxSync.State.OFFLINE}) if(row.hasContent)"Saved audio" else "Not downloaded" else null).joinToString(" · ")
            labels.addView(text(sub,11f,palette.dim).apply { maxLines=1; ellipsize=TextUtils.TruncateAt.END },LinearLayout.LayoutParams(-1,dp(16)))
            card.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
            val side=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.END }
            side.addView(text(duration(row.durationSeconds),12f,if(row.isRead)palette.dim else palette.accent,!row.isRead))
            side.addView(text(if(row.isRead)"" else "●",11f,palette.accent,true).apply { gravity=Gravity.END })
            card.addView(side,LinearLayout.LayoutParams(-2,-2))
            card.contentDescription="${name(row)}, $sub, ${duration(row.durationSeconds)}${if(row.isRead)"" else ", unheard"}"
            card.setOnFocusChangeListener { _,has -> if(has){selectedId=row.id;selectedPosition=index} }
            card.setOnClickListener { selectedId=row.id; selectedPosition=index; openPlayer(row) }
            focusedRows[row.id]=card
            body.addView(card,LinearLayout.LayoutParams(-1,dp(44)).apply { bottomMargin=dp(4) })
        }
        val target=focusedRows[selectedId] ?: focusedRows[visibleRows[selectedPosition.coerceIn(0,visibleRows.lastIndex)].id]
        target?.requestFocus(); scroll.post { if(openMessage==null && target?.hasFocus()==true && target.top>=oldScroll && target.bottom<=oldScroll+scroll.height) scroll.scrollTo(0,oldScroll.coerceAtMost((body.height-scroll.height).coerceAtLeast(0))) }
    }
    private fun empty(heading:String,description:String) {
        val block=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_HORIZONTAL;setPadding(dp(8),dp(6),dp(8),dp(5))}
        block.addView(tape(40,palette.chip,palette.accent))
        block.addView(text(heading,17f,palette.text,true).apply {gravity=Gravity.CENTER;setPadding(0,dp(8),0,dp(6))},LinearLayout.LayoutParams(-1,-2))
        block.addView(text(description,13f,palette.dim).apply {gravity=Gravity.CENTER;setLineSpacing(dp(2).toFloat(),1f)},LinearLayout.LayoutParams(-1,-2))
        body.addView(block,LinearLayout.LayoutParams(-1,-2)); root.requestFocus()
    }
    private fun accountCard(account:PhoneAccountHandle,hint:String) {
        val card=text("SIM ${accounts.indexOf(account)+1}\n$hint",14f,palette.text,true).apply {
            setPadding(dp(8),dp(5),dp(8),dp(5));isFocusable=true;background=listCardBackground();applyDpadFocusHighlight()
            setOnClickListener { primary() }
        }
        body.addView(card,LinearLayout.LayoutParams(-1,-2).apply {topMargin=dp(6)}); card.minimumHeight=dp(44); card.requestFocus()
    }
    private fun reviewHost(account:PhoneAccountHandle) {
        val host=hosts[account]
        body.addView(text("Carrier server",17f,palette.text,true).apply {setPadding(dp(5),dp(7),dp(5),dp(8))},
            LinearLayout.LayoutParams(-1,-2))
        if(host!=null) {
            val card=LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL; background=listCardBackground()
                setPadding(dp(8),dp(8),dp(8),dp(8))
            }
            card.addView(text(host,14f,palette.text,true).apply {id=R.id.vvm_host},LinearLayout.LayoutParams(-1,-2))
            card.addView(text("SIM ${accounts.indexOf(account)+1} · TLS encryption",12f,palette.dim).apply {
                id=R.id.vvm_host_description;setPadding(0,dp(5),0,0)
            },LinearLayout.LayoutParams(-1,-2))
            body.addView(card,LinearLayout.LayoutParams(-1,-2).apply {setMargins(dp(3),0,dp(3),dp(8))})
        }
        body.addView(text("Allow Phone to connect to your carrier mailbox on this SIM.\n\nExisting messages and your mailbox will not be changed.",13f,palette.dim).apply {
            setPadding(dp(7),dp(4),dp(7),dp(4))
            gravity=Gravity.TOP; setLineSpacing(dp(1).toFloat(),1f)
        },LinearLayout.LayoutParams(-1,-2))
        root.requestFocus()
        left.text="Decline";center.text=if(host!=null)"Allow" else "";right.text="Back"
    }
    private fun selected() = visibleRows.firstOrNull { it.id==selectedId } ?: visibleRows.getOrNull(selectedPosition)
    private fun primary() {
        if (dialogShowing || actionBusy) return
        if(openMessage!=null){ togglePlayback();return }
        val account=setupAccount
        val state=account?.let(::stateOf)
        if (center.text=="Allow" && account!=null) { val host=hosts[account]?:return; work({ source.allow(account,host) }); mailboxSettings=false;return }
        if(center.text=="Connect" && account!=null){ connect(account);return }
        if(center.text=="Inbox"){mailboxSettings=false;render();return}
        if(center.text=="Call voicemail"){if(!source.call(selectedAccount)) toast("Could not call voicemail");return}
        if (state==MailboxSync.State.CHECKING && center.text.isEmpty()) return
        selected()?.let(::openPlayer)
    }
    private fun connect(account:PhoneAccountHandle) {
        confirm("Check existing mailbox",getString(R.string.vvm_mailbox_status_confirm),"Connect") {
            fun request(){work({source.check(account)})}
            if(source.smsAllowed())request() else handlePermission(PERMISSION_SEND_SMS) { allowed ->
                if(allowed && source.smsAllowed() && !isFinishing && !isDestroyed)request() else toast(getString(R.string.vvm_mailbox_permission_denied))
            }
        }
    }
    private fun work(action:()->Boolean, after:(Boolean)->Unit={ if(!it)toast("Could not complete this action") }) {
        if(actionBusy)return
        actionBusy=true
        ensureBackgroundThread {
            val ok=runCatching(action).getOrDefault(false)
            runOnUiThread { actionBusy=false; if(active){after(ok);reload();if(openMessage==null)render()} }
        }
    }
    private fun toast(value:String)=Toast.makeText(this,value,Toast.LENGTH_SHORT).show()
    private var dialogShowing=false
    private fun confirm(heading:String,message:String,positive:String,action:()->Unit) {
        if(dialogShowing)return;dialogShowing=true
        val dialog=AlertDialog.Builder(this).setTitle(heading).setMessage(message)
            .setNegativeButton("Cancel",null).setPositiveButton(positive){_,_->action()}.create()
        dialog.setOnDismissListener {dialogShowing=false;if(active && openMessage==null)render()}
        dialog.show();dialog.applyOwnedKeypadWindow(this);dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
    }
    private fun menu(heading:String, items:List<Pair<String,()->Unit>>) {
        if(dialogShowing||items.isEmpty())return;dialogShowing=true
        val radio=ArrayList(items.mapIndexed { index,item->RadioItem(index,item.first) })
        DpadRadioGroupDialog(this,radio,-1,when(heading){"Message options"->R.string.vvm_message_options;"Voicemail options"->R.string.vvm_inbox_options;else->R.string.vvm_choose_sim},cancelCallback={dialogShowing=false; if(openMessage==null)render()}) { value->
            dialogShowing=false;items.getOrNull(value as Int)?.second?.invoke()
        }
    }
    private fun options() {
        if(dialogShowing)return
        val message=openMessage
        if(message!=null){messageOptions(message);return}
        if(left.text=="Decline"){mailboxSettings=false;setupAccount?.let {account->confirm("Decline carrier server","Do not connect to this carrier mailbox?","Decline"){work({source.forget(account);true})}};return}
        val account=setupAccount
        val options=mutableListOf<Pair<String,()->Unit>>()
        options.add("Refresh messages" to {refresh(true);reload()})
        options.add((if(unheardOnly)"Show all messages" else "Show unheard only") to {unheardOnly=!unheardOnly;selectedId=null;selectedPosition=0;render()})
        if(accounts.size>1)options.add(("SIM: "+(selectedAccount?.let{"SIM ${accounts.indexOf(it)+1}"}?:"All")) to {
            menu("Select SIM",listOf("All" to {selectedAccount=null;render()})+accounts.mapIndexed { index,a->"SIM ${index+1}" to {selectedAccount=a;setupAccount=a;render()} })
        })
        options.add("Call voicemail" to {if(!source.call(selectedAccount))toast("Could not call voicemail")})
        options.add((if(mailboxSettings)"Open messages" else "Voicemail settings") to {mailboxSettings=!mailboxSettings;render()})
        if(accounts.size>1) options.add("Choose SIM" to {menu("Choose SIM",accounts.mapIndexed { i,a -> "SIM ${i+1}" to {setupAccount=a;render()} })})
        if(mailboxSettings && account!=null) options.add("Forget mailbox access" to {confirm("Forget mailbox access",getString(R.string.vvm_mailbox_forget_confirm),"Forget"){work({source.forget(account);true})}})
        menu("Voicemail options", options)
    }
    private fun messageOptions(message:Voicemail) {
        val list=mutableListOf<Pair<String,()->Unit>>()
        if(message.number.isNotBlank())list.add("Call back" to {interruptPlayback();startCallIntent(message.number)})
        list.add((if(message.isRead)"Mark as unread" else "Mark as read") to {work({source.mark(message,!message.isRead)})})
        list.add("Message details" to {confirm("Message details",listOf(name(message),message.number,day(message.date)+", "+time(message.date),sim(message).orEmpty(),duration(message.durationSeconds),if(message.isRead)"Heard" else "Unheard").filter{it.isNotBlank()}.joinToString("\n"),"OK"){}})
        list.add("Delete voicemail" to {confirm("Delete voicemail","Delete this message from your voicemail?","Delete"){interruptPlayback();work({source.delete(message)}) {ok->if(ok){openMessage=null;reload();render()}else toast("Could not delete voicemail")}}})
        list.add("Speaker: ${if(speaker)"On" else "Off"}" to {speaker=!speaker;if(!player.route(speaker)){speaker=!speaker;toast("Audio route unavailable")};updatePlayer()})
        menu("Message options",list)
    }
    private fun openPlayer(row:Voicemail) {
        releasePin();ensurePin(row);selectedId=row.id;openMessage=row;playerIdentityValidated=true;playerError=null;autoplay=true;drawPlayerScreen()
        if(row.hasContent)startPlayback(row) else {
            downloading=true;drawPlayerScreen()
            work({source.download(row)}){ok->
                downloading=false
                if(openMessage?.identity!=row.identity)return@work
                if(!ok){autoplay=false;releasePin();playerError="Could not download voicemail";drawPlayerScreen()}
                else {reload();drawPlayerScreen()}
            }
        }
    }
    private fun startPlayback(row:Voicemail) {
        if(!active||!autoplay||!playerIdentityValidated||CallManager.getPrimaryCall()!=null)return
        autoplay=false;ensurePin(row)
        if(!player.start(this,source.audio(row),speaker,{active && openMessage?.identity==row.identity && source.valid(row)}, {
            if(!row.isRead) ensureBackgroundThread {source.mark(row,true)}
            updatePlayer();reload()
        },{ playerError="Could not play voicemail";updatePlayer() }, {if(!player.ownsAudio)releasePin();updatePlayer()})) {releasePin();playerError="Could not play voicemail"}
        updatePlayer()
    }
    private fun drawPlayerScreen(){resetBody();openMessage?.let(::drawPlayer)}
    private fun drawPlayer(row:Voicemail) {
        title.text="Voicemail";left.text="Options";right.text="Back"
        val block=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_HORIZONTAL;setPadding(dp(6),dp(3),dp(6),dp(4))}
        block.addView(tape(34,palette.chip,palette.accent))
        block.addView(text(name(row),17f,palette.text,true).apply{gravity=Gravity.CENTER;maxLines=1;ellipsize=TextUtils.TruncateAt.END},LinearLayout.LayoutParams(-1,dp(22)))
        block.addView(text(listOfNotNull(row.number.takeIf{it.isNotBlank()},sim(row)).joinToString(" · "),12f,palette.dim).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,dp(16)))
        block.addView(text(day(row.date)+", "+time(row.date),12f,palette.dim).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,dp(16)))
        body.addView(block,LinearLayout.LayoutParams(-1,-2))
        val controls=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(dp(12),dp(3),dp(12),dp(4));background=listCardBackground()}
        progress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=1000;progressTintList=android.content.res.ColorStateList.valueOf(palette.accent)}
        controls.addView(progress,LinearLayout.LayoutParams(-1,dp(11)))
        val times=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        currentTime=text("0:00",12f,palette.dim);length=text(duration(row.durationSeconds),12f,palette.dim).apply{gravity=Gravity.END}
        times.addView(currentTime,LinearLayout.LayoutParams(0,dp(15),1f));times.addView(length,LinearLayout.LayoutParams(0,dp(15),1f));controls.addView(times)
        val buttons=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        buttons.addView(text("‹‹ 5s",13f,palette.text,true).apply{gravity=Gravity.CENTER;setOnClickListener{player.seek(-5000)}},LinearLayout.LayoutParams(0,dp(36),1f))
        playGlyph=text("▶",21f,palette.text,true).apply{
            gravity=Gravity.CENTER; isFocusable=true;defaultFocusHighlightEnabled=false;ShomerFocus.keepOwn(this)
            background=circle(palette.focusFill).apply {setStroke(dp(2).coerceAtLeast(2),palette.accent)}
            setOnClickListener{togglePlayback()}
        }
        buttons.addView(playGlyph,LinearLayout.LayoutParams(dp(36),dp(36)))
        buttons.addView(text("5s ››",13f,palette.text,true).apply{gravity=Gravity.CENTER;setOnClickListener{player.seek(5000)}},LinearLayout.LayoutParams(0,dp(36),1f));controls.addView(buttons)
        body.addView(controls,LinearLayout.LayoutParams(-1,-2))
        playbackHint=text("",11f,palette.dim).apply{gravity=Gravity.CENTER;setPadding(0,dp(4),0,0)}
        body.addView(playbackHint,LinearLayout.LayoutParams(-1,-2));playGlyph?.requestFocus();scroll.scrollTo(0,0);updatePlayer()
    }
    private fun updatePlayer() {
        if(openMessage==null)return
        val playing=player.playing
        center.text=if(playing)"Pause" else if(downloading||autoplay)"Loading…" else "Play"
        playGlyph?.text=if(playing)"Ⅱ" else "▶"
        val total=player.duration.takeIf{it>0}?:((openMessage!!.durationSeconds.coerceAtMost(Int.MAX_VALUE/1000L))*1000).toInt()
        val at=player.position
        progress?.progress=if(total>0)(at.toLong()*1000/total).toInt().coerceIn(0,1000) else 0
        currentTime?.text=duration(at/1000L);length?.text=duration(total/1000L)
        playbackHint?.text=playerError?:if(downloading||autoplay)"Downloading audio…" else "Left / Right seek · OK ${if(playing)"pause" else "play"}"
    }
    private fun togglePlayback() {
        if(downloading||autoplay||!playerIdentityValidated)return
        if(player.ownsAudio){player.toggle();updatePlayer();return}
        val row=openMessage?:return
        if(row.hasContent){playerError=null;autoplay=true;startPlayback(row)}
        else openPlayer(row)
    }
    private fun interruptPlayback(){autoplay=false;downloading=false;player.stop();releasePin();if(openMessage!=null)updatePlayer()}
    private fun goBack(){if(openMessage!=null){interruptPlayback();openMessage=null;render()}else if(mailboxSettings){mailboxSettings=false;render()}else finish()}
    override fun dispatchKeyEvent(event:KeyEvent):Boolean {
        val down=event.action==KeyEvent.ACTION_DOWN
        if(event.keyCode==KeyEvent.KEYCODE_ENDCALL){if(down)interruptPlayback();return super.dispatchKeyEvent(event)}
        if(openMessage!=null && event.keyCode in listOf(KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT)){
            if(down)player.seek(if(event.keyCode==KeyEvent.KEYCODE_DPAD_LEFT)-5000 else 5000);updatePlayer();return true
        }
        val action=when(event.keyCode){KeyEvent.KEYCODE_SOFT_LEFT,KeyEvent.KEYCODE_MENU->::options;KeyEvent.KEYCODE_SOFT_RIGHT,KeyEvent.KEYCODE_BACK->::goBack
            KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_NUMPAD_ENTER->::primary;else->null}
        if(action!=null){if(!down&&!event.isCanceled)action();return true}
        if(openMessage==null && event.keyCode in listOf(KeyEvent.KEYCODE_DPAD_UP,KeyEvent.KEYCODE_DPAD_DOWN) && visibleRows.isNotEmpty() && focusedRows.isNotEmpty()){
            if(down){val index=visibleRows.indexOfFirst{it.id==selectedId}.coerceAtLeast(0)
                val target=visibleRows[(index+if(event.keyCode==KeyEvent.KEYCODE_DPAD_UP)-1 else 1).coerceIn(0,visibleRows.lastIndex)]
                if (focusedRows[target.id] == null) {selectedId=target.id;selectedPosition=visibleRows.indexOf(target);render()} else focusedRows[target.id]?.requestFocus()}
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}
