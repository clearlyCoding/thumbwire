# Thumbwire

Created by [@clearlyCoding](https://github.com/clearlyCoding).

*An independent open-source project. Not made by, affiliated with or endorsed by Anthropic or
Google. Claude is a trademark of Anthropic, PBC. Android is a trademark of Google LLC.*

Thumbwire lets Claude operate your Android phone, by text or by voice in the Claude app. Claude
can read the screen, tap and type, open apps, read and answer notifications, change settings,
control media, look up contacts, messages and the calendar, and carry out multi-step tasks
across apps.

It is one Android app, with no computer, cable or root. It uses Android's accessibility service
and notification access, runs an MCP server on the phone, and reaches Claude through a Cloudflare
Tunnel on your own domain. Before anything leaves the phone, it hides one-time codes, card
numbers and similar values.

Two modes:

- **Standard** (recommended): two switches in Settings. No Developer options, no Wireless
  debugging, and it keeps working after the phone restarts.
- **Power** (optional): pairs Wireless debugging (adb) once. It adds the `shell` tool and the
  settings Android keeps from apps, such as switching Wi-Fi, Bluetooth or mobile data.

```
Claude (app or claude.ai)
  │  HTTPS, through Anthropic's servers
  ▼
Cloudflare, on your domain
  │  Cloudflare Tunnel
  ▼
Thumbwire app: MCP server on 127.0.0.1:8765, masking every result
  ├─ its accessibility service and notification listener (Standard mode)
  └─ adb over TLS ──> the phone's own adbd (Power mode, optional)
```

[What Claude can do](#what-claude-can-do) · [Requirements](#requirements) ·
[Quick start](#quick-start) · [Everyday use](#everyday-use) · [Privacy](#privacy) · [Permissions](#permissions) ·
[Security](#security) · [Troubleshooting](#troubleshooting) · [Limitations](#limitations) ·
[Build from source](#build-from-source)

## What Claude can do

Thumbwire gives Claude 21 tools:

| Area | Tools |
|---|---|
| See | `phone_status`: battery, Wi-Fi, volumes, lock state, foreground app, new notifications. `screen`: the on-screen elements as a numbered list, or a screenshot. |
| Act | `tap` (also long-press and double-tap), `type_text` (replaces a field's text or adds to it; any language, emoji included), `scroll`, `swipe` (multi-finger too), `press_key`, `unlock` (with a PIN you give), `wait` |
| Apps | `open_app` (by name), `list_apps`, `open_intent`: deep links such as message drafts, navigation, alarms, timers, calendar events and any Settings page |
| Notifications | `notifications`: list, new since the last check, history, open, dismiss, snooze, press their buttons, reply inline |
| Settings | `device_setting`: volumes, ringer, Do Not Disturb, brightness, rotation, screen timeout, font size, flashlight; in Power mode also Wi-Fi, Bluetooth, mobile data, airplane mode, location, NFC, dark mode, battery saver and the keyboard |
| Data | `phone_data` (contacts, SMS, call log, calendar; read-only), `files` (shared storage), `clipboard`, `media` (play, pause, skip, search and play) |
| Privacy | `fill_masked`: type a hidden code into a field without Claude seeing it. `reveal_masked`: ask you on the phone before Claude sees one. |
| Anything else | `shell` (Power mode): an adb shell with safety rails |

In Standard mode, Android doesn't let apps switch Wi-Fi, Bluetooth, mobile data, airplane mode,
location, NFC, dark mode or battery saver. Claude does those on screen through quick settings
instead.

## Requirements

- Android 11 or newer.
- A Claude plan that supports custom connectors.
- A free Cloudflare account and a domain on Cloudflare (from about $10 a year). Claude can't use
  Cloudflare's free temporary `trycloudflare.com` links, because Cloudflare blocks Claude's
  requests to them.
- Power mode only: Wi-Fi when you switch Wireless debugging on. Any network works, even one
  without internet.

## Quick start

About 15 minutes, once. Steps 1 and 2 happen on the phone. Step 3 is easiest on a computer.

### 1. Install the app

On the phone, download `Thumbwire.apk` from the
[latest release](https://github.com/clearlyCoding/thumbwire/releases/latest) and open
it. When Android asks, allow your browser or Files app to install unknown apps. If Play Protect
calls the app unrecognised, tap *More details › Install anyway*.

### 2. Turn on Thumbwire's switches

Open Thumbwire, allow notifications and choose *Standard mode*. Each step has a button that opens
the right screen.

1. **Accessibility:** tap *Open Accessibility settings*, open *Thumbwire* (on Samsung, under
   *Installed apps*) and switch it on. Android warns that the app can see and control the screen:
   that's what lets Claude use the phone.
2. **If Android says "Restricted setting"** (Android 13 and newer, for apps installed from a
   file): tap *Open App info*, then *⋮* (top right) › *Allow restricted settings*, confirm, and
   go back to step 1. The *⋮* option appears only after Android has blocked step 1 once.
3. **Notification access:** tap *Open notification access* and switch Thumbwire on.
4. **Run in the background:** tap *Allow*. On Samsung, also add Thumbwire under *Settings ›
   Battery › Background usage limits › Never sleeping apps*.
5. Tap *Start Thumbwire*.

Prefer Power mode? Choose it instead (or add it later under *Options*): it walks you through
Developer options, Wireless debugging and pairing, and turns the switches above on for you.

### 3. Give it a fixed address on Cloudflare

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
5. In Thumbwire, open *Options › Fixed address*. Paste the install command, type
   `phone.yourdomain.com` and tap *Save fixed address*. Within a minute the app shows *Ready for
   Claude*, and the tunnel turns *Healthy* in Cloudflare.

### 4. Connect Claude

1. In Thumbwire, tap *Copy link*. The link looks like `https://phone.yourdomain.com/<secret>/mcp`.
2. On claude.ai, open the connector settings (*Customize › Connectors*; on older layouts,
   *Settings › Connectors*) and choose *Add custom connector*. Name it `Thumbwire`, paste the link
   and add it without sign-in, leaving the OAuth fields empty.
3. In a chat, turn on *Thumbwire* in the tools menu and ask *"What's on my screen?"*
4. For voice mode, open the Thumbwire connector in the same settings and set its tools to *Always
   allow*.
   Otherwise voice stops for a tap on every action.

### 5. Add the skill (optional)

The skill helps Claude turn loose spoken requests into careful phone actions. Download
`thumbwire-skill.zip` from the release. On claude.ai, go to *Plugins › Add › Upload
plugin* (on the older layout, *Customize › Skills › + › Upload a skill*). Uploading skills needs
*Settings › Capabilities › Create and edit files* switched on. For Claude Code, copy
`skill/thumbwire` to `~/.claude/skills/`.

## Everyday use

- **After a restart**, Standard mode starts by itself. In Power mode, Android switches Wireless
  debugging off at restart; with *Start when the phone starts* on (the default), Thumbwire
  switches it back on while the phone is on a Wi-Fi network you marked *Always allow*. Until then,
  everything except Power mode's extras keeps working.
- **Away from Wi-Fi**, both modes keep working on mobile data.
- **To stop everything**, tap *Stop* in the app, or switch Thumbwire off in *Accessibility*.
- **Updated from 1.0?** Your phone was paired, so it starts in Power mode. Thumbwire no longer
  needs Wireless debugging: *Turn off Power mode* (on the dashboard, or under *Options*) and it
  stops looking for it, stops switching it back on, and gives up the permission it used for that.
  To close adb completely, also switch off Wireless debugging, or Developer options altogether.
- **What Claude did** is listed in the app under *What Claude did recently*, with a note when
  values were hidden.
- **If something is wrong**, the app's top card says what and offers the fix.
  *Options › Copy logs* copies a report you can share; your link's secret is removed from it.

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
- On Android 15 and newer, Android itself hides detected one-time codes from Standard mode's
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
| `POST_NOTIFICATIONS` | status, alerts, the pairing-code box and privacy prompts |
| `FOREGROUND_SERVICE`, `WAKE_LOCK`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | staying active, answering and waking the screen while it's off |
| `RECEIVE_BOOT_COMPLETED` | starting after a restart |
| `QUERY_ALL_PACKAGES` | opening apps by name |
| `READ_CONTACTS`, `READ_CALL_LOG`, `READ_SMS`, `READ_CALENDAR` | `phone_data`, asked the first time Claude needs each one |
| Modify system settings, All files access | brightness, timeout and font size; the `files` tool (optional, under *Optional permissions*) |
| `QUERY_ADVANCED_PROTECTION_MODE` | warning you when Android's Advanced Protection blocks accessibility apps |
| `REQUEST_DELETE_PACKAGES` | offering to uninstall 1.0's old helper app (you confirm) |
| `WRITE_SECURE_SETTINGS` | Power mode: switching Wireless debugging back on after a restart (granted over adb) |

In Power mode, Thumbwire makes these changes over adb during setup:

- It allows its own restricted settings and turns on its accessibility service and notification
  access, so the Standard steps aren't needed.
- It turns **USB debugging** on, so adb keeps running when Wi-Fi drops, and opens a local adb
  port (5555) that lasts until the next restart.
- It exempts Thumbwire from battery optimisation and lifts the Android 12+ limit on background
  processes.
- It stops Android from revoking its adb key after 7 days unused (`adb_allowed_connection_time`).

In Standard mode, Claude acts as Thumbwire, an ordinary app with accessibility access. In Power
mode, the `shell` tool runs as Android's `shell` user, like a computer connected over adb.
Neither can read other apps' private data, get root, or get past the lock screen without a PIN
you give.

## Security

- **The link is the key.** Anyone who has it can control the phone. Keep it private.
  *Options › New link* replaces it; then update the connector in Claude.
- **The tunnel token is secret too.** Whoever has it can attach their own connector to your
  tunnel. If it leaks, issue a new token in Cloudflare and paste it into the app.
- Thumbwire's server listens only on `127.0.0.1`. From outside, the phone is reachable only
  through your tunnel and its secret link. In Power mode, adb port 5555 is reachable from the
  local network, but it accepts only keys you approved.
- **Safety rails.** Claude can't make changes that would cut it off from the phone unless you
  explicitly insist. These include turning off Wi-Fi, turning on airplane mode, turning off
  debugging or Developer options, restarting the phone, or stopping Thumbwire. The same applies to
  destructive commands: deleting files recursively, uninstalling or wiping apps, changing the
  lock screen, factory reset, and deleting contacts, messages or accounts.
- Every action is listed in the app. Typed text is logged only as a character count.
- Some banking and payment apps refuse to run while Developer options or an accessibility service
  is on.

## Troubleshooting

| Problem | Fix |
|---|---|
| Thumbwire's accessibility switch is greyed out, or Android says "Restricted setting" | *App info › ⋮ › Allow restricted settings*, then switch it on again (Quick start, step 2). |
| The app says Android's Advanced Protection is on | Advanced Protection blocks accessibility apps. Turn it off under *Settings › Security & privacy › Advanced Protection*, or use Power mode. |
| Claude says "Couldn't sign in", "Couldn't reach" or "Couldn't connect", and the link ends in `trycloudflare.com` | Cloudflare blocks Claude on these links. Set up a fixed address (step 3). |
| The same, with your own domain | Check that agents are allowed (step 3.2) and that the tunnel is *Healthy*. `https://phone.yourdomain.com/healthz` should show `ok`. |
| Claude says a tool "needs Power mode" | Add Power mode under *Options*, or let Claude do it on screen (quick settings) instead. |
| Power mode: the app says Wireless debugging is off | Switch it on with the quick tile or in *Developer options*. Thumbwire reconnects by itself; Standard features keep working meanwhile. |
| Power mode: taps or typing are refused (`INJECT_EVENTS`) | On Xiaomi, Redmi and POCO, turn on *Developer options › USB debugging (Security settings)*. On OPPO, realme and OnePlus, turn on *Developer options › Disable permission monitoring*. |
| Voice mode asks for approval on every action, or actions fail right after you approve | Set the Thumbwire connector's tools to *Always allow* (step 4.4). Approving brings the Claude app to the front; Thumbwire then switches back to the app Claude was working in before acting. |
| Voice mode stops when Claude opens another app | The Claude app ends its voice session when another app fills the screen. Continue by text, or ask by voice for actions that don't need another app on screen. |
| Anything else | Tap *Options › Copy logs* and include the report when you ask for help. |

## Limitations

- Android 11 or newer only.
- Screens that block capture (banking apps, DRM video) show as black in screenshots.
- Android hides its permission prompts from accessibility apps, so you tap *Allow* yourself.
- Unlocking with a PIN in Standard mode presses the keypad's keys through accessibility; it works
  on Pixel-style lock screens but may not on every phone.
- Standard mode reaches only shared storage with `files` (and needs *All files access*).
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
- It speaks the adb protocol itself. Pairing uses TLS 1.3 keying-material export, SPAKE2 and
  AES-GCM. The connection uses TLS 1.3 with a client certificate and shell v2.
- The masking rules are plain Java with a corpus test you can run on a computer:
  `javac -d /tmp/rt app/src/dev/phonebridge/app/bridge/{MaskVault,Redactor}.java app/test/RedactorTest.java && java -cp /tmp/rt RedactorTest app/test/redaction_corpus.json`
- `companion/` is 1.0's separate helper app. 1.1 doesn't need it (its services moved into the
  app); it stays for one release for phones still on 1.0.
- On Android 11, pairing needs Conscrypt. `app/deps/fetch-conscrypt.sh` downloads it from Maven
  Central and checks its SHA-256.
- Internal identifiers keep the project's working name, Phone Bridge: the package names
  `dev.phonebridge.app` and `dev.phonebridge.companion`, and the name in the signing
  certificate.

**Signing.** Official releases are signed with the maintainer's private key, which isn't in this
repository. To check that an APK is official, run `apksigner verify --print-certs Thumbwire.apk`.
It must show the SHA-256 digest
`2e8bf9eae6ea0c882c5b54328ebbf0a2cd786f06b20a5a3d4c2e86ec672e1d1d`.
Your own builds are signed with a development key created in `~/.thumbwire/dev.keystore`. They can't
update an official install, so uninstall that first. To sign with your own key, set
`KEYSTORE=… KEYSTORE_PASS=…` when you run `app/build.sh`.

**Tested.** 1.0, on a phone running Android 17: setup, pairing with adb's key check enforced, the
Cloudflare tunnel, the Claude connector by text and by voice, staying connected on mobile data
after leaving Wi-Fi, and reconnecting by itself after a restart. 1.1 on that phone: the update
from 1.0 (Thumbwire's own services took over and the old helper was switched off and removed),
masking of a code in a notification, and a restart off Wi-Fi: Power mode's link stayed down, yet
status, the screen and notifications kept working. 1.1 on the Android 17 emulator: Standard setup,
every tool in Standard and Power mode, restarting in Standard mode, and masking end to end (a code
in an SMS stayed hidden from Claude in messages, the screen and a screenshot, and `fill_masked`
typed it into a field).

## Licence

MIT, see `LICENSE`. The bundled third-party software (cloudflared and Conscrypt) and its
licences are listed in `THIRD_PARTY_NOTICES.txt`, and in the app under *Open-source licences*.
