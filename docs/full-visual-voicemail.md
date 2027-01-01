# Full carrier visual voicemail: implementation boundary

This branch improves the existing Android voicemail provider reader. It does not
enroll a subscription or implement carrier mailbox transport. The protected
legacy-carrier voicemail indication is independent. Keep that fix and ordinary
MWI working when mailbox access is unavailable, disabled, or not offered.

## Verified references

- Stock GcsDialer `dialer/res/xml/vvm_config.xml`: CVVM and VVM3 profiles, OEM
  MCC/MNC fallbacks and source-defined protocol/prefix/port. No inbound sender
  allowlist in stock `OmtpVvmCarrierConfigHelper.activateSmsFilter()`.
- Stock `com/android/voicemail/impl/ActivationTask.smali` blob ee693e08:
  activation/status exchange, account enrollment and provider status.
- Stock `sms/OmtpMessageReceiver.smali` blob 25d9d7fb:
  account-specific SYNC/STATUS handling; legacy mode when client disabled.
- Stock `sync/OmtpVvmSyncService.smali` blob b6fd16b6;
  `imap/ImapHelper.smali` blob 147a35a2: server metadata reconciliation,
  per-message audio, upload flags, quota and archival.
- Stock `protocol/Vvm3Protocol.smali` blob 0082ad31 and
  `Vvm3Subscriber.smali` blob 5d7a9884: account subscription and setup,
  including potentially changing PIN and language. Do not port automatic
  subscription, PIN/language changes or quota-driven delete/archive.
- Stock manifest: protected VisualVoicemailService with BIND_VISUAL_VOICEMAIL_SERVICE;
  fetch receiver protected by READ_VOICEMAIL; INTERNET and ACCESS_NETWORK_STATE.
