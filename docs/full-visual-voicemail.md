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
