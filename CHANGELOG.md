# Changelog

Every Thumbwire version since the public launch on GitHub, newest first. Times are UTC. The 1.1
betas have no tags or GitHub releases; each is dated by when its APK was built, and listed with the
commits it contains on the `v1.1` branch. The relay server has its own notes in
[relay/CHANGELOG.md](relay/CHANGELOG.md).

**Updating to 1.1 changes Thumbwire's tool descriptions, so Claude asks for approval again**, even
for tools set to *Always allow*. In Claude's connector settings, open Thumbwire and set its tools to
*Always allow* once more; the app shows a reminder.

## 1.1.0 beta8, December 22, 2026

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
  address, with no domain or Cloudflare account. Phones connect out to it and prove who they are
  with a key kept in Android's keystore. Only Claude's requests to Thumbwire pass through, with
  rate limits and a block list. It includes an install script and an operator guide, and can use
  its own certificate.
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
- Versions before the GitHub launch (the "Phone Bridge" prototypes) were never in this repository
  and are not covered.
