## 0.1.20 (diagnostic only)

- Extend the existing automatic voicemail MWI diagnostic report with read-only, redacted per-SIM carrier/VVM configuration, framework ownership and protected-service visibility, radio family, data connection and roaming categories. Refresh and explicit export sample current public Android APIs off the UI thread; no new permission, VVM activation, routing change, raw identifiers or SMS/voicemail content. No access to upstream system log events.

## 0.1.19 (diagnostic)

- Add a redacted, local-only carrier voicemail diagnostic screen in Phone Settings, automatic foreground MWI monitor across Phone screens, and explicit Downloads TXT export. Persistent open/close/interrupted-session markers and counters and the latest 64 event categories contain no user identifiers or voicemail/SMS contents. Carrier notification and calling policy unchanged.

## 0.1.18

- Carrier voicemail notifications now handle Android's protected message-waiting indicator separately from missed calls and visual voicemail. New, unknown-count (including TCL's 255+ carrier sentinel), cleared and per-SIM notices use a dedicated, no-badge notification channel and the original telephony action.
- A notification opens only after an explicit user tap, with the current default dialer and SIM revalidated. Silent refreshes do not resurrect dismissed messages.

## 0.1.17

- The dialed number now uses a full-width, flat underlined field, with no handset icon or enclosing card.
- Contact selection owns focus through temporary call and message handoffs; a removed contact cannot accidentally move focus onto the raw digits. Explicit Up and typing still select the dial field.

## 0.1.16

- Recent calls now retains a bounded observed public named page in process memory: warm reentry displays it without a repeated call log scan or raw-number flash. Real changes to contacts, calls, blocked numbers, visibility, permissions and role invalidate the applicable cache.
- Private contact label authority still requires a fresh proof; public names and the T9 index can be reused without an extra rich provider query. Nothing is persisted on disk.
- Existing exact-number history, single-task routing and keypad behavior remain intact.

## 0.1.15

- One ordinary Phone screen of each kind across live tasks; launcher/call history has a single task entry. In-call UI is kept in its own non-recents task, independent of ordinary navigation.
- Compact Shomer light/dark design across history, contacts, keypad, menus and in-call surfaces; preserve Follow system and custom colors.
- Bulk bounded provider contact projection with compatibility fallback, retain public search data/phone lookup in memory, re-prove exact provider roster after backgrounding; invalidate on source/permission/region changes. Bounded query result reuse is cleared when the app stops.
- History reuses a visibility-checked caller projection; selected-number history scans only exact matches, batches provider reads and queries the keyed archive without naming or preserving unrelated rows.

# Changelog

## [0.1.5] - unreleased
### Fixed
- Hold call / Resume call is always in the call's Options menu and on the right arrow, also when the carrier's settings
  report that calls can't be held. The phone then asks the line, and says so if the call was not put on hold
- Speed dial saves again, by contact and by typed number. The released app stored it under shortened field names that
  it could not read back
- Choosing a contact is a full-screen list made for the keypad: more rows, longer names, no A-B-C index, the first row
  highlighted, number keys search at once, Up opens a letter search, Select and Cancel on the soft keys
### Changed
- A SIM remembered for a number in an earlier version is asked for once more

## [0.1.4] - unreleased
### Fixed
- Missed calls that were dismissed (Clear all or a swipe), opened from the notification, or looked at in the call
  history no longer come back after a restart, neither as a notification nor as a dot on the app. Calls nobody has
  seen still do. The next missed call counts from one again
- The missed-call notification goes away when the call history is opened

## [0.1.3] - unreleased
### Fixed
- Imported contacts (stored without an account) show again in Contacts, Favorites, Recent calls names, speed dial
  and dialpad search. The phone's own contacts storage hid them; "Phone storage" is now also in the contacts filter
- Calls from before an import get the contact's name too, also in a call history that is open during the import. The
  number matches with or without +1 and in any punctuation, and a contact saved twice or a shared number still has a name

## [0.1.2] - unreleased
### Fixed
- The green key in another app (Messages, Settings, ...) no longer opens the call history or the call screen: only
  the home screen does that, and it no longer brings an open Phone screen (such as the dialpad) back to the front

## [0.1.1] - unreleased
### Fixed
- The TCL menu bar no longer covers the bottom of any screen, the call screen included
- After dialing, the call screen opens instead of the dialer staying in front: the call service now has the class
  name the system's Telecom binds for the default dialer (com.android.incallui.InCallServiceImpl)
