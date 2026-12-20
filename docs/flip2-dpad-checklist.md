# Phone: Flip 2 keypad acceptance

Run on a spare TCL Flip 2. The FOSS debug APK has a different package ID; test it as a
normal APK and test the platform-signed package separately in a spare Shomer ROM image.
An APK build or a JVM test does not prove that the firmware reports lid events or that
a carrier supports conference calls. Use two ordinary test lines you control and a
non-emergency phone menu. Do not place test calls to emergency services.

| Check | What to try | Expected |
|---|---|---|
| Role and readiness | Fresh install; refuse the default dialer, call-log, contacts, or notifications; reopen Settings; then grant them | The readiness rows show the actual state and provide a way to repair it. The optional outer-display and screen-off access do not block first use. |
| Green and redial | Use a missed call newer than the last outgoing call. On the empty dialpad press Green once, type immediately, and repeat after returning from Back. Cancel confirmation on the second press | One press only fills the outgoing number. No missed/incoming number is used and stale history cannot overwrite an edit. Canceling the confirmation does not clear the input on a timer. |
| Home soft keys | Open history with an ongoing call, then end that call remotely | Right says **Back to call** only while it returns to a call. It switches back to **Dial** without reopening the app. |
| Incoming call keys | Ring closed and open; test both answer settings, Green, the right soft key, Back, and the locked/notification path | The shown **Decline** action matches the physical right key. Test refused foreground notifications and keep the stock dialer available as a fallback. |
| End and lid | Test real red End, quick screen off/on without moving the lid, proximity, timeout, and lid open/close with the speaker exception | This pass did not change End or lid policy. Record any false action on that exact firmware; do not infer stock lid behavior from a build. |
| DTMF | On an ordinary test IVR, press 1 then 2 rapidly; repeat with * and #, then put the call on hold or swap mid-sequence | The IVR receives complete short tones in order. No queued tone reaches another call. |
| Hold, Swap, Merge | Exercise two lines that do and do not support conference, and active/held calls with different carrier capabilities | Disabled actions do not fire from the diamond, physical arrows or the menu. Hold indicators follow Telecom, not the key press. |
| Call waiting and notification | With A active and B ringing, end either one. Open the answer/decline or quick-reply dialog for B, then let B stop and receive C | The remaining call keeps its notification; no stale action reaches C. On swap, the held-caller name changes only for the current held caller. |
| RTL and history | Force RTL and repeat Left/Right on the diamond and the ordinary focus flow. In contacts or a history with both scripts, open * / Ab and jump to a Hebrew initial without changing the list order. In a long history, type fast and press Back before results load | Physical arrows still match the diamond. History shows only the current query and remains unfiltered after clearing. |
| Recording | On the privileged ROM, optionally test a consensual call via handset and Bluetooth | Recording controls remain as configured. Check both sides of the audio, file access and stop behavior for this exact firmware. |

## Key handoff and focus stress tests

- From focused History, tap the first **0** and **1** (each should enter exactly one digit).
  Then hold each key separately until long-press and release it. The **0** becomes **+**;
  the **1** invokes the configured voicemail action. Repeat from an already-open dialpad.
  Check a quick release while the new screen opens, Back, a competing key press, and a
  screen interruption. A canceled or lost release must not invoke voicemail.
- In a long History or Contacts list, make a far letter jump and immediately change tabs,
  open a menu, press an arrow, or type a search. Also repeat while a new result changes the
  list. A pending retry must not take focus back or use the old position for a different row.
  A normal letter jump without interruption must still reach the requested entry.

## Number choice, audio, and smaller dialogs

- Open the Speed Dial contact picker with a synthetic fixture. While search is open, the first Left should close search and keep the picker; the next Left should dismiss it without saving a slot. Repeat with Back. An orphan Left release after the window changes must not close the newly opened picker or select a contact.

- Open **Jump to letter** on a synthetic list with Latin and Hebrew initials. Press a digit or arrow quickly after opening; the initial letter must not take focus back from your move. Verify Left or Back dismisses without jumping the list, and pressing OK on an available cell still jumps normally.

- In a synthetic visual voicemail fixture with several rows, confirm deletion on a middle or last message: focus should return to a nearby message, not the **Call voicemail** action. Simulate a failed delete and verify focus returns to the original message if it remains. Cancel must not delete anything. Do not use a real carrier inbox or place a call.

- With a synthetic blocked-list fixture, open **Unblock** confirmation on a middle row. Cancel and Back should both return focus to that same row, even if the fixture list reorders. If the fixture row is removed after confirmation, focus should stay near its former position. Keep the confirmation's initial focus on Cancel; do not change the actual device block list for this check.

- In a synthetic **Number history** fixture, open a saved number and verify the first read-only call row gets focus when loading finishes. Repeat with a delayed result: open **Note** or press an arrow while waiting, and verify the result does not steal focus. Left/Back should dismiss Number History normally. Use no real notes or call data.

