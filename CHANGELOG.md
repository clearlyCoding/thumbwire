# Changelog

Every Thumbwire version since the public launch on GitHub, newest first. Times are UTC. The 1.1
betas have no tags or GitHub releases; each is dated by when its APK was built, and listed with the
commits it contains on the `v1.1` branch. The relay server has its own notes in
[relay/CHANGELOG.md](relay/CHANGELOG.md).

**Updating to 1.1 changes Thumbwire's tool descriptions, so Claude asks for approval again**, even
for tools set to *Always allow*. In Claude's connector settings, open Thumbwire and set its tools to
*Always allow* once more.

**Updating from a version that used your own Cloudflare address moves the phone to the relay**, so
its link changes: Thumbwire opens on *Connect Claude* with the new link to paste into Claude.

## The Thumbwire relay (new in the 1.1 betas)

The relay is how Claude reaches a Thumbwire phone without the phone's owner buying a domain or
setting up Cloudflare. It is a small open-source server in this repository (`relay/`), with its own
changelog in [relay/CHANGELOG.md](relay/CHANGELOG.md). The public relay is
`relay.thumbwire.com`, and from beta10 it is the only way Thumbwire reaches Claude.

- **How it works with the app.** Thumbwire on the phone keeps one connection open *out* to the
  relay; nothing on the internet can connect *in* to the phone. Claude sends its requests to the
  phone's address on the relay, the relay passes them to that phone only, and the phone's answers
  come back the same way. Codes, card numbers and other sensitive values are masked on the phone
  before anything leaves it.
- **One address and one secret per phone.** Each phone's address comes from a key that never
  leaves the phone's secure keystore, so it stays the same through restarts, network changes and
  updates. The link adds a secret: `https://relay.thumbwire.com/p/<address>/<secret>/mcp`. Anyone
  with the link can use the phone, so keep it private. *New link* in Thumbwire replaces the secret,
  and the old link stops working at once.
- **Many agents, one phone.** The same link works as a connector wherever you use Claude: claude.ai,
  the Claude apps (voice mode included), Claude Code and other Claude surfaces. Each one plugs back
  into the same phone, and actions on the screen take turns.
- **Protections.** HTTPS with automatically renewed certificates. Phones prove who they are with
  their key. Only Claude's requests to Thumbwire pass through, so the relay can't host web pages.
  Request and size limits, and a block list that cuts off an address at once. The relay stores no
  accounts and no copies of requests or answers, and its logs hold no contents.
  The server itself is hardened, with automatic security updates, a firewall and a locked-down
  service. Abuse reports go to the contact on the relay's home page.

## 2.4.0, December 31, 2026

- **Floating windows can be closed.** `press_key close_floating` drags a floating video or map to Android's X and checks
  that it went. The screen reading names the floating window and says how to close it.
- **Media controls check what happened.** Pause, play and stop go to the app you mean (the one named, the floating one or the
  one playing), and the answer says whether it really stopped or started.
- **Home and recent apps are checked**, and pressed once more when nothing happened. After an approval in the assistant's app,
  Thumbwire also goes back to the home screen or recent apps, not only to an app.
- **More steps say when nothing changed:** back, enter, swipes, opening links and pages, and pasted text that isn't in the field.
- **A few seconds without signal no longer end the connection.** A silent connection is dropped only when a new one can come up.
- **No more long waits after changing networks.** Going back and forth between Wi-Fi and mobile data about six times could make
  the next answer take over a minute. Unused connections inside the phone no longer hold anything up, and none is left behind.
- **File actions are stricter** about the file names they accept.
- **After a drop, the assistant is told what was already done** and to carry on by itself. The same step tried three times
  without effect gets a clear stop.
- **The line at the top stays up** while Claude is on a screen it opened. Between steps it says it's thinking, it says when the
  voice chat has ended, and *Opened by Claude* when Claude has gone quiet. It goes when you're back in Claude's app or go elsewhere.
