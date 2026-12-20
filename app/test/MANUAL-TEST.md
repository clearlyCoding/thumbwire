# Thumbwire 1.1: manual test on a real phone

Run these on a physical phone (Android 11 or newer; ideally one Pixel-style and one Samsung) before
a release. Use Claude (claude.ai or the app) with the Thumbwire connector, or any MCP client.
Tick each line; note the phone, Android version and what happened when something fails.

## A. Fresh install, Standard mode
- [ ] Install the APK from a file. Open Thumbwire, allow notifications, choose *Standard mode*.
- [ ] *Open Accessibility settings* lands on Thumbwire's entry (or the list). Switching it on shows
      Android's warning. If it says *Restricted setting*: *Open App info › ⋮ › Allow restricted
      settings* works, then the switch turns on. Note the exact wording on this phone.
- [ ] *Open notification access* opens Thumbwire's own switch; turn it on.
- [ ] *Run in the background › Allow* shows Android's dialog; the step turns ✓. (Samsung: add to
      *Never sleeping apps*.)
- [ ] *Start Thumbwire*: the dashboard shows *Ready for Claude* once the fixed address is set.
- [ ] Developer options stay off throughout.

## B. Tools in Standard mode
- [ ] `phone_status` ends with "Standard mode; accessibility on; notification access on".
- [ ] `screen`, `screen mode=screenshot` (marks drawn), `tap` by id and by text, `scroll`, `swipe`.
- [ ] `type_text` with accents and emoji; `press_key` back, home, recents, notifications,
      collapse, enter (in a search field), delete, volume_up, play_pause.
- [ ] `open_app`, `open_intent` (a Settings page, `tel:`), `list_apps`.
- [ ] `notifications` list, new, history, reply (to a chat app), press, snooze, dismiss.
- [ ] `media status` while music plays; `device_setting` volume, ringer, do_not_disturb; brightness
      (asks for *Modify system settings*, then works); wifi off is refused without allow_risky.
- [ ] `phone_data` contacts: Android asks on the phone; after *Allow*, the call works.
- [ ] `files list Download` asks for *All files access*; after granting, read and write work.
- [ ] `clipboard set` then `get`; `shell` says it needs Power mode.
- [ ] Lock the phone. A tap wakes it; a swipe lock is dismissed; with a PIN, `unlock pin=…` works
      (or returns a clear failure on this phone's lock screen).

## C. Restart
- [ ] Restart the phone and don't touch it. Within a few minutes `phone_status` answers through
      the connector, and Wireless debugging is still off.

## D. Privacy
- [ ] Text yourself (or receive) "Your verification code is 482913". `notifications`,
      `phone_data kind=sms` and `screen` on the conversation show `[code·…]`, never the digits.
      On Android 15+, note whether the notification says "Sensitive notification content hidden".
- [ ] `screen mode=screenshot` of the conversation has the code's row blacked out.
- [ ] Open a field and `fill_masked` the placeholder: the field holds the code on the phone; the
      result shows only the placeholder.
- [ ] `reveal_masked`: the phone shows *Allow once* / *Deny*. Allow returns the value; Deny and
      waiting 60 s return a refusal.
- [ ] A banking app shows labels only (no screenshot). Set an app to *blocked* under
      *Options › Privacy*: `screen` and `type_text` are refused there.
- [ ] A password field never shows its text, even with "show password" on.
- [ ] *Copy logs* and the activity list contain no hidden values.

## E. Power mode
- [ ] *Options › Add Power mode*: pairing through the notification works; the dashboard says
      "Power mode: connected". `shell id` runs as shell (uid 2000); `device_setting wifi` can switch
      (with allow_risky for off).
- [ ] Turn Wireless debugging off: `phone_status` reports the link down; `screen`, `tap` and
      `notifications` still work.

## F. Update from 1.0
- [ ] On a phone set up with 1.0 (Power mode, helper installed), install 1.1 over it. Within about
      a minute, Thumbwire's own accessibility service is on and the helper's is off. The dashboard
      offers *Remove the old helper*; Android asks to confirm; the tools keep working afterwards.
