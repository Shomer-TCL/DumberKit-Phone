# Phone 0.1.30 ART baseline profile provenance

The only application changes are the bundled ART profile and version
0.1.30/code31. Accepted production source 0.1.29/code30 is
`0a5f7fa1b80a812833b8891c202089dc3ec5bf08`. No behavior, VVM, cache,
permissions, dependencies, ROM or compiler settings changed.

The previous exact optimized APK already carried a library-derived ART
profile (7,435 distinct method IDs and 2,040 classes; 34,168 DEX method
IDs); no app-owned source baseline-prof.txt existed. ProfileInstaller
1.4.0 is already locked in the FOSS runtime dependencies.

Following the official Android manual capture procedure
(https://developer.android.com/topic/performance/baselineprofiles/manually-create-measure),
a separate research branch built the exact same release-shaped version with
minification off and debuggable=false, using a disposable signer, no
production signing keys. Capture APK source:
`4c982faff0b22de4b62104efb42932ef60327011`.
GitHub run 53174862242 (capture-only build succeeded), immutable artifact
18415557818 ZIP SHA256
`2301b486829bd9c6386b84474066dda204041aeabad92c042a8087cda7072929`.
Exact APK SHA256:
`6cb44156c9d2dcf01ce3695ad89c39c57c07f90a4689370bfbc79cb1f645cdad`.

The exact same APK was re-used (not rebuilt) with a fixture-only correction
`f088011403ee96415e8b088d59286f665d43abc1` to identify the real focused
named Recents holder and exact three-call history. Run 53176028700, native
job 164668821809 completed all eight real UI journeys:
four cold starts per independent capture, named Recents, exact history,
Contacts, Favorites, same-process dialpad contact lookup, unsupported
emulator voicemail toolbar. Wiped Android11 AOSP x86_64, radios disabled,
synthetic contacts/history, no actual calls/SMS or mailbox communications.
ProfileInstaller skip-file succeeded, both before captures and reference
dumps were empty, and explicit save-profile ran per cycle. Final capture job
failed only its conservative 1,500-rule review threshold (1,869 stable
methods); raw captures were retained, not guessed or rerun. Evidence artifact
18417071627 ZIP SHA256
`54167f364f5c21458ceca2dc3abc3c9ef69bcdac13eefe14bb1b7407d8e2359d`.

Raw observed current profile digests:
- Trial 1 `d40077494b3b9dcfc6c3c06f4372282ded787ed6c825f73303bc33d50b770004`
- Trial 2 `0fd3ecebf3c5675eec55a6bcc3bfeecb2dd02378bf2735721dcf18f9241ce149`

Trial 1 contained 2,263 app-owned descriptors; trial 2 contained 2,252.
Independent intersection with common flags yielded 2,252 descriptors,
1,869 methods plus 383 observed classes. An offline DEX parser checked
**all** observed app descriptors actually exist as class or declared method
definitions in the exact non-minified capture APK (4 DEX; 249,730 defined
class/method descriptors), not merely references.

The reviewed subset excludes all 453 capture-compiler-numbered external
synthetic rules, whose suffix IDs may differ after R8 optimization. It is
bounded to 1,558 methods (1,036 HSP, 16 HP, 506 P-only) and 241 observed
classes, under the explicit 1,600-method and 1,850-descriptor review caps.
Post-startup-only rules are retained because the observed history dialog,
contact and voicemail navigation matter too; blindly keeping only HOT would
drop all exact NumberHistoryDialog methods. The chosen rules retain actual
MainActivity, RecentsFragment, RecentsCache, PhoneContactsIndex,
DialpadActivity, ContactsFragment, FavoritesFragment, NumberHistoryDialog,
and VisualVoicemailActivity declared methods. No generic or package wildcard
rules, inferred flags, debug fixtures, or startup-prof DEX-layout changes.

Profile SHA256
`441efffd32a64c45fd2aae9018bea2ed05cafb3cf64533e2d29bf3edccdf8106`.
Offline reproduction/verification:
```sh
python3 tools/ci/phone_profile_provenance.py --apk profile-capture-ONLY.apk \
  --first observed-1-current.txt --second observed-2-current.txt \
  --out app/src/main/baseline-prof.txt --verify
```

Actual optimized APK binary profile and matching metadata/DEX checksum must
be verified after build. Full existing Android/host QA is mandatory, with
optional `profile_benchmark=true` to compare the exact retained 0.1.29
optimized test APK against this run's candidate. Both get separate APK-only
(first UI launch after role setup, reset; no pristine OS cache claim) and
verified ProfileInstaller + speed-profile compilation runs on the same
disposable emulator and synthetic dataset. Three alternating repetitions
per arm per mode, medians and ranges; initial Android TotalTime separately
from named Recents content-ready time, same-process warm navigation/dialpad
search/Back and PSS. Native synthetic testing provides directional emulator
signals, not Flip2 speed guarantees. Shomer Store uses APK-only updates;
background ART compilation may follow normal ProfileInstaller install on
first use, not before the first launch. Physical Flip2 experience remains
decisive. No ROM dexopt/zRAM changes.