- **It says why it's muted:** *Muted for your call*, *Muted so you can watch your video*, or the app you're listening to. Android
  doesn't tell apps this, so Thumbwire works it out from what has the sound; it needs notification access.
- **Unmute, on that line.** It pauses the video or music that took the sound. There is no button during a call. The rest of the
  line lets touches through to the app under it.
- **Apps you block stay hidden in more places:** beside another app, in the notification shade, in recent apps and through links.
- **Only your own finger can show an assistant more.** Unticking a hidden detail, opening up a blocked or labels-only app and
  switching on *Finish what I ask* ignore taps made by Claude or ChatGPT. They can still hide more. Screen readers keep working:
  with one on, those switches wait until the assistant has been still for five seconds.
- **"Nothing changed" is right after unlocking too.** Going home from the lock screen could say it although home had opened.
- **Codes are hidden however they're written** (spaced out, with dashes, in other digits), the activity log keeps no typed or
  searched words, and pausing Thumbwire also stops a step that's under way: no more text, Enter, tap or swipe is started after it,
  and a scroll or swipe that is still moving ends there.
  Android's own log on the phone then gets the kind and times of the last step, never its words.
- **Enter only follows text that arrived.** With two apps on the screen, Android can give a web page an empty paste, or the text copied
  before. Thumbwire now checks that the app is in front, taps the text box if it isn't, and leaves Enter alone when it can't be sure. In a
  web terminal it presses the keys itself on Android 13 and newer, without the clipboard, and only then Enter. On older phones, and for text
  of several lines or over 200 characters, it pastes and waits until the page shows the text. A box that takes only a few characters keeps the ones that fit.
- **The paste key works in the browser.** Android often names the browser's outer frame as the place with the cursor, and that takes
  no paste. Thumbwire now looks inside it for the text box.
- **Pausing a video can't hang up on you.** Pause and stop no longer reach the voice chat itself, nor does a repeated tap on its window.
- **Shorter guidance for the assistant**, so that all of it is read: finish the whole job, don't ask again, what to do after a drop.
- **Relay code:** a phone that comes back while its old connection still hangs is answered at once, not after 5 seconds.
- **Tested mostly on Android's emulator.** On a real phone so far: the update from 2.3, the connection, opening apps, and
  reading and scrolling the screen.

## 2.3.0, December 29, 2026

- **A shorter setup.** Three steps instead of four, and by count 5 taps instead of 14 up to the connect
  step on most phones (13 instead of 23 when Android blocks the first switch). Every approval is still
  the person's own tap; Thumbwire opens the right place and comes back by itself afterwards.
- **The first screen is about one thing**: a picture of the switch to turn on, and the button that opens it.
  Claude or ChatGPT is asked at the connect step, where it first matters.
- **Connecting Claude ends with one *Allow* on the phone.** *Add to Claude* opens Claude's form filled in,
  with no secret in it; the phone then asks whether Claude may use it, and gives Claude a key of its own.
  *New link* ends it. The filled-in form with your link, and adding it by hand, stay as other ways.
- **When Android blocks the switch**, one *Unlock it* button opens the right page with a picture of the
  line to tap, and the switch opens again afterwards.
- **A floating guide** at the top of Android's battery question and on Claude's or ChatGPT's page, once
  Thumbwire is on. It only points: touches go through it, it stays off Android's own buttons, and it
  goes away when the step is done.
- **Notifications wait** until something works, so the first day needs two of Android's approvals, not four.
- **"It works":** at the end Thumbwire gives one thing to ask and says when Claude has done it.
- **Phones that are already set up** don't see any of this. Thumbwire Lite's setup is unchanged.
- **Taps that an app ignores.** Some lists, such as the files in Android's own file picker, only listen
  to a real finger. Thumbwire now presses those rows the way a screen reader does. A single tap is
  never done twice.
- **Tested on Android's emulator.** The new setup hasn't been through a real phone with a real Claude or
  ChatGPT account yet. *Didn't work? Try another way* on the connect step leads to the older way.

## 2.2.0, December 27, 2026