- In **Settings → Export call history**, try a blank and then an invalid filename in a synthetic fixture. OK (or keyboard Done) must keep the dialog open with the error beside the name and return focus for editing. Correct the name and confirm it opens the folder chooser once; cancel there without writing a backup.

- With a synthetic backup-picker fixture, choose an import folder and press Back or Left while **Loading** is shown. The late file list must not open. Repeat by leaving Settings or choosing a different folder, and confirm only the current lookup can show its results. On a normal result, choose a synthetic file with the D-pad; do not import real contacts or history for this check.

- With a synthetic Call Archive fixture, load two pages and verify the first row of each successful page takes keypad focus. A failed page should focus Retry; an empty archive should focus OK. Press an arrow or close while a slow page is loading and verify the result never steals focus or reopens the dialog. Use Left or Back to dismiss.

- Populate a synthetic Call-back List fixture. Open actions on a middle reminder and press Back without choosing an action; focus should return to that same reminder even if a row appeared above it. Remove the middle or last reminder and check focus stays nearby on the shortened list. Do not place a call or schedule a live reminder in this check.

- In **Settings → Quick replies**, clear a synthetic reply, press OK while blank, and check the editor stays open with a visible error and returns focus for typing. Type a test reply and save once; Back should still cancel. Repeat the blank check in **Blocked numbers → Add** without entering a real number. An optional call-history note can still be saved blank to remove it.

- From Favorites, set **Surname → Descending**, then select **Custom** and close. Reopen sorting, move off Custom with the arrows, and confirm Descending is still checked. Cancel with Left/Back and confirm Custom is unchanged; repeat and save Surname to restore the prior direction. Changing Contacts sorting must not turn off the separate manual Favorites order.

- With two synthetic contact sources that share an account name but use different provider types, hide only one source. Reopen the source filter: the two selections should differ and an ambiguous count should be omitted. Press arrows/OK on one row, Back to cancel, and confirm the prior settings remain. Apply an intentional change to one source while another hidden source is unavailable; the unavailable source must stay hidden when it returns. Repeat with Contacts permission denied; the dialog must not save edits without permission.

- In Speed Dial, edit an empty slot with two synthetic contacts whose numbers share an area code. Search by displayed name, nickname, and partial formatted number; the same contact rows should stay in list order. Use Down or OK from search to reach results, then choose a contact and separately choose the intended number. Empty results must leave the editor active for correction; Back closes search without changing the slot.

- With synthetic consecutive calls grouped, open **Show call details** from History. The first read-only row should visibly take focus; move down through the rows and close with Left or Back. Repeat for a single row and exit with OK on the dialog button. Rapidly reopen and dismiss before rows lay out; focus must stay with the still-open dialog or return to History after closing. No row should place a call.
- With a screen reader, read synthetic incoming, outgoing, missed and declined History rows. The existing caller and date text should still be spoken, with the direction/state announced once and no extra stop on the arrow icon. Switch to Slovak and repeat. Scroll through a mix of types to check that recycled rows do not retain another call’s label.

- Give a contact two numbers. Type the suffix of its second number, focus its suggestion, and
  open **Send SMS** or **Select SIM**. The matching number should be highlighted, but the app
  must wait for OK. If both numbers match or neither does, check that each label and number
  is clear. Back must leave without calling or opening a composer.
- On an ordinary active test call, connect Bluetooth. The right soft key should say **Audio**
  and open the route picker, with the current route shown. Disconnect Bluetooth before pressing
  OK on its entry; that stale choice should do nothing. Without Bluetooth, verify that the
  usual right-key speaker toggle still works.
- Open Speed Dial while contacts load and with contact access denied, and with no contacts.
  Try an empty slot and cancel the picker. After assigning or clearing, focus should return
  to the same numbered slot. Repeat while the list is partly off-screen.
- Hold **2** in the * / Ab dialog. Focus should cycle only once until release, then advance
  on the next separate press. In a contact picker with results, the first OK in search should
  focus a result, not choose it. Test Down, a no-results query and Back on the physical keypad.


## Privacy, actions, and recovery

- Open a public dial link while Phone is stopped and while it is in use. It should prefill only; cancel or restore the app without placing a call. With two eligible lines, remove or disable the selected SIM while the chooser is open. The app must not silently use the other line.
- With a real waiting call on controlled lines, deny notification permission, disable the incoming channel, and test the locked screen. Check that exact-call notifications do not affect a replacement caller, and that a one-tap answer cannot disconnect the original call when hold support is not known. Test explicit **End current and answer** separately on controlled lines.
- Test two separate missed calls, a restricted number, and a callback reminder. Old notification actions must not clear newer missed calls or dial by themselves. For callbacks, **Call** leaves the reminder intact; **Done** dismisses only that reminder. While playing a test voicemail, let another audio app take focus and verify playback stops.
- Compare live and imported history using synthetic numbers and a duplicate. Delete one exact row, revoke contact permission mid-search, and clear the filter before pending results return. Import a malformed or oversized bundle without changing existing entries, then export to a destination that already contains an older backup. No existing backup should be overwritten.
- With an unrelated virtual or external display present, ring with the lid open and closed. This build must not draw caller details on that display. Do not enable a cover renderer until the exact stock 4058G has the evidence in [the cover-display notes](flip2-cover-display.md).

