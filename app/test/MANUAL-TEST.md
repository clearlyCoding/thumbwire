# Thumbwire 1.1: manual test on a real phone

Run these on a physical phone (Android 11 or newer; ideally one Pixel-style and one Samsung) before
a release. Use Claude (claude.ai or the app) with the Thumbwire connector, or any MCP client.
Tick each line; note the phone, Android version and what happened when something fails.

## A. Fresh install (as someone who has never used it)
- [ ] Hand the phone to someone non-technical with only "set up Thumbwire". Note where they hesitate.
- [ ] Install the APK from a file. Open Thumbwire: the welcome screen ("You lead. Claude helps.");
      *Let Claude help* asks to allow notifications; *Not right now* closes the app.
- [ ] Step 1, *Turn on Thumbwire*: *Open settings* lands on Thumbwire's entry (or the list).
      Switching it on shows Android's warning. Installed from a file on Android 13+: the switch is
      grey and the phone says "App was denied access" or "Restricted setting". Coming back shows
      the *Grey switch* card with three steps: *Open Accessibility* (tap the grey Thumbwire, close
      the warning); *Open app info › ⋮ › Allow restricted settings*; *Turn Thumbwire on* opens the
      list and the switch turns on. Note the exact wording on this phone. Back in Thumbwire, step 2
      shows by itself.
- [ ] The four-step list: step 1 has a check, step 2 is blue. *Allow notifications* opens Thumbwire's
      own switch; turn it on, press Back: you're back in Thumbwire, on step 3.
- [ ] *Keep it running* shows Android's dialog over Thumbwire; *Allow* returns to Thumbwire on step 4.
      (Samsung: add to *Never sleeping apps*.) *Skip for now* also moves on.
- [ ] Step 4, *Connect Claude*: with a relay built in, the link appears within seconds. *Copy my
      link* and *Open Claude* work, and the five steps on screen (*Add › Custom › Web*, name, link,
      *Continue*, *No sign in*) match what Claude shows. After adding the connector, step 4 changes
      by itself to "Claude is connected! One last thing". Its *Open Claude* opens your connectors;
      *Thumbwire › Always allow* is where the screen says; *I've set Always allow* moves on to
      *Thumbwire is on*.
- [ ] The grey-switch card's steps match the phone, in order: *Open Accessibility* opens
      Accessibility, where the grey Thumbwire shows the warning; only after that does *Open app
      info* show *Allow restricted settings* under ⋮ (Samsung hides the ⋮ itself until then);
      *Turn Thumbwire on* opens Accessibility again.
- [ ] A phone that was connected to Claude before updating goes straight to *Thumbwire is on*
      (no *Always allow* step).
- [ ] Developer options stay off throughout; nothing mentions Wireless debugging or pairing.
- [ ] Home: *Open Claude* opens the Claude app; *Pause Thumbwire* then *Turn Thumbwire on* work;
      *Settings and help* opens, and the back button returns home.

## A2. Thumbwire 2: new phone key and Sign in with Google
- [ ] Update from 1.1 on a phone that was connected: Thumbwire shows *Connect Claude* again with
      ⚠ *Your link changed* and *Copy my link*. The link's address part (after `/p/`) is new.
      Remove the old Thumbwire connector in Claude and add it with the new link: Claude works.
- [ ] The old link no longer reaches the phone.
- [ ] The relay's log shows `trust=verified` for this phone (an official build on a stock phone).
      A debug build signed with another key shows `trust=modified`; an emulator `unverified`.