- **ChatGPT.** Pick Claude or ChatGPT on the first screen, on the connect step or under *Settings and
  help*: the steps, buttons and words follow. The link is the same for both, and both can use the
  phone at once. No account or sign-in is added.
- **The private link works for ChatGPT too**, encrypted from ChatGPT to the phone. The older link stops
  as soon as one of them uses the private one. If the other one was still on the older link, Thumbwire
  says so and gives the new link for it.
- **Fewer questions from ChatGPT.** ChatGPT asks before every tool that can change something, so the
  looking part of notifications, files, the clipboard and media is offered to it under names of its
  own, which refuse to do anything but look. Claude's tools are unchanged.
- **Back to the right app.** After an approval in the ChatGPT app, Thumbwire returns to the app it was
  working in, as it does with Claude.
- **"Hey Thumbwire"** (official app only) goes straight into voice, with no chat in between: Claude's, or
  ChatGPT's if that's the one you use. It also uses far less battery while the room is quiet.

## 2.1.0, December 27, 2026

- **A dropped connection never causes a second tap.** The phone now remembers what became of an action
  whose answer got lost. The next answer says whether it was done, and Claude's next action is held once,
  with that report, instead of being done on top of it. When several of Claude's chats use the phone, the
  same action is held until the chat that repeats it has been told. Kept in memory for ten minutes at
  most; answering and ending calls are never held.
- **Back in under 5 seconds when the connection dies while Claude is using the phone.** For two minutes
  after each request the phone asks the relay for a sign of life every second, and connects again when
  none comes for 3 seconds. The first tries are quick (a quarter of a second, half, one, two) instead of
  waiting up to a minute. On an idle phone nothing extra is sent, to save the battery: there a dead
  connection is still noticed after 35 seconds. When the connection dies while a screenshot is on its way
  out, the phone first gives the picture time to get through on a slow network, down to 200 kbit/s.
- **Buttons under a floating window work the first time.** Thumbwire taps a part of the button that isn't
  covered, or moves a picture-in-picture window such as Maps out of the way, checks that it moved, and
  says so. It never moves the window of an app you blocked, and other apps' pop-up windows are still left
  alone, with the reason. `scroll` starts beside the window. Android takes a touch just outside a
  picture-in-picture window as resizing it, so Thumbwire keeps clear of its edge too.
- **Claude is told when a tap did nothing.** When the screen didn't change, the answer starts with that
  instead of "Tapped". On pages that don't show Thumbwire everything, such as a PIN pad, it says that it
  can't tell.
- **Verification codes with one box per digit** are filled in one go, also when the message
  writes the code as 482-913 or G-482913. If the page goes on by itself after the last digit, nothing more
  is typed and Enter isn't pressed. The digits stay hidden from Claude, in
  the screen read and in screenshots.
- **A code written with a dash or a space**, like 482-913, goes into a single field as its digits only.
  Before, a field for six digits took the dash as one of the six and lost the last digit.
- **When an app goes on by itself as soon as a field is full**, the text no longer lands a second time in
  the next page's field, and Enter isn't pressed there.
- **Finish what I ask**, a new switch in *Options*, off until you turn it on. With it on, Thumbwire no
  longer tells Claude to ask again before it sends, books, orders, confirms or enters a verification code
  that you asked for. Claude has rules of its own, which this doesn't change.
- **An end-to-end encrypted link.** Each phone can now have a link of its own that is encrypted all the way
  between Claude and the phone, so no one but you and Claude can see what's going on: the phone holds the only key, and the relay passes on what it
  can't read. The relay still sees which phone is connected, when, and how much data passes. After the
  update Thumbwire offers the new link; the old one works until Claude first uses the new one, and is then
  refused. The new one is a new connector in Claude, so set its tools to *Always allow* again. A relay that
  doesn't offer private links works as before.
- **The Claude skill no longer stops at every verification code and order confirmation.** With the switch
  off, a payment still needs your yes at the time. Passwords, CAPTCHAs, sign-in approvals and fingerprint
  prompts are still yours.

