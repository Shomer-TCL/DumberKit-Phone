# DumberKit: Phone
<img alt="Logo" src="graphics/icon.png" width="120" />

[![Buy Me a Coffee](https://img.shields.io/badge/Buy%20Me%20a%20Coffee-ffdd00?style=for-the-badge&logo=buy-me-a-coffee&logoColor=black)](https://ko-fi.com/lbockaj)

A phone app made for **keypad phones** – the TCL Flip 2 (4058G), the Qin F21, Dumber Mini, Doov R77 Pro and other
small Android phones with a D-pad and a T9 keypad. Dialing, the call history, contacts and the calls themselves work
with the keys alone: the digits start dialing right away, the green key calls, and the two keys under the screen
(the soft keys) do what the labels above them say. There are no floating buttons, no swiping and no on-screen dialpad,
and the layout fits a 240×320 screen.

It's built on [Fossify Phone](https://github.com/FossifyOrg/Phone), and its contact lists look and behave like
[DumberKit: Contacts](https://github.com/lbockaj/DumberKit-Contacts). Touch is switched off inside the app, so
nothing gets pressed by accident in your pocket.

<div align="center">
<img alt="Call history" src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="19%">
<img alt="Contacts" src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="19%">
<img alt="Jump to letter" src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="19%">
<img alt="Contact actions" src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="19%">
<img alt="Favorites" src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" width="19%">
</div>

## Using it with the keys

The **left soft key** sends *SOFT_LEFT* and the **right soft key** *SOFT_RIGHT*; on the main list and the dialer the
left one opens the menu (phones with a real **Menu** key can use that too). **Call** is the green key, **Back** the
back arrow. On the TCL flips the red **End** key is the power key: during a call it hangs up.

### Call history and contacts

The app opens on the call history with the newest call selected, ready for the green key. There are no tabs: the
**Contacts** open from the menu, and Back brings you from them to the call history again. The soft key labels read
*Menu* and *Dial*.

| Key | What it does |
| --- | --- |
| **Left soft key** (or **Menu**) | The menu: Contacts, search the call history, voicemail, call recordings, blocked numbers, calls to return, full call history, call statistics, the calls filter, clear the call history, settings, about (on the contacts: sort, filter, new contact) |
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
you type or pick a letter, and the contacts show up once you confirm with **OK**. A contact opens in DumberKit Contacts.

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

<div align="center">
<img alt="Dialing with T9 matches" src="fastlane/metadata/android/en-US/images/phoneScreenshots/6.png" width="19%">
<img alt="Incoming call" src="fastlane/metadata/android/en-US/images/phoneScreenshots/7.png" width="19%">
<img alt="During a call" src="fastlane/metadata/android/en-US/images/phoneScreenshots/8.png" width="19%">
<img alt="Settings" src="fastlane/metadata/android/en-US/images/phoneScreenshots/9.png" width="19%">
<img alt="About" src="fastlane/metadata/android/en-US/images/phoneScreenshots/10.png" width="19%">
</div>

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
| **↑** | Record the call, or stop recording |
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

- **Open flip to answer** – opening the flip answers a ringing call (on by default).
- **Close flip to end the call** – off, always, or only when the speaker is off (the default). Closing the flip
  while a call rings does nothing.
- **Show the caller on the outside screen** – while the flip is closed, the outside screen shows who is calling, and
  during a call who you are talking to. Opening the flip takes it off. It works only where the phone lets apps draw
  on its outside screen; with *display over other apps* allowed it shows even before the call screen opens.

### Settings

Every option is a row you can reach with the arrows, the lists open as dialogs with the current choice selected.

- **Allow touch input** – off by default.
- **Answer with** – *Call key only* or *Any key* (see *Incoming call*).
- The flip options above, and the flip sensor the app found.
- **Turn the screen off during calls** – the device admin described above; only on phones without a proximity sensor.
- Call recording: the record button, recording every call, and the recordings.
- The usual Fossify options: blocked numbers, date format, font size, name order, number formatting, grouping
  of subsequent calls, call confirmation, dialpad vibration and sounds (off by default), speed dial, exporting and
  importing the call history.
- **Colors** – *System* (follows Android), light, dark and other themes; the app icon is green by default and any
  other color can be picked.
- **About** – the version and the keys of every screen.
- **Language** – on Android 13 and newer the app's own language can be picked; it comes in over 50 languages
  from Fossify's translations, the keypad texts are in English and Slovak.

## Still to fix

- Nothing after e39e629 has been built or tried on a phone yet.
- Holding a digit from the call history (1 = voicemail, 2-9 = speed dial) doesn't work. Deferred: the owner's call.
- Hold with two calls: there is no plain Hold, Right merges them. Open question.
- Not checked on a phone: does opening or closing the flip keep the highlighted row?
- Not checked on a phone: does the Left soft key close menus and dialogs?
- Not checked on a phone: pressing End just after declining a waiting call may do nothing for a moment.
- Not checked on a phone: when you split someone off a conference, their row may come back for a moment.
- Not checked on a phone: the caller on the outside screen only while the flip is closed (the TCL flips' open/close
  broadcast may not reach apps; then the inner screen going off counts as closed).
- Round 6 not seen on a phone yet: the light look (also on the settings and dialog screens) and the new D-pad keys during a call.
- Call history: card corners can stay out of date after deleting a call, until the list redraws.
- Item 8 of the feature list: not decided yet, not started.

## Install

1. Download `dumberkit-phone.apk` from the [latest release](../../releases/latest).
2. Open it on the phone and allow installing apps from that source when Android asks.
3. Start **Phone** with the green icon, let it become the default phone app and allow access to the call history
   and contacts.
4. On phones without a proximity sensor allow *Turn the screen off during calls* when the app asks (it can also be
   switched on later in the settings).

Requires Android 8.0 or newer.

> **The green key on the home screen:** on many keypad phones the green Call key opens the phone app from the
> launcher. If on your phone it doesn't open DumberKit Phone (nothing happens, or the old phone app opens), map the
> Call key to open *Phone* with [Key Mapper](https://github.com/keymapperorg/KeyMapper) or a similar app.

## Build

```bash
./gradlew assembleFossRelease
```

The release build is signed with the key from `keystore.properties` (see `keystore.properties_sample`), the APK ends
up in `app/build/outputs/apk/foss/release/`.

## License

DumberKit: Phone is free software under the [GNU General Public License v3.0](LICENSE).

## Credits

The core of the app is [Fossify Phone](https://github.com/FossifyOrg/Phone) and its
[Commons](https://github.com/FossifyOrg/Commons) library (GPL-3.0) – calling, the call history, blocking, themes and
translations come from there. DumberKit: Phone is a modified version, reworked in 2026 for keypad navigation and
small screens. Thanks to the Fossify team and its translators.