- [ ] Settings and help shows ✓ *Verified* in the account card.
- [ ] *Sign in with Google* opens thumbwire.com in the browser (not inside Thumbwire). Sign in,
      tap *Link*: Thumbwire on the phone asks "Link this phone to a•••@…?" (with a notification
      if Thumbwire isn't in front). *Link*: the card shows "This phone is linked to a•••@…".
- [ ] *Don't link* leaves it unlinked. Asking Claude to tap *Link* is refused.
- [ ] thumbwire.com/account lists the phone; *Unlink* there updates the phone's card.
- [ ] One phone per account, the newest wins: on a second phone, *Sign in with Google* with the
      same account. The web page says it signs out the first phone. After *Link* on the second
      phone, Claude's existing Thumbwire connector reaches the **second** phone with no change
      in Claude. The first phone shows ⚠ *This phone was signed out* with *Sign in with Google*;
      signing in there moves Claude back.
- [ ] *Unlink this phone* on the phone removes it from the account page.
- [ ] thumbwire.com/account/delete asks for a fresh Google sign-in, then DELETE; the phone shows
      it isn't linked any more.

## B. Tools
- [ ] `phone_status` ends with "Thumbwire: accessibility on; notification access on".
- [ ] `screen`, `screen mode=screenshot` (marks drawn), `tap` by id and by text, `scroll`, `swipe`.
- [ ] `type_text` with accents and emoji; `press_key` back, home, recents, notifications,
      collapse, enter (in a search field), delete, volume_up, play_pause.
- [ ] `open_app`, `open_intent` (a Settings page, `tel:`), `list_apps`.
- [ ] `notifications` list, new, history, reply (to a chat app), press, snooze, dismiss.
- [ ] `media status` while music plays; `device_setting` volume, ringer, do_not_disturb; brightness
      (asks for *Modify system settings*, then works); wifi off is refused without allow_risky.
- [ ] `phone_data` contacts: Android asks on the phone; after *Allow*, the call works.
- [ ] `files list Download` asks for *All files access*; after granting, read and write work.
- [ ] `clipboard set` then `get`. `press_key tab` says Android doesn't let apps press it.
- [ ] Slow steps: open a heavy app with `open_app` right after a restart; it's reported as open (or
      the app in front is named) without an error. `tap text=…` on a screen still loading finds
      the element within about 2 seconds.
- [ ] Lock the phone. A tap wakes it; a swipe lock is dismissed; with a PIN, `unlock pin=…` works
      (or returns a clear failure on this phone's lock screen).

## C. Restart
- [ ] Restart the phone and unlock it. Within a few minutes `phone_status` answers through the
      connector, on Wi-Fi and on mobile data alike.

## D. Privacy
- [ ] Text yourself (or receive) "Your verification code is 482913". `notifications`,
      `phone_data kind=sms` and `screen` on the conversation show `[code·…]`, never the digits.
      On Android 15+, note whether the notification says "Sensitive notification content hidden".
- [ ] `screen mode=screenshot` of the conversation has the code's row blacked out.
- [ ] Open a field and `fill_masked` the placeholder: the field holds the code on the phone; the
      result shows only the placeholder.
- [ ] `reveal_masked`: the phone shows *Allow once* / *Deny*. Allow returns the value; Deny and
      waiting 60 s return a refusal.
- [ ] A banking app shows labels only (no screenshot). Set an app to *blocked* under *Settings and
      help › Privacy*: `screen` and `type_text` are refused there.
- [ ] A password field never shows its text, even with "show password" on.
- [ ] *Copy logs* and the activity list contain no hidden values.

## E. Update from 1.0 or an earlier 1.1 beta
- [ ] On a phone that 1.0 (or beta 1/2) paired, install 1.1 over it. It opens on the home screen
      (no setup again), which shows *Thumbwire
      no longer uses Wireless debugging*; *Open Developer options* opens them; *Done* hides the
      note for good. *Copy logs* says nothing about adb.
- [ ] With 1.0's helper app still installed and Thumbwire's own accessibility switch off: the tools
      keep working through the helper (status, screen, tap, back/home), and the home screen asks to
      switch. After turning on Thumbwire's switch, *Remove the old helper* uninstalls it (Android
      asks to confirm) and the tools keep working.

## F. Relay
- [ ] On a fresh install, the *Connect Claude* step shows the link
      `https://relay.thumbwire.com/p/<id>/<secret>/mcp` within seconds.
- [ ] Add that link as Claude's connector; "What's on my screen?" works, by text and by voice.
- [ ] Switch Wi-Fi off (mobile data on): the link keeps working within a few seconds. Switch back.
- [ ] Restart the phone and unlock it: the same link works again without touching the app.
- [ ] `sudo systemctl restart thumbwire-relay` on the server: the phone reconnects by itself.
- [ ] `sudo thumbwire-relay block <link>`: Claude gets "blocked"; the app shows it. `unblock`
      restores it.
- [ ] On a phone that an earlier version set up with its own Cloudflare address: after updating, the
      app shows *Connect Claude* with a `relay.thumbwire.com` link, and the old link stops working.
