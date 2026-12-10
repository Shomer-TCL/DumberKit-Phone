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
| End and lid | Test real red End, quick screen off/on without moving the lid, proximity, timeout, and lid open/close with the speaker exception | An unconfirmed display event never answers or hangs up a call. Native End follows Android. Automatic lid actions require a real lid event. |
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
