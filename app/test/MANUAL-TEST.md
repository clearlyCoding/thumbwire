# Thumbwire 1.1: manual test on a real phone

Run these on a physical phone (Android 11 or newer; ideally one Pixel-style and one Samsung) before
a release. Use Claude (claude.ai or the app) with the Thumbwire connector, or any MCP client.
Tick each line; note the phone, Android version and what happened when something fails.

## A. Fresh install (as someone who has never used it)
- [ ] Hand the phone to someone non-technical with only "set up Thumbwire". Note where they hesitate.
- [ ] Install the APK from a file. Open Thumbwire: "Turn on one switch.", with a picture of Thumbwire's switch
      (Samsung says *Tap Installed apps* first) and one button. Nothing about Claude or ChatGPT to pick
      yet. *Not right now* closes the app. Nothing asks for notifications yet.
- [ ] *Open the switch* opens Thumbwire's switch or the list it is in; note which, and whether Thumbwire
      is highlighted. A short hint shows over Settings, twice, and covers no button.
- [ ] Switch on and tap *Allow*: Thumbwire comes to the front by itself within a second or two. If not, a
      label says *Go back to the Thumbwire app*. Note which. Switching it on later from Settings, not
      from Thumbwire's button, doesn't bring Thumbwire up.
- [ ] Android's battery question opens by itself, once, with *One more: tap Allow* at the top of the
      screen, clear of the question. *Allow* goes on to *Connect Claude*; so does *Skip for now* after *Deny*.
      Android accepts the tap on *Allow* while the label shows.
- [ ] Blocked switch (Android 13+, installed from a file): tap the grey switch, close the message, come
      back: "Your phone said no." *Unlock it* opens App info; *⋮ › Allow restricted settings* is there.
      Come back: the switch opens by itself and now turns on. Note the exact words on this phone.
- [ ] The same, but press *Unlock it* before ever touching the grey switch: the three dots are missing,
      and the small text on the screen gets you there.
- [ ] *Connect Claude* asks *Which one do you use?* first; picking ChatGPT changes the steps.
- [ ] *Connect Claude*: the link appears within seconds, and *Add to Claude* opens Claude's form filled
      in. The floating label points at *Continue*, then *Add*, moves with the page, and touches go
      through it. Where the form asks about *Authentication*, it says *With "Sign in now" picked*.
      It goes away when Claude connects, when you leave the browser, and when you come back.
- [ ] *Open Thumbwire* on the page after that brings up *Claude wants to use your phone*, with nothing
      floating over it. *Allow* goes back to the browser and Claude is connected; *Don't allow* isn't.
      *Didn't work? Try another way* and then adding it by hand work too.
- [ ] After adding it, Thumbwire says Claude still asks first. Its button opens your connectors, with the
      label pointing at Thumbwire. *I've set Always allow* moves on to *Try it out*.
- [ ] Ask Claude to "Open Maps". Back in Thumbwire: *It works. Claude opened Maps.* *Allow notifications*
      there opens Thumbwire's own switch. *Done* shows *Thumbwire is on*.
- [ ] With TalkBack, and with the largest text size: every screen can be read and every button reached.
- [ ] A phone that was connected to Claude before updating goes straight to *Thumbwire is on*
      (no *Always allow* step).
- [ ] Developer options stay off throughout; nothing mentions Wireless debugging or pairing.
- [ ] Home: *Open Claude* opens the Claude app; *Pause Thumbwire* then *Turn Thumbwire on* work;
      *Settings and help* opens, and the back button returns home.

## A2. Thumbwire 2: new phone key
- [ ] Update from 1.1 on a phone that was connected: Thumbwire shows *Connect Claude* again with
      ⚠ *Your link changed* and *Copy my link*. The link's address part (after `/p/`) is new.
      Remove the old Thumbwire connector in Claude and add it with the new link: Claude works.
- [ ] The old link no longer reaches the phone.
- [ ] The relay's admin page shows this phone as *verified* (an official build on a stock phone).
      A debug build signed with another key shows *modified*; an emulator *unverified*.
- [ ] *Settings and help* shows ✓ *Verified* on the *Your link for Claude* card (in Lite, nothing).
- [ ] There is no sign-in anywhere, in the full app or in Lite.
- [ ] A second phone gets its own link, and the first phone keeps working.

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

- [ ] Taps an app ignores (2.3): in any app, attach a file so that Android's file picker opens. Ask Claude to
  open a folder, then to pick a file in it. Both work the first time.
- [ ] The same in WhatsApp's "Send to" list, with your own "Message yourself" row only. If the first tap does
  nothing, the answer says so and the second one ticks the row. Go back without sending.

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