- AOSP Android11-compatible [activation](https://android.googlesource.com/platform/packages/apps/Dialer/+/2ca4318cc1ee57dda907ba2069bd61d162b1baef/java/com/android/voicemail/impl/ActivationTask.java),
  [sync](https://android.googlesource.com/platform/packages/apps/Dialer/+/2ca4318cc1ee57dda907ba2069bd61d162b1baef/java/com/android/voicemail/impl/sync/OmtpVvmSyncService.java),
  [provider](https://android.googlesource.com/platform/packages/providers/ContactsProvider/+/refs/heads/android11-mainline-media-release/src/com/android/providers/contacts/VoicemailContentTable.java).

## Stage 1 — account enrollment, explicit opt-in

A new settings item should be exposed only with a real carrier client. List
enabled call-capable SIM accounts, no assumed single default. Per account keep
disabled by default, eligibility unknown/unsupported, checking, provisioning
required, enrolled, offline, retryable error, blocked, and consent revoked.
Persist consent to the account identity (not just SIM slot); reject account
replacement, role changes, carrier config changes, user lock, or disabled SIM.
No network activity while disabled. Display carrier-specific unsupported
reason; ordinary dial fallback stays available. Preserve the original legacy
VVM indication path where applicable.

Use Android-identifiable CarrierConfig plus exact source-proven OEM fallback
where appropriate. Never deduce a carrier merely from a message or a forwarded
number; never assume every MVNO has the parent carrier's mailbox service.
Obtain explicit per-SIM consent before protocol-defined status/activation SMS
or cellular traffic. Explain that messages/data charges and account changes
may apply; already enrolled and subscription required are different states.
Use protected VisualVoicemailService/Telephony APIs instead of generic SMS
permission where supported. Do not auto-subscribe, alter PIN, bypass carrier
eligibility, or activate a competing carrier handler. Status response must
match per-SIM outstanding request; validate carrier, prefix and known fields.
Never log the raw payload or accept arbitrary destinations/URLs. Credentials
only in encrypted credential-encrypted local storage, never backup/export.

## Stage 2 — read-only metadata and audio

After explicit enrollment, implement the OMTP/VVM3/CVVM protocol subset
verified against AOSP and supported by the actual carrier. First ship read-only
metadata with controlled mailbox fixtures; use a reviewed TLS-only IMAP
transport with hostname validation, carrier-approved host policy, bounded
timeouts/retries/size/message count, and the selected SIM's mobile network
where required. Reject incompatible TLS/auth instead of sending credentials
in plaintext or substituting arbitrary networks. No browser or other web
access. Review added Internet/network permissions and existing ROM restrictions
before enabling them. On role loss or SIM replacement immediately stop network
jobs and prevent continued access.

Use source-scoped VoicemailContract insert/status URIs and include source
package, component/account, server UIDVALIDITY + UID and metadata. Read-only
metadata synchronization has no remote mutations. Treat server text and MIME
as untrusted. Bound duration, attachment and transcription; never execute
markup, attachments or server instructions. On-device audio fetch for explicit
selected message only; stream via provider output safely, validate type and
limit bytes, close partial data on failure; no app data in public storage,
telemetry, or diagnostic exports. Mark HAS_CONTENT only after a complete
validated fetch. Revalidate identity before playback and preserve dial fallback.

## Stage 3 — read/delete synchronization

Only enable remote mutations for authenticated enrolled accounts with a
validated transport. Provider DIRTY is not sufficient when the UI and source
are the same package: Android can default own-source DIRTY to zero and
physically delete own rows. Add a bounded durable local journal with unique
operation ID, account, mailbox generation/UIDVALIDITY, stable server UID,
desired action and state pending/in-flight/confirmed/retryable/failed.
Each operation must be bound to the exact selected message. For read-state,
create pending intent only upon user mark-heard or playback start; delete only
after explicit confirmation. Keep tombstone metadata private until server
confirmation. Recheck current enrollment/account/UIDVALIDITY before execution;
stale pending rows become failed, never retarget after account or UID changes.
An uncertain response is not proof of deletion; reconcile server flags and
display pending/failed, no blind repeat over a different UID. After verified
remote confirmation, reconcile the exact provider row and clear journal entry.
No delete-all, auto-delete quota policy, or automatic archive.

## Acceptance gates

- Normal MWI and legacy VVM for supported carriers, independent of full VVM.
- Disabled/unsupported/account/permission/network error states are honest, no
  active placeholder; no new SMS or connections without per-SIM opt-in.
- Real protected delivery on emulator where possible; malformed or forged
  status/SYNC, wrong SIM/account, stale UID, wrong certificate/host, rejected
  auth, network loss, offline/lost role/reboot/upgrade handling.
- Synthetic controlled mailbox fixture: metadata listing, exact payload,
  read-state and confirmed selected deletion; negative cross-account and
  same caller/time identity tests, canceled/uncertain delete, stale UIDVALIDITY,
  retries without duplication, no ordinary SMS regression.
- Recognizable keypad-native UI with Light/Dark/System; list, play, status,
  single-item confirmation, cancel, and dial. Existing no Phone badge policy.
- On actual carrier handset: confirm eligibility, actual authorized enrolled
  mailbox metadata and playback, read state and explicitly chosen test-message
  delete only. Do not claim generic carrier compatibility from fixtures.

## Experimental implementation (private candidate, not a release)

The subsequent local candidate implements a deliberately narrow VVM3 mailbox
client against the source-proven TCL legacy VVM3 SIM profile. It is not a
universal OMTP/CVVM client, and cannot prove actual carrier eligibility.

- Phone options > Visual Voicemail > Carrier mailbox (test) exposes eligible
  physical SIM accounts. Checking an existing mailbox requires explicit
  confirmation and sends only the stock VVM3 `STATUS` to the OEM configured
  number/port. No activation, subscription, general SMS capability or background
  retries. Protected service accepts a STATUS response within a two-minute
  same-account boot/subscription/profile window. Only initialized status R/0.
- The complete numeric username before @ must match one consistent current
  framework-provided NANP SIM phone number. If unavailable/mismatched, do not
  persist or authenticate. Even a syntactically valid SMS is not an authenticated
  sender. The server must be under an independently verified carrier-controlled
  domain, imsvm.com or vzims.com, and the user explicitly reviews the hostname
  before access. Verizon's own OneTalk network documentation identifies those
  domains for carrier voicemail; it does not establish consumer/MVNO mailbox
  eligibility. Never extend the allowlist based on an incoming SMS alone.
- Default Android TLS trust + HTTPS endpoint identity verification, TLS 1.2/1.3,
  direct port 993 or required STARTTLS on port 143. No plaintext login or
  arbitrary hosts. LOGIN over TLS is the first supported auth mechanism;
  incompatible or proprietary authentication fails closed. No real account
  was contacted. OMTP status credentials sent by SMS have known risk (CERT
  VU#383864); source whitelisting/line matching/pending review reduce risk but
  cannot cryptographically authenticate the SMS itself.
- Credentials encrypted per account using AndroidKeyStore AES/GCM, matching
  account/subscription/carrier fingerprint in associated data, stored in
  credential-protected app preferences, randomized enrollment scope. App
  backup already disabled. No raw SMS or credentials recorded/exported.
  Explicit Forget, role loss, SIM removal revoke credentials + consent,
  cancel queued operations and hide/purge only their local downloaded cache.
  Connection checks authorization/network approximately every 250 ms and
  terminates at bounded socket/deadline.
- New manifest permissions exactly INTERNET, ACCESS_NETWORK_STATE,
  CHANGE_NETWORK_STATE. These are broad platform capabilities, not limited by
  permission declaration itself; a separate release review must approve them.
  The implemented feature requests Android 30+ selected-subscription cellular
  INTERNET network using TelephonyNetworkSpecifier; no process-wide default
  routing, browser, non-carrier host fallback or cleartext credentials.
  Carrier may require specific APN, supported TLS/auth and correct active
  SIM data session; those cannot be guaranteed. Existing alert path independent.
- Manual EXAMINE/UID SEARCH, exact UIDVALIDITY + UID metadata listing, bounded
  BODYSTRUCTURE and header retrieval, verified source-owned provider row
  identity and manual audio fetch. Conservative subset of MIME with one
  recognized base64 audio part and magic-byte validation. 500 messages,
  32 KiB metadata header, 8 MiB raw message, 5 MiB decoded audio, at most
  20 downloaded audio entries. Complete authoritative UID search permits
  pruning obsolete **local cache only**. Unsupported response shapes fail
  without making a remote mutation. No automatic background sync implemented.
- Exact selected read action or playback starts a durable per-message
  mutation intent. CID/UIDVALIDITY/UID and exact active enrollment scope
  checked before use. Confirmed delete only if SELECT returns READ-WRITE
  and server advertises UIDPLUS: exact UID STORE Deleted then UID EXPUNGE
  exact UID, verify missing UID; never mailbox-wide EXPUNGE or CLOSE.
  Mark-seen verifies exact UID flag. Pending/uncertain operation remains
  visible and stored until explicit retry/confirmed server + provider update,
  or consent revoked. No automatic retry or remote mutation from refresh.

Host tests exercise actual local STARTTLS/implicit TLS synthetic servers,
valid certificate/hostname plus wrong-host rejection, no LOGIN without
STARTTLS, exact UID/UIDVALIDITY metadata/audio, targeted read + delete, and
missing UIDPLUS refusal. The new Kotlin helper/UI/service code compiles
against official Android 36 API using minimal existing-app collaborator
stubs; not a full Gradle app build or Android provider/Keystore test.
Production/native gates still required: full app build with actual dependencies,
emulator keypad and provider tests (source scoping, local cache cleanup and
pending journal interruption), protected service + exact account Android
fixtures, permission review, and physical same-carrier enrollment/listen/read/
delete of owner-selected test message. Integrate confirmed later legacy-clear
fix and remove temporary diagnostics only after testing and before release.

### 0.1.23 owner-approved diagnostic trial integration
The owner approved the exact three network permissions and asked to retain
and expand diagnostics. This branch integrates the full trial onto the
0.1.22 clear-diagnostic source (no diagnostic removal). Fixed categories
cover profile availability, status request/reply/validation, credential save
outcome, explicit host approval/revocation, selected network, TLS/auth,
sync/audio/mutation outcome; no raw inputs or timestamps/identifiers
are appended. Production setup is available only for a known eligible SIM.
Debug-only protected fixture uses the real UI dialogs with a pure in-memory
fake access interface: zero carrier telephony/network calls. Android provider
fixture writes disposable own-source rows, tests stale UID and mutation
journal scope, then removes only those local fixtures. The actual optimized
APK tests the Settings entry on an unsupported emulator without initiating
a carrier operation. CI uses a temporary synthetic CA in the host JVM only;
no private test certificate or production signing credential is retained.

### 0.1.25 status-request review
- Owner authorized SEND_SMS specifically for the existing VVM status operation. Android 11 PhoneInterfaceManager requires both the default visual-voicemail package and SEND_SMS for sendVisualVoicemailSmsForSubscriber; the old app declared neither SEND_SMS nor a sent callback. This explains the synchronous request failure on API 30.
- TCL stock Vvm3MessageSender emits exactly STATUS using the account-specific OmtpMessageSender; verified stock config uses port 0 and destination 900080006200. No activation/deactivation commands, normal SMS API, PIN operations or new receiver privilege added.
- Android 11 DefaultPermissionGrantPolicy includes SMS permissions for the default system dialer. Store 0.1.10 uses default PackageInstaller.SessionParams (Android 11 defaults to restricted-permission allowlisting). Existing user decisions still apply. If not granted, the request UI asks using the normal Android runtime permission dialog after explicit consent; no request when denied.
- One private immutable one-shot sent PendingIntent, random request ID, selected SIM identity, current boot and bounded response window. Redacted result classification and timeout; no status content, numbers, credentials, tokens or exception messages exported. A late send result cannot override an accepted carrier reply or a newer request.
- Full genuine carrier response, mailbox TLS and authentication cannot be reproduced by synthetic emulator; preserve conservative endpoint, account, credential and TLS validation rather than guessing or weakening it.

## 0.1.27 physical negotiation follow-up

On the owner’s actual 0.1.26 handset, two selected-SIM DNS and TCP connections
succeeded, one redacted IMAP greeting succeeded, and the subsequent CAPABILITY
command failed before STARTTLS or authentication was attempted. The remaining
snapshot was still in progress. This does not identify the carrier reply.

Independently inspected the stock T408DL GcsDialer APK (Git blob
6c1daa295e97537896b54c01b97c73cbcbf24c87): ImapConnection.sendCommand creates
its tag with AtomicInteger.incrementAndGet then Integer.toString; MailTransport
uses 10-second connect and 60-second read timeout. Source-backed compatibility
now uses decimal tags and 60-second read limits capped by the existing operation
deadline. Fixed-enum diagnostic categories distinguish NO/BAD/BYE/EOF,
malformed reply, unexpected tag, empty capability and socket errors; no raw
server responses, credentials or extra network endpoints. TLS and approved
host/port requirements unchanged. No actual carrier request was made by the
development environment; physical compatibility must be retested.

The broader stock comparison identified another incompatibility after
negotiation: its doLogin selects AUTH=DIGEST-MD5 when the server advertises
it. The previous client only implemented LOGIN, so even a successful STARTTLS
could still fail at a carrier requiring SASL. Implemented the legacy stock
RFC 2831 auth-qop exchange **only within an already authenticated and
hostname-validated TLS connection**, with a strict ASCII bounded challenge,
fresh 192-bit client nonce, verified server rspauth, exact tagged completion,
and no plaintext or downgrade fallback. MD5 here is a legacy carrier SASL
compatibility mechanism, not the TLS trust or credential-storage primitive.
Fixtures include independent digest vectors and a complete trusted synthetic
TLS/DIGEST mailbox journey (metadata/audio). Also recognize legal atom as
well as quoted audio BODYSTRUCTURE entries, common RFC 5322 date variants,
and single-part base64 audio with unchanged MIME signature checks.
Unknown mechanisms, absent TLS, untrusted certificates, unexpected message
identities or unsafe MIME continue to fail closed. No new permissions or
network destinations; real carrier support cannot be guaranteed from fixtures.

Further original stock evidence: GcsDialer classes.dex includes
`1:* NOT DELETED`, `UID FETCH %s (%s)`, `INTERNALDATE`, `RFC822.SIZE`,
and exact `BODY.PEEK[HEADER.FIELDS (date subject from content-type to cc
message-id content-duration)]`; matching AOSP ImapFolder.getMessages and
fetchInternal confirm the semantics. Use the stock search and envelope
request (still EXAMINE unless user explicitly chooses a mutation), and
parse top-level bounded FETCH attribute lists irrespective of literal order.
Quoted/nested attachment parameters can never stand in for UID/FLAGS.
Check the returned literal body section and exact UID, reject duplicate keys.
Use valid INTERNALDATE only as an authenticated fallback if the message Date
is unavailable/invalid. Stock getMessageOrNull scans direct multipart audio;
our direct multipart path retains unique audio and signatures, with bounded
single-part audio additionally supported. Unknown nested formats are not
silently executed. Stock may EXPUNGE on close; intentionally refuse broad
EXPUNGE and use UIDPLUS for the explicitly selected deletion only. Stock digest
URI uses imap/<transport host>, realm defaults empty, qop auth, nc=1, then
verified rspauth and empty final response. Ambiguous repeated realms,
unsupported charset/auth-conf, malformed challenges fail closed rather than
guess. Synthetic real TLS fixture returns stock metadata fields out of order,
with BODYSTRUCTURE after header literal, and validates the actual audio fetch.


## 0.1.28 physical transport recovery

Actual 0.1.27 handset accumulated three successful DNS/TCP/greeting attempts
but CAPABILITY still failed before any encryption or authentication. The new
fixed diagnostic identified SocketException, not a protocol rejection or
read timeout; the server's response content is unknown. Stock GcsDialer
MailTransport.open creates a selected-network socket, uses the same DNS
function, 10-second TCP connect, 60-second read and decimal command tags.
Stock VvmNetworkRequestCallback requests capability INTERNET (12) and the
selected cellular subscription for its VVM3 profile. The actual Verizon block
of the stock binary XML has no SSL-port override (a different carrier does).
No evidence supports arbitrary alternate server, APN, network or port.

RFC 3501 7.2.1 permits using an explicit greeting CAPABILITY response code.
If STARTTLS is present, perform it directly, otherwise request CAPABILITY.
After standard attempts fail at a socket/EOF/timeout before TLS, retry the
same already approved hostname/port across at most three resolved addresses,
including an alternate address family if present. One extra STARTTLS-first
connection is allowed only on an address that actually greeted and then
failed during the clear CAPABILITY transport exchange. No retry after a
protocol rejection, initial certificate/TLS attempt, or auth attempt. No
credentials until verified TLS and fresh post-TLS CAPABILITY. No insecure
LOGIN, port substitution, automatic subscription, or pin changes.

One monotonic 90-second deadline covers selected-SIM acquisition, bounded
DNS wait, all connect attempts and mailbox commands. A timer closes the active
socket on expiry; the resolver job cannot make a downstream connection.
Immediate approval-scope/host checks and network-loss socket closure preserve
revocation; periodic account/SIM/Keystore revalidation uses one consistent
approval snapshot rather than duplicate decrypts. Diagnostics export fixed
event categories for address family, greeting capability, write/flush/read/
timeout setup, reset/pipe/closed/other and coarse first-command timing only
(no DNS names, IP addresses, replies, exception messages or credentials).

Host fixtures reproduce the exact greeting/reset and EOF boundaries then
complete a second connection through verified TLS, SASL or LOGIN, UID list,
metadata and audio. CI requires these and existing negative-certificate
and UIDPLUS tests to actually execute. Real carrier TCP behavior and genuine
certificate/credential acceptance remain a physical-device validation.


## Production inbox and automatic synchronization (0.1.29)

Design A separates enrollment from normal mailbox operation. Existing
approved accounts keep the exact 0.1.28 selected-SIM TLS transport, credentials
and host/port. The new UI may request a single explicitly confirmed STATUS
through the existing exact carrier API; the protected STATUS callback only
stores pending credentials and notifies the setup screen. It cannot authorize
a host or activate/subscribe/change PIN. User review of the verified host
enables that scope and immediately queues the initial mailbox list. No
background STATUS SMS, new endpoint, certificate exception, or permission
was added.

A private system JobService and one serialized queue persist only a random
enrollment scope, request generation, last successful sync, unread count,
next due time and bounded retry state. Events: protected validated NM/MBU
(or supported MBOXUPDATE), service connection, boot/package replacement,
carrier configuration, stale app/open inbox, manual Refresh and exact user
mutation. No periodic poll or permanent foreground service. Active work
coalesces; duplicate carrier messages cannot indefinitely postpone a request,
defeat retry backoff or immediately reopen a new connection after a
superseded result. A 30-second normal event cooldown, 3-second debounce,
bounded exponential retry and five-failure attention stop protect battery.
Manual refresh can retry explicitly. Job stop and consent/SIM/role removal
cancel the precise socket and resolver wait. Pending work and old cache
cannot cross an enrollment scope or subscription identity.

Only a complete authenticated UID snapshot with one exact metadata result
for every requested UID is authoritative. Missing metadata, duplicate or
wrong identities and provider failures preserve last-known unread state;
no empty-mailbox inference from a failed first fetch. The captured request
generation and approval are checked at the final commit, serialized with
protected carrier-event invalidation and immediate positive notification.
An older in-flight snapshot cannot erase a newer positive notification.
Approved mailbox clearing waits for a complete current snapshot; unapproved
accounts retain the previously proven legacy compatibility notification
path. Independent positive traditional MWI still wins. Same per-SIM channel,
user dismissal token, privacy, no Phone badge. Notification taps for approved
accounts enter the inbox; regular dial fallback remains available in UI.

Provider cache stays own-source and scope/UIDVALIDITY/UID exact. Cached
metadata remains available offline for the same approved account. Only
complete authenticated snapshot pruning or explicit confirmed deletion
removes a voicemail row; failed/partial network fetches cannot prune.
The 20-file audio bound now evicts only an unpinned own-source cached audio
file after replacement content is ready, retaining its metadata. Playback
pins and fresh HAS_CONTENT checks avoid evicting a current message. No
automatic audio prefetch or remote deletion. Heard is marked only by the
existing user-started playback/action and may replay exact idempotent READ
journal intent on a subsequent authenticated sync; ambiguous DELETE and
explicit UNREAD are never automatically replayed. Explicit unheard uses
exact UID STORE -FLAGS.SILENT (\Seen) and readback. A complete authoritative
UID list can retire obsolete local journal entries without a server mutation.

Host fixtures require actual verified TLS and new unread, retry/cancel,
generation/cooldown and partial snapshot tests. The existing native carrier
fixture adds exact provider read/unread/delete identity, enrolled alert
retention until snapshot, independent SIM alert clearing, durable journal
scope isolation and private JobService manifest check. The real carrier is
not contacted by these tests; physical sync/playback and timing remain
the final hardware acceptance.
