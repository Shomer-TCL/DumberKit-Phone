# Phone baseline-profile research (capture only, not a release)

Base: published and physically accepted Phone 0.1.29 source
`0a5f7fa1b80a812833b8891c202089dc3ec5bf08`.

The exact release APK already has a library-derived P-format ART profile:
baseline.prof 7,835 bytes, baseline.profm 1,142 bytes. Decoding the profile
against the APK's single classes.dex CRC 0x7fe0f22d gives 2,040 classes and
7,435 distinct method IDs (7,280 hot), of 34,168 DEX method IDs. No visible
un-obfuscated com/shomer/phone method owner appeared in the existing profile;
R8 mapping is not available, so that is not proof of zero app code. There
is no app-owned baseline-prof.txt or startup-prof.txt in the exact source,
and the FOSS runtime dependency lock includes ProfileInstaller 1.4.0.
Do not add another ProfileInstaller or blindly include entire app packages.

## Capture (internal research branch only)

Android's official manual collection guide requires a non-minified,
non-debuggable release, a rooted AOSP emulator on API 33 or earlier, disabled
automatic profile installation, cleared compilation state, actual critical
journeys, saved profile and a profman dump:
https://developer.android.com/topic/performance/baselineprofiles/manually-create-measure

The existing Android e2e workflow has a new **manual** profile_capture input
for this research branch, not for a production publication. It builds one
FOSS release-shaped capture APK with `-PshomerProfileCapture=true`, deliberately
disabling R8 and resource shrinking, preserving the same exact locked FOSS
release dependency configurations and application ID. Only a disposable debug
key may sign it; production signing variables or keystore configuration and
any other requested Gradle task fail. Actual APK debuggable=false, package ID,
signing identity, SHA-256 and source/run IDs are verified. Its artifact name
does not match any production release artifact.

On a **wiped**, rooted, radio-disabled API30 AOSP emulator, the native job
creates synthetic accountless contacts and ordinary call-log rows (no calls
or SMS), then exercises the production Phone launcher, named recent calls,
number-history read-only action, Contacts, Favorites, warm dialpad lookup
and the real unsupported-emulator voicemail toolbar entry. It never uses
debug fixture Activities to collect app rules or accesses the carrier.
There are four actual UI cycles per independent capture, two resets/captures
total. The ProfileInstaller skip file prevents library preloading; any
unexpected existing profile rules after reset fail. Each cycle saves via
ProfileInstallReceiver, waits and force-stops. Actual current/reference ART
profiles are converted with the emulator's profman. Raw captures, exact APK
hash, and route results are retained for review. A bounded filter accepts
only concrete app-owned descriptors observed in both captures with common
method flags; no wildcards, debug fixture rules or inferred methods. If too
many stable methods or key routes are absent, the capture fails for review,
not automatic scope expansion.

This research workflow is not release QA. It **does not** create or commit
baseline-prof.txt until actual capture evidence exists. After review of the
observed subset, a separate clean production-source branch from the accepted
base should add only app/src/main/baseline-prof.txt and test/audit material,
not the capture-only build flag. Keep the baseline profile conservative; the
existing APK is single-dex, so no new startup-prof.txt until separate evidence
supports DEX-layout changes. AGP/R8 will rewrite observed source descriptors
into optimized APK binary profile entries. Require actual packaged profile
and metadata matching the signed APK DEX, prove its app-owned contribution
with R8 mapping/profgen strict validation, and run normal complete host and
Android regression QA.

## Timing validation

The Store installs APK-only updates, unlike Play's APK+DM install. First
APK-only process launch is not guaranteed compiled. The existing
ProfileInstaller should install the packaged profile on first execution;
Android background dexopt normally compiles it later while idle. For partial
AOT diagnostics on the disposable API30 emulator, explicitly invoke
INSTALL_PROFILE then force-stop and `cmd package compile -f -m speed-profile`;
verify the profile-install result and `dumpsys package dexopt` status. Use the
same mode for old library profile and candidate, with identical data/device
and multiple alternating cold and warm trials. Measure separate genuinely
fresh APK-only starts as their own result; do not mix compiled and uncompiled
samples. Official guidance:
https://developer.android.com/topic/performance/baselineprofiles/measure-baselineprofile
https://developer.android.com/topic/performance/baselineprofiles/difference-baseline-startup

Cold startup: Android `am start -W` TotalTime (time to initial display), then
time to named Recents content as a separate accessibility-sampling metric.
Warm: same-process Home→Phone, named rows retained, dialpad query to matching
contact, and return. UI sampling includes host adb/accessibility time; use
medians, ranges and raw timings without labelling them hardware latency.
Candidate must not trade warm index/Recents safety for first-frame latency.
Emulator timings are directional only; physical Flip2 comparison remains final.
Do not make ROM dexopt, zRAM or memory-policy adjustments as part of profile work.

## Source observations, not proven timing causes

App.onCreate performs carrier profile/filter registration, theme/config,
launcher icon PackageManager checks, and activity lifecycle setup; MainActivity
resumes also register carrier state and prepare the contact index/cache.
Warm recents/index and library preloading were previously source-optimized
and are retained. AOT can reduce Kotlin/JVM interpretation/JIT cost, not
carrier Binder/network/provider I/O or disk waits. Measure startup time and
provider-read counters before any separate change to synchronous startup
operations, and do not alter physically accepted mailbox registration,
permission checks or cache invalidation on the strength of an emulator trace
alone. No functional application code or ROM changes are part of this audit.