- The green key on the home screen opens the call history, or the call screen during a call, instead of the dial pad
- Settings no longer show the "Contacts access" and "Call history access" rows (they did nothing useful and
  tapping one could freeze the phone)
- An incoming call shows its screen when the phone is locked or the flip is closed, and again once it's answered
  by opening the flip

### Added
- The home screen launcher can ask for a speed dial (hold 1-9) or the ring/vibrate switch (hold #)
- Holding an empty speed dial (in the dial pad or on the home screen) offers to set it
- Speed dial slots can be set from a contact or a typed number; typing a slot number (2-99) on the speed dial list
  goes to it; "Set speed dial" in a contact's actions saves its number on a chosen slot

## [0.1.0] - unreleased
Shomer port (package com.shomer.phone). The main changes since 1.0.1, from the commit history:

### Added
- Call recording, visual voicemail, blocked numbers, flip open/close handling and an outside-screen caller view
  (drawn only on a proven built-in cover display)
- Call history only on the main screen (Contacts and Favorites from the menu): day cards, action shade, filter strip,
  search of the calls, per-number history, history kept past the phone's limit
- Missed-call notification with Call back and Message; decline with a text message, editable quick replies
- Call back later reminder list, call statistics, hang-up timer, call waiting and conference calls by keys
- Dialer: hold 1 for voicemail, speed dial codes 2-99, *#06#, hold # for vibrate, assisted dialing abroad,
  Hebrew letters for contact search, a default SIM for calls
- "Call options" on the left soft key during a call; a D-pad diamond on the call screen
- Export and import of contacts and call history
- Softkey labels for the TCL flips; Shomer modern look; call options shared with Shomer Settings

### Changed
- Answer with the Call key or any key; Power (End) hangs up a call in progress
- Recordings are saved in Music/phone-recordings
- The DumberKit About screen is gone

### Fixed
- Many keypad focus, safety and privacy fixes from the Dec 10-15 audits (exact call and contact binding,
  protected providers, private notifications, bounded imports and history)
- On a dimmed call screen the first key press only lights the screen up

## [1.0.1] - 2026-10-16
### Fixed
- The app crashed right after its first start on systems without Android's page for full-screen notifications
  (DumberOS): the app's own settings page opens instead
- An empty tab (cleared call history, no favorites) no longer traps the focus in the top bar, ← / → still switch the tabs
- Clearing the call history could leave the cleared calls on screen until the app was reopened
- The selected dialog button is much easier to see, also in the dark theme
- The warning "You are using a fake version of the app", which Commons showed now and then, no longer shows up
- On phones with an on-screen navigation bar the tabs and the last rows of the settings stay above it

## [1.0.0] - 2026-10-11
First public release, based on Fossify Phone 1.11.1.

### Added
- Call history, contacts and favorites as tabs switched with ← / →, the app starts on the call history with the
  newest call selected; the last calls show up right away at start
- Contact lists like DumberKit: Contacts: top bar with jump to letter (Ab, `*`), search, dialpad and menu, OK opens the contact
  in DumberKit Contacts, holding OK shows the contact's actions
- A digit anywhere starts dialing; the green key calls the selected call or contact, `#` sends an SMS
- Dialing for keys: the number in a big field with a handset and a blinking cursor, contacts matching it (number or T9 name) below, Back deletes, hold 0
  for +, hold 2–9 for speed dial
- Incoming call screen: the caller's photo (only a real contact photo), Call / OK / ← answer, → declines, Back silences the ringing and a second
  Back hides the screen
- Call screen with a row of round buttons for ← / → (the arrows ↑ / ↓ set the volume during calls on keypad phones):
  speaker, mute, hold, add call, hang up; the digits send tones
- The screen turns off 2 s after a call starts (an incoming one once answered) and with the green key (device admin, asked once), so the ear
  can't touch anything – only on phones without a proximity sensor, a real sensor does it by itself; otherwise it dims after 10 s
- Settings made for keys, with *Allow touch input* and *Turn the screen off during calls*, and an About screen with
  all the keys
- Dialpad sounds off by default; a dialpad button in the top bar
- Fast start: the last calls are shown at once, the app opens straight on the call history
- Smaller app: Commons screens the app never opens are left out, only the 50+ languages with a real translation
  are offered
- App icon with an old push-button phone, green by default; other colors from the settings switch the launcher icon
