# Thumbwire

Created by [@clearlyCoding](https://github.com/clearlyCoding).

*An independent open-source project. Not made by, affiliated with or endorsed by Anthropic or
Google. Claude is a trademark of Anthropic, PBC. Android is a trademark of Google LLC.*

Thumbwire lets Claude operate your Android phone, by text or by voice in the Claude app. Claude
can read the screen, tap and type, open apps, read and answer notifications, change settings,
control media, look up contacts, messages and the calendar, and carry out multi-step tasks
across apps.

It is one Android app, with no computer, cable or root, and no Developer options: you turn on two
switches in Settings. It uses Android's accessibility service and notification access, runs an
MCP server on the phone, and reaches Claude through a Thumbwire relay (no setup) or a Cloudflare
Tunnel on your own domain. Before anything leaves the phone, it hides one-time codes, card numbers
and similar values. Thumbwire never uses adb, USB debugging or Wireless debugging.

```
Claude (app or claude.ai)
  │  HTTPS, through Anthropic's servers
  ▼
a Thumbwire relay (relay/)            or   Cloudflare, on your own domain
  │  the phone's own WebSocket              │  Cloudflare Tunnel
  ▼                                         ▼
Thumbwire app: MCP server on 127.0.0.1:8765, masking every result
  └─ its accessibility service and notification listener
```

[What Claude can do](#what-claude-can-do) · [Requirements](#requirements) ·
[Quick start](#quick-start) · [Everyday use](#everyday-use) · [Privacy](#privacy) · [Permissions](#permissions) ·
[Security](#security) · [Troubleshooting](#troubleshooting) · [Limitations](#limitations) ·
[Build from source](#build-from-source)

## What Claude can do

Thumbwire gives Claude 20 tools:

| Area | Tools |
|---|---|
| See | `phone_status`: battery, Wi-Fi, volumes, lock state, foreground app, new notifications. `screen`: the on-screen elements as a numbered list, or a screenshot. |
| Act | `tap` (also long-press and double-tap), `type_text` (replaces a field's text or adds to it; any language, emoji included), `scroll`, `swipe` (multi-finger too), `press_key`, `unlock` (with a PIN you give), `wait` |
| Apps | `open_app` (by name), `list_apps`, `open_intent`: deep links such as message drafts, navigation, alarms, timers, calendar events and any Settings page |
| Notifications | `notifications`: list, new since the last check, history, open, dismiss, snooze, press their buttons, reply inline |
| Settings | `device_setting`: volumes, ringer, Do Not Disturb, brightness, rotation, screen timeout, font size, flashlight |
| Data | `phone_data` (contacts, SMS, call log, calendar; read-only), `files` (shared storage), `clipboard`, `media` (play, pause, skip, search and play) |
| Privacy | `fill_masked`: type a hidden code into a field without Claude seeing it. `reveal_masked`: ask you on the phone before Claude sees one. |

Android doesn't let apps switch Wi-Fi, Bluetooth, mobile data, airplane mode, location, NFC, dark
mode or battery saver, or press keys such as Tab. Claude does those on screen through quick
settings instead.

When the phone is slow (an app still opening, a screen still loading), Thumbwire waits and looks
again before reporting a problem, and Claude tries again instead of asking you to repeat yourself.
It checks the screen first, so nothing is sent twice.

## Requirements

- Android 11 or newer.
- A Claude plan that supports custom connectors.
- An address Claude can reach, one of:
  - **a Thumbwire relay** someone you trust runs (see [`relay/`](relay/README.md) to run your own),
    with nothing to set up; or
  - **your own domain on Cloudflare** (from about $10 a year) with a free Cloudflare account. Claude
    can't use Cloudflare's free temporary `trycloudflare.com` links, because Cloudflare blocks
    Claude's requests to them.

## Quick start

About 5 minutes with a relay, or 15 with your own domain. Steps 1 and 2 happen on the phone.

### 1. Install the app

On the phone, download `Thumbwire.apk` from the
[latest release](https://github.com/clearlyCoding/thumbwire/releases/latest) and open
it. When Android asks, allow your browser or Files app to install unknown apps. If Play Protect
calls the app unrecognised, tap *More details › Install anyway*.

### 2. Follow the steps in the app

Open Thumbwire and tap *Let Claude help*. Step 1 has its own screen; then a list of the four steps
shows where you are, with the current step's button under it. Each button opens the right setting,
and the app moves on by itself when a step is done:

1. **Turn on Thumbwire:** tap *Open settings*, tap *Thumbwire* (on Samsung, under *Installed
   apps*), switch it on and tap *Allow*. Android warns that the app can see and control the
   screen: that's what lets Claude use the phone. If the switch is grey or Android says
   "Restricted setting" (Android 13 and newer, for apps installed from a file), the app shows how
   to unlock it: *Unlock Thumbwire*, then *⋮* (top right) › *Allow restricted settings*.
2. **Allow notifications:** tap *Allow notifications* and switch Thumbwire on, so Claude can read
   and answer them. Can be skipped.
3. **Keep Thumbwire running:** tap *Keep it running*, then *Allow*. On Samsung, also add Thumbwire
   under *Settings › Battery › Background usage limits › Never sleeping apps*. Can be skipped.
4. **Connect Claude:** see step 4 below.

### 3. Give it an address

**With the Thumbwire relay** (the normal way): Thumbwire uses the public relay at
`relay.thumbwire.com` by default, so there's nothing to do here; the app's *Connect Claude* step
shows your link within seconds. To use another relay, open *Settings and help › Options › How
Claude reaches this phone*, tap *Thumbwire relay*, enter the relay's address (for example
`relay.example.com`) and tap *Use this relay*. The relay's
operator can see what passes through it, so use only a relay you trust. To build Thumbwire with
your own relay as the default, set `default_host` in `app/assets/relay.json`.

**With your own domain on Cloudflare** (advanced; easiest on a computer):

**Tip:** let Claude do this step with you. On a computer, open dash.cloudflare.com in Chrome, then
copy this whole section into [Claude in Chrome](https://support.claude.com/en/articles/12012173-get-started-with-claude-in-chrome)
and ask it to set it up. It clicks through the dashboard for you; pasting the install command into
Thumbwire on the phone is still yours to do.

At [dash.cloudflare.com](https://dash.cloudflare.com):

1. Buy a domain under *Domain Registration › Register Domains*, or add one you already own.
2. Open the domain and go to *Security › Settings*. Under *AI Crawler and Agent access policies*
   (formerly *Block AI bots*), allow agents. Leave *Bot Fight Mode* off.
3. Go to *Networking › Tunnels › Create Tunnel*, name the tunnel (for example `phone`) and copy
   the install command it shows. The command contains the tunnel token, which starts with `eyJ`.
4. Open the tunnel's own page. The creation wizard keeps *Continue* greyed out until a connector
   is running, so add the route there instead: *Routes › Add route › Published application*.
   Enter subdomain `phone`, your domain, type *HTTP* and URL `127.0.0.1:8765`. Cloudflare creates
   the DNS record for you.
5. In Thumbwire, open *Settings and help › Options › How Claude reaches this phone*, tap *My own
   Cloudflare address*, paste the install command, type `phone.yourdomain.com` and tap *Save
   fixed address*. Within a minute the link appears, and the tunnel turns *Healthy* in Cloudflare.

### 4. Connect Claude

1. On Thumbwire's *Connect Claude* screen, tap *Copy my link*, then *Open Claude*. The link looks
   like `https://relay.example.com/p/<id>/<secret>/mcp` (or `https://phone.yourdomain.com/<secret>/mcp`).
2. On claude.ai, in the connector settings (*Customize › Connectors*; on older layouts,
   *Settings › Connectors*), choose *Add custom connector*. Name it `Thumbwire`, paste the link
   and add it without sign-in, leaving the OAuth fields empty.
3. Open the Thumbwire connector in the same settings and set its tools to *Always allow*.
   Otherwise Claude asks you to approve every action, and voice mode stops each time. Claude
   decides this, not Thumbwire: a connector can't approve itself. If an update changes
   Thumbwire's tools, Claude asks again; the app then shows a note. **Updating from 1.0 or an
   earlier 1.1 beta changes the tools once** (see [CHANGELOG.md](CHANGELOG.md)), so set *Always
   allow* again after the update.
4. In a chat, turn on *Thumbwire* in the tools menu and ask *"What's on my screen?"*

As soon as Claude connects, Thumbwire's screen changes to *Thumbwire is on*. Later, the link is
under *Settings and help › Your link for Claude*.

### 5. Add the skill (optional)

The skill helps Claude turn loose spoken requests into careful phone actions. Download
`thumbwire-skill.zip` from the release. On claude.ai, go to *Plugins › Add › Upload
plugin* (on the older layout, *Customize › Skills › + › Upload a skill*). Uploading skills needs
*Settings › Capabilities › Create and edit files* switched on. For Claude Code, copy
`skill/thumbwire` to `~/.claude/skills/`.

## Everyday use

- **After a restart**, Thumbwire starts by itself once you unlock the phone.
- **Away from Wi-Fi**, it keeps working on mobile data.
- **To stop everything**, tap *Pause Thumbwire* in the app, or switch Thumbwire off in
  *Accessibility*.
- **Updated from 1.0?** 1.0 paired Wireless debugging and switched on USB debugging. 1.1 doesn't
  use either: it deletes its pairing key, and a note on the home screen suggests switching them off
  (turning off Developer options does both). If your phone still has 1.0's helper app, the
  home screen asks you to turn on Thumbwire's own accessibility service, then to remove the helper;
  the helper keeps things working until you do.
- **What Claude did** is listed under *Settings and help › What Claude did recently*, with a
  note when values were hidden.
- **If something is wrong**, the home screen says what and offers the fix.
  *Settings and help › Copy logs* copies a report you can share; your link's secret is removed.

## Privacy

Every result passes through the phone's masking before Claude sees it.

- **Hidden by default:** one-time codes (in many languages), card numbers, bank account and IBAN
  numbers, and ID numbers (SSN, SIN). Email addresses and phone numbers can be hidden too. Each
  value becomes a placeholder such as `[code·a1]`; the real value stays in the phone's memory for
  10 minutes. Password fields are never read.
- **Screenshots** black out password fields and anything holding a hidden value.
- **"Enter the code from my texts"** works without Claude seeing the code: `fill_masked` types
  it into the field on the phone.
- **Seeing a hidden value** takes your approval: `reveal_masked` shows *Allow once* / *Deny* on
  the phone, and no answer within 60 seconds means no.
- **Per app:** banking, payment, password-manager, authenticator and health apps show Claude
  labels only (buttons and field names, no text, values or screenshots). Any app can be set to
  normal, labels only or blocked in Thumbwire's *Privacy* card, which also shows what was hidden today
  and what Claude saw last.
- On Android 15 and newer, Android itself hides detected one-time codes from Thumbwire's
  notification access; Claude then reads the code from the message's own screen.

Masking catches common formats, not everything: text drawn as an image, or a code in an unusual
format, can still reach Claude. It covers what Claude reads through Thumbwire only. Other
connectors, such as Gmail or Google Drive, read your accounts directly, so a code Claude reads
through them isn't masked.

## Permissions

| Permission | Used for |
|---|---|
| Accessibility service | reading the screen, tapping, typing, gestures, screenshots, global keys |
| Notification access | reading and acting on notifications, what's playing, Do Not Disturb |
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` | the local MCP server, the Cloudflare tunnel, Wi-Fi status |
| `POST_NOTIFICATIONS` | status, alerts and privacy prompts |
| `FOREGROUND_SERVICE`, `WAKE_LOCK`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | staying active, answering and waking the screen while it's off |
| `RECEIVE_BOOT_COMPLETED` | starting after a restart |
| `QUERY_ALL_PACKAGES` | opening apps by name |
| `READ_CONTACTS`, `READ_CALL_LOG`, `READ_SMS`, `READ_CALENDAR` | `phone_data`, asked the first time Claude needs each one |
| Modify system settings, All files access | brightness, timeout and font size; the `files` tool (optional, under *Optional permissions*) |
| `QUERY_ADVANCED_PROTECTION_MODE` | warning you when Android's Advanced Protection blocks accessibility apps |
| `REQUEST_DELETE_PACKAGES` | offering to uninstall 1.0's old helper app (you confirm) |

Claude acts as Thumbwire, an ordinary app with accessibility access. It can't read other apps'
private data, get root, or get past the lock screen without a PIN you give.

## Security

- **The link is the key.** Anyone who has it can control the phone. Keep it private.
  *Settings and help › New link* replaces it; then update the connector in Claude.
- **The tunnel token is secret too.** Whoever has it can attach their own connector to your
  tunnel. If it leaks, issue a new token in Cloudflare and paste it into the app.
- **A relay sees the traffic.** Requests and answers, screen contents included, pass through the
  relay's server in readable form. The Thumbwire relay doesn't record contents, but use only a relay
  run by someone you trust, or run your own (`relay/`). The phone's address there comes from a key
  in the phone's secure keystore, which never leaves the phone.
- Thumbwire's server listens only on `127.0.0.1`. From outside, the phone is reachable only
  through your relay or tunnel, and its secret link.
- **Safety rails.** Claude is told to ask before anything outward or irreversible (sending,
  posting, buying, deleting). Thumbwire itself refuses to turn on airplane mode, turn off Wi-Fi or
  delete files unless you explicitly insist after hearing the consequence.
- Every action is listed in the app. Typed text is logged only as a character count.
- Some banking and payment apps refuse to run while an accessibility service is on.

## Troubleshooting

| Problem | Fix |
|---|---|
| Thumbwire's accessibility switch is greyed out, or Android says "Restricted setting" | *App info › ⋮ › Allow restricted settings*, then switch it on again (Quick start, step 2). |
| The app says Android's Advanced Protection is on | Advanced Protection blocks accessibility apps. Turn it off under *Settings › Security & privacy › Advanced Protection*. |
| Claude says "Couldn't sign in", "Couldn't reach" or "Couldn't connect", and the link ends in `trycloudflare.com` | Cloudflare blocks Claude on these links. Set up a fixed address (step 3). |
| The same, with your own domain | Check that agents are allowed (step 3.2) and that the tunnel is *Healthy*. `https://phone.yourdomain.com/healthz` should show `ok`. |
| Claude says Android doesn't let apps do something (switch Wi-Fi, press Tab) | That's Android's rule for every app. Claude does it on screen through quick settings instead. |
| Claude asks for approval on every action, or voice actions fail right after you approve | Set the Thumbwire connector's tools to *Always allow* (step 4.3). Claude asks again after an update that changes the tools. Approving brings the Claude app to the front; Thumbwire then switches back to the app Claude was working in before acting. |
| Voice mode stops when Claude opens another app | The Claude app ends its voice session when another app fills the screen. Continue by text, or ask by voice for actions that don't need another app on screen. |
| Anything else | Tap *Settings and help › Copy logs* and include the report when you ask for help. |

## Limitations

- Android 11 or newer only.
- Screens that block capture (banking apps, DRM video) show as black in screenshots.
- Android hides its permission prompts from accessibility apps, so you tap *Allow* yourself.
- Unlocking with a PIN presses the keypad's keys through accessibility; it works on Pixel-style
  lock screens but may not on every phone.
- `files` reaches only shared storage (and needs *All files access*).
- Android doesn't let apps switch Wi-Fi, Bluetooth, mobile data or airplane mode, or press some
  keys (Tab, Escape, arrows): Claude does those on screen.
- Reading the call log needs Android 12 or newer.
- Not possible on iPhone: iOS doesn't allow this kind of control.

## Build from source

Requirements: the Android SDK (build-tools 35.0.1 and platform 35), JDK 17 or newer, and `zip`.
For the tunnel you also need Go and Android NDK r28 or newer.

```sh
export ANDROID_HOME=~/Android/Sdk
ANDROID_NDK=$ANDROID_HOME/ndk/<version> app/deps/build-cloudflared.sh   # cloudflared for Android
CLOUDFLARED_DIR=$PWD/cloudflared-android app/build.sh  # the app, as app/build/thumbwire.apk
```

- The app is plain Java, built by `app/build.sh` with aapt2, javac, d8 and apksigner. It doesn't
  use Gradle.
- The relay (`relay/`) is a small Go program: `go test ./...` there, and `app/test/relay-e2e.sh`
  runs the app's relay client against a real relay on one computer. `relay/README.md` explains how
  to run one.
- The masking rules are plain Java with a corpus test you can run on a computer:
  `javac -d /tmp/rt app/src/dev/phonebridge/app/bridge/{MaskVault,Redactor}.java app/test/RedactorTest.java && java -cp /tmp/rt RedactorTest app/test/redaction_corpus.json`
- 1.0's separate helper app (`dev.phonebridge.companion`) is gone from 1.1; its source is in the
  `v1.0.0` tag. 1.1 still talks to it on phones that have it, until its own accessibility service
  is on.
- Internal identifiers keep the project's working name, Phone Bridge: the package name
  `dev.phonebridge.app` and the name in the signing certificate.

**Signing.** Official releases are signed with the maintainer's private key, which isn't in this
repository. To check that an APK is official, run `apksigner verify --print-certs Thumbwire.apk`.
It must show the SHA-256 digest
`2e8bf9eae6ea0c882c5b54328ebbf0a2cd786f06b20a5a3d4c2e86ec672e1d1d`.
Your own builds are signed with a development key created in `~/.thumbwire/dev.keystore`. They can't
update an official install, so uninstall that first. To sign with your own key, set
`KEYSTORE=… KEYSTORE_PASS=…` when you run `app/build.sh`.

**Tested.** 1.0, on a phone running Android 17: setup, the Cloudflare tunnel, the Claude connector
by text and by voice, staying connected on mobile data, and reconnecting by itself after a restart.
1.1 betas on that phone: the update from 1.0 (Thumbwire's own services took over and the old
helper was removed), masking of a code in a notification, and a restart off Wi-Fi with status, the
screen and notifications working. 1.1 on the Android 17 emulator: setup, every tool, restarting,
masking end to end (a code in an SMS stayed hidden from Claude in messages, the screen and a
screenshot, and `fill_masked` typed it into a field), switching back from the Claude app's
approval prompt, the update from a phone 1.0 had paired (key deleted, note shown), and a phone
still running 1.0's helper.

## Licence

MIT, see `LICENSE`. The bundled third-party software (cloudflared) and its licences are listed
in `THIRD_PARTY_NOTICES.txt`, and in the app under *Open-source licences*.