## Phone audit follow-up

- Try flip-open answer on an isolated ring, then on a waiting call with and without verified hold support. Never test this with a real emergency call. Leave the physical End and flip-close mappings unchanged.
- On two known SIMs, exercise the numbered shortcuts. On a device where Telecom does not expose physical slots, test the named line picker and remove one line while it is open. No unverified SIM number should appear in Recents.
- Allow a private-only contact source and call from a synthetic known contact; repeat with the source hidden and with restricted presentation. An unavailable or slow companion provider must not delay the incoming-call controls.
- Use enough same-number calls to collapse the first 100 into short groups. Older calls should become reachable without scrolling the short initial batch. Export synthetic history just below and above the backup limit; confirm there is no partial file and repeatedly restore two matching occurrences without collapsing them or adding more.
- Import one synthetic phone-plus-email vCard twice. Test a unique local match with one missing field, an ambiguous match, and a contact on a synced account. Only the unique local match may be augmented.
- Open one missed-call notification while another arrives. Only a consistent snapshot of the acknowledged card may be marked read; unknown firmware snapshots should leave the log alone. Verify that a restricted placeholder has no callback action.
- On a recording-capable test build, leave the call before a pending recording starts and verify nothing is captured from the next call. Stage synthetic old files and compare a same-name, different-content Music file; failed or unverified copies must leave the original accessible.
- With synthetic, consented test calls, include two different full numbers with the same last seven digits and two calls to the same number in quick succession. Each new recording should be linked only to its verified history row. Old or unmatched files must remain in **Call recordings**. Open one row then quickly move to another or press Back; late recording results must not change focus or attach to the wrong row.
- On a recording-capable test build, stop after a normal recording, then exercise a failed stop or unavailable destination with synthetic audio. Only a completed, nonempty save should say “Recording saved.”

- On a long History list, scroll well below the first call and press Back twice quickly
  while a refresh is applying. First Back may jump to the first call; second Back can
  leave even if the first row never took focus. Try the same with the inline actions
  open: the first Back must close the actions before trying to jump the list.

- Hold Menu, Right, or * while another window takes focus, then release after returning
  to Home. No popup, dialpad, or letter picker should open from the orphan release.
  A new press in Home still opens the intended action once, on release. While holding
  Right labeled **Back to call**, end the call from the other side: releasing must not
  open the newly labeled **Dial** action. In the search field * still goes to the keyboard.

## Release compatibility checks (pending on hardware)

- On a spare supported Flip 2 ROM with the correctly signed release package, open the Calls page in Shomer Settings, confirm options are populated, and open speed-dial settings. A side-by-side debug build is not the ROM integration target.
- Open a `tel:` link from another app. Verify the number fills the dialpad without calling until the user confirms. Separately verify an ordinary Bluetooth hands-free placement flow; do not assume its route is the same as a link.
- With Phone set as the default dialer, leave one test call unanswered. Verify the Telecom-delivered missed-call notification appears; repeat with the handset locked.
- Use a synthetic contact with two stored numbers. If a provider presents an unusable display value with a valid normalized number, open the number selector from Contacts and verify the row displays the exact normalized destination. Cancel before placing a call. Repeat from the dialpad suggestion menu and verify that SMS choices still omit numbers with pause/wait suffixes or service codes. Use a synthetic provider or test fixture; no real contacts are needed.

- Visible Tabs editor (component-level only: the current History-only Settings hides this row): change a checkbox with Center, then use Left to cancel. Reopen and confirm the saved tabs are unchanged. An unpaired or canceled Left release must not dismiss the dialog. OK with no checked tabs must keep the prompt open and focus Contacts.

- Settings → Quick replies: edit the second or later reply, then cancel after changing the text. The list opens again with that reply focused and the original text intact. Repeat and save non-blank text, confirming the list opens once at the same row. Back from the list still exits Settings’ editor. This is only the Settings editor; declining a real call is not part of this synthetic check.

- Settings page synthetic focus: if an adjacent view declines Up/Down focus, the page still moves one step if possible; at a clamped edge, normal key dispatch remains available. A successful focus move never scrolls a second step.

- Jump to letter with a keyboard accessory: with A and B both available, keypad 2 then handset-row 2 should focus A then B without committing; repeats and key-up do not advance. Numpad Enter remains OK, and accessory digits have not been enabled in the dialpad.

- Manage Speed Dial fixture: a number-only slot shows the number once in its row and in the Edit/Clear prompt. A nameless slot with a localized number type has no stray dash or empty first line. Opening the prompt does not dial.
