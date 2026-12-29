# Shomer Phone

<img alt="Logo" src="graphics/icon.png" width="120" />

The phone app of the **Shomer ROM** for the **TCL Flip 2** (4058G, Android 11, 240×320 screen, D-pad, soft keys,
no touch). Dialing, the call history, contacts and the calls themselves work with the keys alone: the digits start
dialing right away, the green key calls, and the two soft keys do what the labels above them say. Touch input is
off inside the app by default.

- Package name: `com.shomer.phone` (debug builds: `com.shomer.phone.debug`)
- Based on [DumberKit: Phone](https://github.com/lbockaj/DumberKit-Phone), itself based on
  [Fossify Phone](https://github.com/FossifyOrg/Phone)
- Requires Android 8.0 (API 26) or newer

Contacts open in [Shomer Contacts](https://github.com/Shomer-TCL/DumberKit-Contacts) (`com.shomer.contacts`) when it
is installed.

## ROM requirements

| Capability | Normal signed APK | Privileged Shomer ROM |
| --- | --- | --- |
| Dialing, call history, keypad, in-call controls | Set Shomer Phone as Android's default phone app and allow the permissions it requests. | Same. |
| Start or auto-start call recording | Not offered. Previously saved recordings can still be managed where Android grants access. | Offered only when the system grants call-audio capture and the microphone is available. Audio sources and quality vary by firmware. |
| Change the system's power-button hang-up behavior | Not changed by the app. Use Android's own **Power button ends call** setting if available. | The app can configure it when granted secure-settings access. |
| Flip sensors and outer display | Lid sensors depend on firmware. Phone does not draw caller details on an unverified outside display. | Same caller-display privacy rule; platform signing alone does not identify the cover panel. |
| Calls page in Shomer Settings | Not part of the standalone experience. | Available to the approved companion app through the signature/privileged interface. |

- For real phone integration, keep Android Telecom and the device telephony stack available. Choose Shomer Phone as the default dialer (`android.app.role.DIALER` on Android 10+); grant Contacts, phone and call-log access only for the features used. The `InCallService` is bound by Android, not by a companion app. Keep call notification channels and, on versions that ask, notification and full-screen access enabled for incoming-call presentation.
- No `privapp-permissions` entry is required for a normal sideload. For **optional ROM-only call capture** and **power-button end-call configuration**, the source checks for `android.permission.CAPTURE_AUDIO_OUTPUT` and `android.permission.WRITE_SECURE_SETTINGS`, respectively. The ROM builder must use the selected build's platform permission policy: if granting via the privileged route, place the vetted production `com.shomer.phone` APK as a privileged app and add only intended permissions to its allowlist on the same partition. A manifest declaration, default-dialer role, or debug package does not grant them. Call capture also needs the microphone and supported firmware; no permission grant proves capture works.
- **Privileged placement in the ROM.** Install the release `com.shomer.phone` APK as `/system/priv-app/ShomerPhone/` (Soong `android_app_import` with `privileged: true`, listed in `PRODUCT_PACKAGES`). With `ro.control_privapp_permissions=enforce` the phone does not boot unless every privileged permission in the manifest is on the allowlist, so ship this file as `/system/etc/permissions/privapp-permissions-com.shomer.phone.xml` (a `prebuilt_etc` with `sub_dir: "permissions"`, same partition as the APK):

  ```xml
  <?xml version="1.0" encoding="utf-8"?>
  <permissions>
      <privapp-permissions package="com.shomer.phone">
          <!-- call recording: both sides of the call (CallPrivileges.canCaptureCallAudio) -->
          <permission name="android.permission.CAPTURE_AUDIO_OUTPUT" />
          <!-- the red End/power key hangs up: Android's own setting (CallPrivileges.canWriteSecureSettings) -->
          <permission name="android.permission.WRITE_SECURE_SETTINGS" />
          <!-- visual voicemail: the carrier's voicemails, not only the app's own (VisualVoicemail) -->
          <permission name="com.android.voicemail.permission.READ_VOICEMAIL" />
          <permission name="com.android.voicemail.permission.WRITE_VOICEMAIL" />
          <!-- requested in the manifest; no feature depends on it, listed so enforce mode boots -->
          <permission name="android.permission.CALL_PRIVILEGED" />
      </privapp-permissions>
  </permissions>
  ```

  To keep a permission off instead, replace its line with `<deny-permission name="..." />`; leaving it out of the file is not allowed in enforce mode.
- **Default dialer in the ROM.** Make Shomer Phone the default `android.app.role.DIALER` holder with a framework overlay (`frameworks/base/core/res/res/values/config.xml`):

  ```xml
  <string name="config_defaultDialer" translatable="false">com.shomer.phone</string>
  ```

  Android assigns the role on the first boot of a new image and grants the role's runtime permissions with it; the user can still change it in Settings → Apps → Default apps.

  The ROM adds no Telecom overlay. With `config_defaultDialer` set, the app is the *system* dialer, and Telecom then binds the in-call UI only at `<config_defaultDialer>/<incall_default_class>`, where `incall_default_class` is Telecom's own resource: on the TCL Flip 2 (TctGcsTelecom) and in AOSP it is `com.android.incallui.InCallServiceImpl`. That is why the app's `InCallService` has exactly that class name (`app/src/main/kotlin/com/android/incallui/InCallServiceImpl.kt`, a subclass of `CallService`). Under any other name Telecom binds nothing: the call still rings and connects, but no call screen, call notification or cover display appears. If a ROM changes `incall_default_class`, the two names must match again.
- **Stock dialer.** Only one app should answer `android.telecom.InCallService` as the default. Either drop the stock dialer from `PRODUCT_PACKAGES` or add `overrides: ["Dialer"]` (the stock module name of the build, `Dialer` in AOSP) to the Shomer Phone module so the build leaves it out. The [device checklist](docs/flip2-dpad-checklist.md) keeps the stock dialer available as a fallback during acceptance; remove it only after the checklist passes on the phone.
- Public contacts use Android's Contacts Provider. Optional access to **private** Shomer Contacts records requires matching release or debug package IDs, the same signing identity, Contacts permission, and explicit opt-in inside Shomer Contacts. Shomer Settings has a separate protected `com.shomer.phone.permission.CALL_SETTINGS` interface. Do not substitute a debug APK or bypass either companion check.
- For the cover, Phone can post a private ringing notification signal when the user opts in. This APK does not render caller details on another display. A trusted ROM SystemUI consumer and a verified physical cover on the exact firmware are still required; arbitrary secondary displays, including AARE, are not the cover. Test the cover, lid behavior and notification privacy on the actual target phone.

## Keys

The **left soft key** sends *SOFT_LEFT* and the **right soft key** *SOFT_RIGHT*; on the main list and the dialer the
left one opens the menu (phones with a real **Menu** key can use that too). **Call** is the green key, **Back** the
back arrow. On TCL flips the red **End** key is also the power key; whether it hangs up depends on the system setting and the install's privileges.

The green key on the home screen opens the call screen during a call and the call history otherwise; a ringing
call is answered by Android itself. In any other app that doesn't use the key it does nothing (Android passes it on
as CALL_BUTTON, and the phone only acts when the home screen sent it). In the dial pad it calls the typed number.

### Call history and contacts

The app opens on the call history with the newest call selected, ready for the green key. There are no tabs: the
**Contacts** open from the menu, and Back brings you from them to the call history again. The soft key labels read
*Menu* and *Dial*.

| Key | What it does |
| --- | --- |
| **Left soft key** (or **Menu**) | The menu: Contacts, search the call history, voicemail, call recordings, blocked numbers, calls to return, full call history, call statistics, the calls filter, clear the call history, settings (on the contacts: sort, filter, new contact) |
| **Right soft key** | The dialer (during a call: back to the call) |
| **0–9** | Start dialing a number with that digit |
| **Call** (green key) | Call the selected call or contact (nothing selected: the dialer; during a call: back to the call) |
| **OK** | Call history: open the actions under the call – call, message, open or add the contact, the number's history, call back later, block… · Contacts: call or open the contact, as set in the settings |
| **Hold OK** | More actions for the call or contact (contacts: call, SMS, favorite, edit, block, delete…) |
| **#** | Send an SMS to the selected number or contact (nothing selected: dial #) |
| **\*** or the **Ab** button | Jump to a letter in the contacts (A–Z grid, the keys 2–9 jump like on the keypad) |
| **← / →** | On the filter strip of the call history: show all calls, missed calls and so on |
| **↑** at the top of the list | The top bar: jump to letter, search, dialpad, menu (**↓** from there: the filter strip of the call history, then the list) |
| **Search** key | Search |
| **Back** | Close the search or the open actions; on the contacts back to the call history; jump to the first row; Back again leaves the app |

Search, **Ab** and **\*** always look for contacts. Started from the call history, the history stays on screen while
you type or pick a letter, and the contacts show up once you confirm with **OK**. A contact opens in the Shomer Contacts app (`com.shomer.contacts`) when it is installed.

### Dialing

The digits type the number into a big field on top, next to a handset and with a blinking cursor; the contacts whose
number or name matches it (T9, so 62 finds *Ma*ma and *Ma*rtin) are listed below. No on-screen dialpad and no keyboard
get in the way.

| Key | What it does |
| --- | --- |
| **0–9**, **\***, **#** | Type the number |
| **Call** | Call the number, or the selected contact; with nothing typed it puts in the last dialed number (during a call: back to the call) |
| **OK** | On the number: call it · on a matching contact: open the contact |
| **↓ / ↑** | Pick one of the matching contacts, and back up to the number |
| **Back** | Delete the last digit; with nothing typed it closes the dialer |
| **Hold Back** | Delete the whole number |
| **Hold 0** | + for international numbers (or a speed dial number set on 0) |
| **Hold \*** | A pause (,) |
| **Hold #** | A wait (;); with nothing typed it switches vibration on or off |
| **Hold 1** | Voicemail, with nothing typed |
| **Hold 2–9** | Speed dial (also two-digit numbers up to 99) |
| **Left soft key** (or **Menu**) | Open the contact, pick the SIM, add to contacts, send SMS, add a pause or a wait, speed dial numbers |

### Incoming call

A contact's photo (when the contact has one) sits in the middle, *Answer* on the left. Which keys answer is set in
the settings under **Answer with**:

| Key | **Call key only** (the default) | **Any key** |
| --- | --- | --- |
| **Call** (green key) | Answer | Answer |
| **Left soft key** | Answer | Decline with a message (label *Message*) |
| **Right soft key** | Decline | Decline (no label) |
| **↓** | Decline with a message | Answer |
| **Menu** key | Decline with a message | Decline with a message |
| **Back** | First press: silence the ringing · second press: hide the screen, the call keeps ringing silently | the same |
| **Volume** keys | Volume, as usual | the same |
| Any other key (digits, OK, ←, →, ↑…) | Nothing | Answer |

In *Call key only* mode the screen shows *Decline (End)* on the right, the soft key labels read *Answer* and
*Decline*, and the hint says *Menu or ↓: decline with a message*. In *Any key* mode the right side stays empty, the
left soft key label reads *Message*, and the hint says *Left key: decline with a message*. With a second call
waiting, the key that declines with a message offers the choices for the waiting call instead.

Opening the app while a call rings brings the call screen back. Phones with an **End** key (ENDCALL) decline with it;
on the TCL flips the red key is the power key, and while a call rings the phone handles it itself.

### During a call

Each arrow key does one thing; the labels under the round buttons show what each arrow does right now, greyed out
when it can't be used. The round buttons only show what is on. The soft key labels read *Options* and *Speaker*
(or *Earpiece*).

| Key | What it does |
| --- | --- |
| **↑** | Start or stop call recording when supported and enabled |
| **↓** | Mute or unmute |
| **←** | Add a call (swap with two calls) |
| **→** | Hold or resume (merge with two calls) |
| **OK** | Nothing |
| **Left soft key** (or **Menu**) | Call options: every action of the call screen in one list, and the hang-up timer |
| **Right soft key** | Speaker or earpiece (a list of audio routes with Bluetooth connected) |
| **0–9**, **\***, **#** | Send tones, for automated lines |
| **Call** (green key) | Turn the screen off; green or Back turns it on again |
| **End** (red key) | Hang up |
| **Back** | Leave the call screen, the call goes on (the right soft key on the main list brings it back) |

Phones with a proximity sensor switch the screen off at your ear by themselves. Many keypad phones have no such
sensor, so the screen stays on at your ear. With *Turn the screen off during calls*
the app switches it off 2 seconds after the call starts (for an incoming call once it is answered), and the ear can't touch anything. Android only lets apps
do that as a *device admin*: the app asks for it once, uses it for nothing else, and the switch in the settings
removes it again. Without it the screen only dims after 10 seconds.

### Flip phones

- **Open flip to answer** – opening the flip answers a ringing call (on by default). On the supported TCL Flip 2 ROM, the Phone option also mirrors the stock Telecom global setting `flip_open_to_answer_call` so OFF disables the independent native answer path. If the app lacks the system permission or is not the default dialer, it warns when it cannot synchronize; the ROM may still follow its native setting.
- **Close flip to end the call** – off, always, or only when the speaker is off (the default). Closing the flip
  while a call rings does nothing. Answering or ending by the lid requires a real sensor or lid event;
  a screen going dark or waking up can update the outer display but never changes a call.
  On the privileged ROM the red End/power key uses Android's native hang-up setting.
  On a normal APK, use the on-screen/soft-key actions or enable Android’s Power button ends call setting if offered.
- **Show the caller on the outside screen** – while the flip is closed, the outside screen shows who is calling, and
  during a call who you are talking to. Opening the flip takes it off. It works only where the phone lets apps draw
  on its outside screen; with *display over other apps* allowed it shows even before the call screen opens.

### Settings

Every option is a row you can reach with the arrows, the lists open as dialogs with the current choice selected.

- **Allow touch input** – off by default.
- **Answer with** – *Call key only* or *Any key* (see *Incoming call*).
- The flip options above, and the flip sensor the app found.
- **Turn the screen off during calls** – the device admin described above; only on phones without a proximity sensor.
- Call recording: show the record button or record every call when the build is allowed to capture call audio. Saved recordings have a separate list.
- The usual Fossify options: blocked numbers, date format, font size, name order, number formatting, grouping
  of subsequent calls, call confirmation, dialpad vibration and sounds (off by default), speed dial, exporting and
  importing the call history.
- **Colors** – *System* (follows Android), light, dark and other themes; the app icon is green by default and any
  other color can be picked.
- **Language** – on Android 13 and newer the app's own language can be picked; it comes in over 50 languages
  from Fossify's translations, the keypad texts are in English and Slovak.


### Shomer Settings

The correctly signed release package (`com.shomer.phone`) provides the intended integration for the Calls
page in Shomer Settings: flip behavior, call recording options, answer keys, and dialpad sounds.
The settings provider requires the signature-or-privileged permission
`com.shomer.phone.permission.CALL_SETTINGS`. The release package also exposes the speed-dial settings action
`com.shomer.phone.action.SPEED_DIAL_SETTINGS` behind that permission. The side-by-side debug build
(`com.shomer.phone.debug`) is not a substitute for the ROM integration.
Confirm the Calls page and speed-dial action on a spare supported Flip 2 before relying on them.

Android automatic backup is disabled. Use the app’s own export/import to move supported call-history and contact data; this does not restore every setting.

With Shomer Phone selected as the default dialer, an external `tel:` link is expected to fill the public
dialpad without starting a call until the user confirms. Verify this on a Flip 2 using the
[device checklist](docs/flip2-dpad-checklist.md).

## Build

Needs JDK 17 or newer (CI uses 21) and the Android SDK (compileSdk 36).

```bash
./gradlew assembleFossRelease   # release APK: app/build/outputs/apk/foss/release/
./gradlew assembleFossDebug     # debug APK:   app/build/outputs/apk/foss/debug/
```

The release build is signed with the key from `keystore.properties` (see `keystore.properties_sample`) or the
`SIGNING_*` environment variables; without either it comes out unsigned (`*-release-unsigned.apk`) and has to be
signed before it can be installed.

Builds resolve dependencies from the configured remote repositories by default. To test a development artifact
published locally, explicitly add `-PuseMavenLocal=true`; do not use that flag for a release.
FOSS debug/release compile and runtime classpaths and FOSS debug unit-test classpaths are locked in
`app/gradle.lockfile`. After an intentional dependency update, run
`./gradlew :app:dependencies --write-locks` and review changes to that file before committing it.

**Android end-to-end checks** runs FOSS debug unit tests, installs the debug APK on a clean Android 11 AOSP emulator, and opens and edits a synthetic dial preview without calling. Run it manually from Actions. The workflow is read-only, does not build a release APK, and does not sign, upload, or publish anything. Release preparation remains manual; emulator results do not replace hardware acceptance.

See [Flip 2 keypad acceptance](docs/flip2-dpad-checklist.md) before using Phone as the daily dialer, and
[the cover-display evidence and AARE boundary](docs/flip2-cover-display.md) before enabling outside caller details.

## License

GNU General Public License v3.0, see [LICENSE](LICENSE). See [NOTICE](NOTICE) for the upstream projects, the
changes and the libraries the app uses.

## Credits

- [Fossify Phone](https://github.com/FossifyOrg/Phone) and [Fossify Commons](https://github.com/FossifyOrg/Commons)
  (GPL-3.0) by the Fossify team and its translators: calling, the call history, blocking, themes and translations.
- [DumberKit: Phone](https://github.com/lbockaj/DumberKit-Phone) by Lukas (lbockaj) (GPL-3.0): the rework for keypad
  phones.
- Modified for the Shomer ROM by Shomer in 2026.

#### Portable call-history and contact backups

Call history uses the existing plaintext JSON format (at most 10,000 records and 8 MiB per file). Phone rejects an oversized backup instead of silently writing a partial one. Archive records from the old format that lacked a caller-presentation flag are kept anonymous; names and numbers can only come from a verified, still-available provider row. Restore preserves repeated occurrences without restoring old SIM handles. Contacts still use plaintext vCard. Reimport skips fields already present and only adds missing fields to one unambiguous local contact; it does not write to a synced contact or guess across multiple matches.

New call recordings appear on a history row only when the whole caller number, phone account and exact Android call time match one live log entry. Older recordings and recordings without a provable match stay in **Call recordings**; they are not deleted. The “Recording saved” message requires a completed, nonempty file and a successful save to its destination.