## 2.0.1 (no release of its own; everything here is in 2.1.0)

- **A tap on a button hidden by a floating window now fails with the reason** ([issue #2](https://github.com/clearlyCoding/thumbwire/issues/2)).
  With a floating window (picture-in-picture, such as Maps, or a pop-up window) over the button, the
  window got the tap and Thumbwire still said it was done. `tap`, `type_text` and `scroll` now name the
  window in the way and say how to move it. For a tap on an element under a picture-in-picture window,
  Thumbwire first tries a part of the button that is open, or drags the window aside without closing it,
  and refuses only if that doesn't work. A tap by x,y that was meant for the window itself goes
  through when it is sent a second time.
- **Copy logs shows when the phone lost and regained the relay** ([issue #1](https://github.com/clearlyCoding/thumbwire/issues/1)):
  the last 80 changes, with the time, how long the connection had lasted and why it ended. They stay on
  the phone, survive a restart of the app, and leave out the phone's address.
- **Enter goes through in web terminals.** Right after a tap or typing, a page such as a server console could
  refuse Enter, because Android was pointing at the browser's frame instead of the box in the page. Thumbwire
  now finds the box inside the frame and retries for up to about 2.5 seconds, and never when Enter may
  already have gone in. If Enter still fails after `type_text`, the message says the text is already typed.
- **The phone reconnects sooner when its mobile data goes silent.** Thumbwire now notices a dead connection
  to the relay after 35 seconds instead of 80, and connects again by itself. While Claude is using the
  phone it checks every few seconds and notices within about 10. A connection that was working is tried
  again in under a second, and later tries wait 15 seconds at most (before: up to a minute).
- **Claude finds out what already ran.** When the connection drops before an answer gets through, the next
  answer lists the actions that did run, so Claude doesn't do them twice. While the phone is locked, it
  names only the tools.
- **The relay tells Claude why a call failed** instead of a bare server error: the phone isn't connected,
  its connection dropped before it answered, it didn't answer in time, it is busy, or the link has been
  replaced. When the action may already have been done, the message says so. Requests that got no answer
  now have their own line in the relay's log, in the same form as the others (relay ID, method, result
  code, time and sizes; never contents).

## 2.0.0, December 25, 2026

- **Free, for everyone.** Every tool in the full app works on every phone, with no plans, prices or
  limits, and nothing to buy.
- **"Hey Thumbwire".** Say it and Thumbwire opens Claude's voice mode. It's off until you turn it on
  under *Settings and help › Options*, and only then does Android ask for the microphone. The phone
  listens by itself: nothing is recorded, and no sound leaves the phone. It uses some battery. After a
  restart, Android wants one tap on Thumbwire's notification before it listens again. Saying it again
  can bring back your last voice chat instead of starting a new one; a fix is coming. The voice model
  (about 1.7 MB) comes from the Thumbwire relay, and only the official app gets it. **This part's code
  isn't in this repository**, so an app you build yourself doesn't have it. Everything else is here.
- **Your link changes once.** Thumbwire 2 makes a new key in the phone's secure hardware, one the
  relay can check, and the phone's address comes from that key. After updating from 1.1, Thumbwire
  opens on *Connect Claude* with *Your link changed*. In Claude, remove the old Thumbwire connector
  and add it again with the new link; the old one stops working. *Settings and help* shows *Verified* on the link card when
  the relay has checked the phone. There is still no account and no sign-in.
- **Locked-phone mode.** While the phone is locked with a PIN, pattern or password, Claude can only do
  harmless things: play or pause media, change the volume, read the battery and time, set timers and
  alarms, answer or end a ringing call, open the emergency dialer (you press call), and say which
  apps have notifications without what they say. Everything else waits until the phone is unlocked.
- **Two new tools, 22 in all.** `call` answers or ends a ringing call and opens the emergency dialer.
  `timer` sets timers and alarms. Claude asks you to approve Thumbwire's tools again after this
  update: set them to *Always allow* once more.
- **Typed text no longer lands twice.** When Claude typed into a field, the text sometimes
  appeared twice ("hellohello") with Android's "pasted from your clipboard" notice, and Claude
  had to clear the field and type again. Thumbwire set the field's text, then checked it at once;
  many apps (newer Google apps, web pages, the Claude app) show new text a moment later, so the
  check saw the old text, counted typing as failed and pasted a second copy. Fields that reformat
  what they get, such as phone numbers, or trim a trailing space failed the check the same way.
  Typing now waits up to about a second for the text to show, reads the field again before any
  paste and stops if the text is there, counts a paste as done when the text shows even if the
  app reports a failure, and tries again only when nothing can have been typed. (Commit 30b955e.)
- **A code filled twice stays hidden.** The same doubling could hit `fill_masked`, which fills a
  hidden code into a field (seen on a Chrome page: 482913482913). The fix above covers it, and as a
  second guard a hidden value typed twice or more in a row now shows as one placeholder per copy
  (`[code·a1][code·a1]`) instead of as the plain digits. A code inside an unrelated longer number
  is still left alone.
- **Typing reaches the right box without a tap first.** `type_text` and `fill_masked` now type into
  the box they were given, focusing it themselves and waiting for slow pages, instead of whatever
  box had focus. Before, a code could fail to go in, or go into another field.
- **Claude's call card no longer gets in the way.** During a voice call, Claude or Claude Duet can
  show a small card over the home screen and other apps. Thumbwire now swipes it out of the way when
  it goes to the home screen or an app, and before it taps, types, scrolls or swipes, checks that
  it's gone, then carries on. A floating card goes to the side of the screen, where Android 12 and
  later tuck it away, and a pop-up call notification goes back up; neither closes the card or
  presses its buttons. If it won't move, Thumbwire says so and never taps through it. Other apps'
  floating windows (a video, a map), Claude's approval requests and phone calls are left alone.
- **Apps that aren't running open straight away again.** Thumbwire now waits up to 3 seconds (was
  half a second) for Android to start an app before opening it from the home screen or app drawer.
  Android can take 1.3 to 2 seconds to start an app that isn't running, and the old half second
  sent most of those to the home screen route, which interrupted the start (6 to 9 seconds, at
  worst 20). A launch Android really blocks still goes the home screen way, 3 seconds in, and the
  reply says how the app opened. Opening an app you had left no longer says "the screen looks
  unchanged" when it shows the same screen as before.
- **Unlocking with your PIN is steadier.** Thumbwire waits for a slow keypad and tries again, though
  never once a key was pressed, so trying again can't count as a wrong PIN. With an alarm or a finished
  timer showing over the lock screen, it brings up the PIN screen without touching the alarm.
- **Settings pages and dark mode.** Settings pages open on the page Claude asked for instead of the
  last one you had open. `device_setting` can turn dark mode on and off, through Android's own Dark
  theme page.
- **Pages that hide what's on them.** Android 14 and newer let a page keep its content from apps like
  Thumbwire (the Wi-Fi page on Android 17 does). Claude now gets a screenshot of such a page right
  away instead of about 12 seconds of retries. Thumbwire can't black out anything in that picture, and
  says so.
- **See what Claude is doing.** While Claude works, a small see-through line under the status bar
  says what it's on ("Opening Sam's chat to get the address"), with a blue wire running along its
  bottom edge. Claude can send the words with any tool call (`doing`, new and optional); without
  them Thumbwire writes a plain line ("Opening Maps"). It goes about ten seconds after the last
  step, or two seconds after Claude goes back to its own app. Touches go straight through it, and
  Claude never sees it: the line blanks itself for the moment a screenshot is taken (you may see it
  blink), and its window is left out of what Thumbwire reads from the screen. Your own screenshots and
  recordings do show it. Codes, card numbers and other long numbers never show in it, and on a
  locked phone it names no app or person. The wire stands still when animations are off. It needs
  Thumbwire's accessibility service, so Thumbwire Lite doesn't have it.
- **Which tools Thumbwire Lite has.** One map in the app (`Tiers`) says which tools are in Thumbwire
  Lite: `phone_status`, `notifications` (all but pulling the shade down), `media`, `open_app`,
  `list_apps` and `phone_data` contacts, the ones that need no accessibility service. The full app
  has every tool. In Lite, Claude is offered only the Lite tools, with Lite descriptions and
  instructions, anything else gets a short refusal, and no result carries the screen or the app in
  front. A tool added later and left off the map stays out of Lite.
- **Thumbwire Lite build.** `FLAVOR=lite app/build.sh` builds Thumbwire Lite for Google Play
  (package `com.thumbwire.lite`, its own app): `AndroidManifest.lite.xml` has no accessibility
  service and none of the permissions Play restricts, and it always offers the Lite tools only.
  It opens apps by starting them directly, since it has no accessibility service.
- **Tests.** `app/test/jvm/run.sh` now also runs `TiersTest`, which fails if a tool of
  the full app can reach Lite, or the full app holds one back: the map against `tools.json`, what
  Claude is offered and allowed in each app, the Lite wording, and the Lite manifest.

## 1.1.0, December 23, 2026, 02:33 (commits 5426664, f69ec65, f80ec2f and 3fc4c58)

The last version of Thumbwire 1: the production-ready app, with every tool available to everyone.
It is beta10 with three changes:

- **Shortcuts past Android's block on apps from outside the Play Store.** On Android 13 and newer,
  a Thumbwire installed from a file starts with its switches greyed out, and the phone says "App
  was denied access" (Android 17) or "Restricted setting". Thumbwire's help card now uses
  those words and walks through the fix in Android's own order, a button for each step: *Open
  Accessibility*, tap the grey Thumbwire and close the warning (Android shows the next option only
  after that); *Open app info › ⋮ › Allow restricted settings*; then *Turn Thumbwire on*. The
  notification step has the same card. It shows after a first try in setup, and whenever Thumbwire
  is switched off.
- **Setup waits for "Always allow".** Setup step 4 used to move on the moment Claude connected,
  which is when you tap *Add* in Claude, so its reminder to set Thumbwire's tools to *Always
  allow* vanished before you could act on it. Now step 4 changes to "Claude is connected! One last
  thing": *Open Claude*, tap Thumbwire, set its tools to *Always allow*, then tap *I've set Always
  allow*. Phones already connected to Claude before updating skip it.
- **Tap-by-tap setup instructions.** Each button in these steps goes straight to its screen
  (Thumbwire's App info, Accessibility, Thumbwire's notification access, Claude's connectors), and
  the steps say exactly what to tap there. *Connect Claude* follows Claude's current screens: *Add
  › Custom › Web*, the name and link, *Continue*, and *No sign in* under *Authentication*. For
  *Always allow*, *Open Claude* goes to your connectors, where you tap Thumbwire and choose *Always
  allow* (not *Always ask*).

## 1.1.0 beta10, December 22, 2026, 22:12 (commit cb0ea85)

- **The relay is the only way in.** The "My own Cloudflare address" option, the box for another
  relay's address, the tunnel code and the bundled Cloudflare program are gone. The app has no
  native code any more: about 240 KB instead of 19.5 MB, one APK for every phone.
- **Phones set up with a Cloudflare address move to the relay once.** The old settings are
  forgotten and Thumbwire opens on *Connect Claude* with the new link. Phones already on the relay
  keep their link.
- **No one-time notes on the home screen after updating** (the reminders about approving again,
  Wireless debugging and the old helper app).
- The README has no Cloudflare setup and no testing notes; the skill, the manual checklist and the
  relay guide follow. The third-party notices list only what the app ships (the Inter typeface).

## 1.1.0 beta9, December 22, 2026, 21:50 (commit 287a428)

- **The public relay at `relay.thumbwire.com` is the default.** New installs, and phones without
  their own Cloudflare address, connect through it with no setup.
- Checked live: the app's relay code connected through `relay.thumbwire.com`, and requests sent the
  way Claude sends them reached it and came back (a normal request, a 3 MB answer, ten at once, and
  a wrong link refused).

## Relay install script update, December 22, 2026, 21:38 (commit c4c19d1)

The relay's install script can set the relay up behind a reverse proxy on the same server
(`RELAY_PROXY_LISTEN`). Relay server only; in no app build.

## 1.1.0 beta8, December 22, 2026, 21:35 (commit 9c73a0a)

- **New look, as approved.** Deep navy screens, thick white outlines, hard offset shadows and
  bright blue buttons that sink into their shadow when pressed, in the Inter typeface (bundled;
  SIL Open Font License). A new logo: a blue tile with three thumbprint loops and a wire.
  - Welcome: "You lead. Claude helps.", "Don't tap. Just say it.", the tags *You stay in charge*,
    *Free, MIT* and *Android 11+*, then *Let Claude help* or *Not right now*.
  - Step 1, *Turn on Thumbwire*, has a small switch that flips on to show what to do, and the
    *Unlock Thumbwire* help in a dashed card.
  - Steps 2 to 4 (*Allow notifications*, *Keep Thumbwire running*, *Connect Claude*) are one list,
    "Four steps. All on the phone.", with the current step in blue and its button under the list.
  - The home screen and *Settings and help* use the same style.
- **Any phone request goes to Thumbwire.** "Open my Gmail", "show me Maps", "I need to get to my
  sister's house": the skill, the server instructions and every tool tell Claude to just start,
  without asking how, and that it can reach any app through the home screen and app drawer.
- This changelog, covering every version since the launch.
- Claude asks for approval again (the tools changed).

## 1.1.0 beta7, December 22, 2026, 21:06 (commit 8a23d60)

- **Full control, stated in every tool.** Each tool says Thumbwire reads and acts, so Claude never
  concludes it is read-only when only some tools are offered to it, and passes the action on.
- **Act right away.** Claude is told to make the first visible move at once and never go quiet.
- **Apps open within half a second.** If Android doesn't visibly start an app in half a second,
  Thumbwire opens it like a person would: Home, its icon there, or the app drawer. If that fails,
  Android is asked again, and the reply says which way it opened.
- `press_key` can open the app drawer (`all_apps`).
- Relay: the server can now run behind a reverse proxy on the same machine. What the relay is and
  how it protects phones: *The Thumbwire relay* above, and the relay's own
  [changelog](relay/CHANGELOG.md).
- Settings screens opened from Thumbwire return to Thumbwire on Back.
- Claude asks for approval again (the tools changed).

## Relay server update, December 22, 2026, 20:20 (commit 04fc4db)

Made by another Claude session; it changes the relay server only and is in no app build. The relay
can run behind a reverse proxy (`-proxy-listen`), and the relay has its own changelog.

## 1.1.0 beta6, December 22, 2026, 19:28 (commit 92a0b9e)

- **Simpler app for first-time users.** One step per screen with one big button, moving on by
  itself: welcome, turn on Thumbwire (with the *Unlock Thumbwire* card when Android restricts the
  switch), notifications and background running (both skippable), then *Connect Claude*.
- *Connect Claude* shows *Copy my link* and *Open Claude*, and moves on to *Thumbwire is on* by
  itself when Claude connects.
- The home screen is one status, *Open Claude* and *Pause*; everything else is under *Settings
  and help*. Plainer wording in the status notification.
- Phones that Claude has used before open on the home screen after updating.

## 1.1.0 beta5, December 22, 2026, 17:12 (commit 6abf337, 16:41)

- *Always allow* is its own setup step in the app, the README and the skill.
- A one-time note when an update changes the tools, because Claude then asks again.

## 1.1.0 beta4, December 22, 2026, 08:51 (commits 5d814f6, ab7d0e7, 7444fe4)

- **The Thumbwire relay** (relay 0.1.0): a small server that gives every phone a permanent
  address, with no domain or Cloudflare account (see *The Thumbwire relay* above). It comes with an
  install script and an operator guide, and can use its own certificate.
- In the app: *Options › How Claude reaches this phone*, a relay or your own Cloudflare address.
  The relay link survives restarts and network changes.
- The dashboard stopped redrawing on every tool call, which had swallowed taps.

## 1.1.0 beta3, December 21, 2026, 21:03 (commit 101b3bd)

- **No Wireless debugging and no adb at all.** Power mode, pairing, the adb client, Conscrypt,
  the `shell` tool and the secure-settings permission are gone. Every tool works through
  Thumbwire's accessibility service, its notification listener and Android's own APIs.
- Phones paired by 1.0: the pairing key is deleted, and a note suggests turning off Developer
  options.
- **Retries on slow phones**: empty screens, buttons that appear late, apps slow to open,
  interrupted gestures and screenshots are retried. Claude is told to try again up to three times
  before giving up, and never to repeat anything that was sent.
- Keys Android doesn't let apps press say so; Wi-Fi and Bluetooth go through quick settings.

## 1.1.0 beta2, December 21, 2026, 20:26 (commit db40bf0)

- *Turn off Power mode*: forgets the pairing and closes the adb port for good.
- When Claude's approval prompt comes to the front, Thumbwire goes back to the app Claude was
  working in before it acts.
- Clear errors when Power mode's link is down; the status says when the phone is off Wi-Fi.
- An interrupted tap is not repeated.
- A picker for each app's privacy level.

## 1.1.0 beta1, December 20, 2026, 19:18 (commits 23c8a9b to 807f536, 16:02 to 19:18)

- Thumbwire's accessibility service and notification listener run inside the app; the separate
  helper app is no longer needed.
- **Standard mode**: every tool without adb; Power mode (Wireless debugging) became optional.
- Setup for both modes, Android's restricted-settings unlock, background running, optional
  permissions, removal of the old helper, and a warning when Advanced Protection blocks
  accessibility apps.
- The update from 1.0 finishes by itself, and Standard mode comes back after a restart on its own.
- **Privacy masking**: one-time codes, card, bank and ID numbers reach Claude as placeholders.
  `fill_masked` types one into a field without Claude seeing it; `reveal_masked` asks on the phone.
  Screenshots black out password fields and masked values. Banking, payment, password and health
  apps show Claude labels only.
- README, skill and tool descriptions updated; version 1.1.0.

## 1.0 documentation updates, December 20, 2026 (main branch)

No new app build.

- 03:52 (cebe4d7): a README edit by the owner on GitHub.
- 04:09 (4d9d62e): the README records that Thumbwire stayed connected off Wi-Fi and reconnected
  after a restart, tested on a real phone.
- 04:11 (2187dec): a tip to let Claude in Chrome do the Cloudflare steps.

## 1.0.0, December 20, 2026: launch on GitHub

- The repository was created at 03:29 (fd17683, GitHub's initial commit). The first public version,
  f03194c, is tagged `v1.0.0`. The GitHub release *Thumbwire 1.0.0* was published at 03:41 with
  `Thumbwire.apk`, `thumbwire-skill.zip` and `SHA256SUMS.txt`.
- An Android app that lets Claude operate the phone through the phone's own Wireless debugging,
  with pairing and adb over TLS built into the app. It runs an MCP server on the phone, reached
  through a Cloudflare Tunnel on the user's own domain, plus an accessibility helper app. It ships
  with the `thumbwire` skill for Claude.

## Notes on dating

- f03194c's own date (00:40) is earlier than the GitHub commit it sits on (03:29). It was written
  before the repository existed and placed on top of GitHub's first commit when pushed.
- beta5 was committed at 16:41 and built at 17:12, after an emulator check; same code.
- beta8, beta9 and beta10 were built within minutes of their commits. 1.1.0 was built at 02:33
  on December 23 and checked on an Android 17 emulator before its last commit; same code.
- Versions before the GitHub launch (the "Phone Bridge" prototypes) were never in this repository
  and are not covered.
