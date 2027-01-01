# Thumbwire

## Don't tap. Just say it.

Claude uses your Android phone for you, by text or by voice. You lead. Claude helps.

<img src="docs/directions-clip.gif" width="320" alt="Asked “Take me to Mom's house”, Claude opens Mom's contact, then starts directions in Maps">

*Redrawn from a real run.*

Free, and the app is open source. Android 11 or newer. No root, no computer, no Thumbwire account.

**[Get the app](https://github.com/clearlyCoding/thumbwire/releases/latest)** · **[Watch it go](https://thumbwire.com)**

Created by [@clearlyCoding](https://github.com/clearlyCoding).

*An independent open-source project. Not made by, affiliated with or endorsed by Anthropic,
OpenAI or Google. Claude is a trademark of Anthropic, PBC. ChatGPT is a trademark of OpenAI. Android is a
trademark of Google LLC.*

Thumbwire lets Claude operate your Android phone, by text or by voice in the Claude app. Claude
can read the screen, tap and type, open apps, read and answer notifications, change settings,
control media, look up contacts, messages and the calendar, and carry out multi-step tasks
across apps. It works with ChatGPT too: see [With ChatGPT](#with-chatgpt).

It is one Android app, with no computer, cable or root, and no Developer options: you turn on two
switches in Settings. It uses Android's accessibility service and notification access, runs an
MCP server on the phone, and reaches Claude through the Thumbwire relay, with nothing to set up.
Before anything leaves the phone, it hides one-time codes, card numbers and similar values. Thumbwire never uses adb, USB debugging or Wireless debugging.

```
Claude (app or claude.ai)
  │  HTTPS, through Anthropic's servers
  ▼
the Thumbwire relay (relay.thumbwire.com, source in relay/)
  │  a connection the phone opens itself
  ▼
Thumbwire app: MCP server on 127.0.0.1:8765, masking every result
  └─ its accessibility service and notification listener
```

[What Claude can do](#what-claude-can-do) · [Requirements](#requirements) ·
[Quick start](#quick-start) · [Everyday use](#everyday-use) · [Privacy](#privacy) · [Permissions](#permissions) ·
[Security](#security) · [Troubleshooting](#troubleshooting) · [Limitations](#limitations) ·
[Build from source](#build-from-source)

## What Claude can do

Thumbwire gives Claude 22 tools:

| Area | Tools |
|---|---|
| See | `phone_status`: battery, Wi-Fi, volumes, lock state, foreground app, new notifications. `screen`: the on-screen elements as a numbered list, or a screenshot. |
| Act | `tap` (also long-press and double-tap), `type_text` (replaces a field's text or adds to it; any language, emoji included), `scroll`, `swipe` (multi-finger too), `press_key`, `unlock` (with a PIN you give), `wait` |
| Apps | `open_app` (by name), `list_apps`, `open_intent`: deep links such as message drafts, navigation, alarms, timers, calendar events and any Settings page |
| Notifications | `notifications`: list, new since the last check, history, open, dismiss, snooze, press their buttons, reply inline |
| Settings | `device_setting`: volumes, ringer, Do Not Disturb, brightness, rotation, screen timeout, font size, dark mode, flashlight |
| Calls and timers | `call`: answer or end a ringing call, or open the emergency dialer (you press call). `timer`: set timers and alarms. |
| Data | `phone_data` (contacts, SMS, call log, calendar; read-only), `files` (shared storage), `clipboard`, `media` (play, pause, skip, search and play) |
| Privacy | `fill_masked`: type a hidden code into a field without Claude seeing it. `reveal_masked`: ask you on the phone before Claude sees one. |

Android doesn't let apps switch Wi-Fi, Bluetooth, mobile data, airplane mode, location, NFC
or battery saver, or press keys such as Tab. Claude does those on screen through quick
settings instead.

When the phone is slow (an app still opening, a screen still loading), Thumbwire waits and looks
again before reporting a problem, and Claude tries again instead of asking you to repeat yourself.
It checks the screen first, so nothing is sent twice.

## Requirements

- Android 11 or newer.
- A Claude plan that supports custom connectors, or a ChatGPT plan that allows custom MCP servers
  (see [With ChatGPT](#with-chatgpt)).
- An internet connection. Thumbwire reaches Claude through the Thumbwire relay, with no account,
  domain or setup.

## Quick start

About 5 minutes, all on the phone.

### 1. Install the app

On the phone, download `Thumbwire.apk` from the
[latest release](https://github.com/clearlyCoding/thumbwire/releases/latest) and open
it. When Android asks, allow your browser or Files app to install unknown apps. If Play Protect
calls the app unrecognised, tap *More details › Install anyway*.

### 2. Follow the steps in the app

Open Thumbwire. The first screen shows the one switch to turn on; tap *Open the switch*. Each button
opens the right place, and Thumbwire comes back by itself when a step is done. There are three
steps, and every approval is your own tap:

1. **Turn on Thumbwire:** tap *Thumbwire* (on Samsung, *Installed apps* first), switch it on and tap
   *Allow*. Android warns that the app can see and control the screen: that's what lets Claude use the
   phone. If your phone says no (the switch is grey, or "App was denied access" or "Restricted
   setting"; Android 13 and newer, for apps installed from a file), come back to Thumbwire and tap
   *Unlock it*. On the App info page, tap *⋮* (top right) › *Allow restricted settings*, confirm, and
   come back: the switch opens again. That line only shows after your phone has said no once.
2. **Keep it running:** Android's question opens by itself; tap *Allow*. Can be skipped. On Samsung,
   also add Thumbwire under *Settings › Battery › Background usage limits › Never sleeping apps*.
3. **Connect Claude or ChatGPT:** pick the one you use, then see step 4 below. While you're on
   Claude's page, a small floating label points at the next thing to tap. It only points: it can't be
   tapped, and it presses nothing.

Reading and answering notifications is offered at the end, once Claude has done something on your phone.

### 3. Its address

There's nothing to do here: Thumbwire connects through the Thumbwire relay at
`relay.thumbwire.com`, and the app's *Connect Claude* step shows your link within seconds. The link
stays the same through restarts, network changes and updates (updating from 1.1 to 2 changes it
once). The relay's operator can see what
passes through it (see [Security](#security)); to run your own relay, see [`relay/`](relay/README.md).

### 4. Connect Claude

1. On Thumbwire's *Connect Claude* screen, tap *Add to Claude*. Your browser opens Claude's form
   with the name and your phone's address already filled in. The address holds nothing secret.
2. Tap *Continue*. If it asks about *Authentication*, choose *Sign in now*. Tap *Add*, and *Connect*
   if you see it. Then tap *Open Thumbwire* and *Allow*. Claude gets a key of its own, straight from
   your phone; *New link* in Thumbwire ends it. Do this in the browser on your phone: the answer
   only works in the browser that asked, within 15 minutes of tapping *Add to Claude*.
   Didn't work? Tap *Didn't work? Try another way*. That form has your secret link filled in; choose
   *No sign in* there. The link is then also in your browser's history, which your browser may save
   to your account. Keep it private: anyone with it can use your phone.
   If that form is empty, tap *Form empty? Add it by hand*: copy the link, and on
   claude.ai's [connectors page](https://claude.ai/customize/connectors) tap *Add*, *Custom*, *Web*
   (older layouts: *Add custom connector*), type `Thumbwire` as the name and paste the link.
3. Open [your connectors](https://claude.ai/customize/connectors/yours), tap *Thumbwire*, and
   choose *Always allow* (not *Always ask*) for its tools, for each group if they're grouped.
   Otherwise Claude asks you to approve every action, and voice mode stops each time. Claude
   decides this, not Thumbwire: a connector can't approve itself. If an update changes
   Thumbwire's tools, Claude asks again: set *Always allow* once more.
4. In a chat, turn on *Thumbwire* in the tools menu and ask *"What's on my screen?"*

As soon as Claude connects, Thumbwire asks you to set *Always allow* (step 3 above) and waits
until you tap *I've set Always allow*. Then it gives you one thing to say, *"Open Maps"*, and shows
*It works* when Claude has done it. Later, the
link is under *Settings and help › Your link for Claude*.

### With ChatGPT

The same link works for Claude and ChatGPT, even at the same time. Pick *ChatGPT* on
Thumbwire's connect step, or later under *Settings and help*, and its steps change to these:

1. Tap *Copy link and open ChatGPT*. It has to be the website: ChatGPT's app
   can't add a custom server. If *Plugins* doesn't show, turn on *Desktop site* in the browser's
   menu or use a computer.
2. On *Plugins*, tap the plus, then *Add custom MCP server*. Type `Thumbwire` as the name, paste
   the link and choose *No authentication*.
3. ChatGPT warns about servers it hasn't checked. Read it, tick the box if you agree, create it and
   install it.
4. In a new chat, type `@` and pick *Thumbwire*.

What's different from Claude:

- **Plans.** OpenAI documents custom servers for Business, Enterprise and Edu. Other plans may not
  offer them.
- **Approvals.** ChatGPT asks before anything that changes something, and you approve by tapping,
  also in voice. Reading the screen or your notifications is marked as only looking, so it
  shouldn't ask. After an approval brings the ChatGPT app to the front, Thumbwire goes back to the
  app it was working in.
- **Four more tool names.** For ChatGPT, `read_notifications`, `read_files`, `read_clipboard` and
  `now_playing` are split off `notifications`, `files`, `clipboard` and `media`. They can only look:
  Thumbwire refuses anything else under those names. Claude's list stays as it was, so Claude
  doesn't ask for its approvals again.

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
- **"Hey Thumbwire"** goes straight into Claude's voice, or ChatGPT's if you use that, when you say it.
  Turn it on under *Settings and help › Options* (the switch shows once the phone has downloaded the voice model, about 1.7 MB). The phone
  listens by itself: nothing is recorded, and no sound leaves the phone. It uses some battery, and after
  a restart it needs one tap on Thumbwire's notification. It's in the official app only: its code isn't
  in this repository.
- **While the phone is locked** with a PIN, pattern or password, Claude can only do harmless things:
  media and volume, battery and time, timers and alarms, answering or ending a ringing call, opening
  the emergency dialer, and saying which apps have notifications without what they say. Everything
  else waits until the phone is unlocked.
- **Updated from 1.1?** Your link changes once, because Thumbwire 2 makes a new key that the relay can
  check. Thumbwire opens on *Connect Claude* with *Your link changed*: tap *Copy my link*, then in
  Claude remove the old Thumbwire connector and add it again with that link (Quick start, step 4). Set Thumbwire's tools to *Always allow* again.
- **Updated from 1.0?** 1.0 paired Wireless debugging and switched on USB debugging. 1.1 doesn't
  use either and deletes its pairing key, so you can turn off Developer options. If 1.0's helper
  app is still installed, it keeps working until you turn on Thumbwire in *Accessibility*; then you
  can uninstall it. If 1.0 reached Claude through your own Cloudflare address, the update moves the
  phone to the relay and shows *Connect Claude* with the new link: paste it into the connector.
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
- **Screenshots** black out password fields and anything holding a hidden value, wherever Thumbwire can read the page. A page that hides its content from Thumbwire (some Android 14+ pages do) can't be masked, and the reply says so.
- **The line at the top** that says what Claude is doing is for you: it isn't in Claude's
  screenshots or in what Claude reads from the screen, and it never holds codes or long numbers.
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
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` | the local MCP server, the connection to the relay, Wi-Fi status |
| `POST_NOTIFICATIONS` | status, alerts and privacy prompts |
| `FOREGROUND_SERVICE`, `WAKE_LOCK`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | staying active, answering and waking the screen while it's off |
| `RECEIVE_BOOT_COMPLETED` | starting after a restart |
| `QUERY_ALL_PACKAGES` | opening apps by name |
| `RECORD_AUDIO`, `FOREGROUND_SERVICE_MICROPHONE`, `VIBRATE` | "Hey Thumbwire" only, and only after you turn it on (official app only; not in this repository's manifest) |
| Display over other apps (`SYSTEM_ALERT_WINDOW`) | opening apps from the background when the accessibility service is off |
| `ANSWER_PHONE_CALLS` | answering or ending a ringing call; without it, Thumbwire presses the call notification's buttons |
| `READ_CONTACTS`, `READ_CALL_LOG`, `READ_SMS`, `READ_CALENDAR` | `phone_data`, asked the first time Claude needs each one |
| Modify system settings, All files access | brightness, timeout and font size; the `files` tool (optional, under *Optional permissions*) |
| `QUERY_ADVANCED_PROTECTION_MODE` | warning you when Android's Advanced Protection blocks accessibility apps |
| `REQUEST_DELETE_PACKAGES` | offering to uninstall 1.0's old helper app (you confirm) |

Claude acts as Thumbwire, an ordinary app with accessibility access. It can't read other apps'
private data, get root, or get past the lock screen without a PIN you give.

## Security

- **The link is the key.** Anyone who has it can control the phone. Keep it private.
  *Settings and help › New link* replaces it; then update the connector in Claude.
- **A relay sees the traffic.** Requests and answers, screen contents included, pass through the
  relay's server in readable form. The Thumbwire relay doesn't record contents, but use only a relay
  run by someone you trust, or run your own (`relay/`). The phone's address there comes from a key
  in the phone's secure keystore, which never leaves the phone.
- Thumbwire's server listens only on `127.0.0.1`. From outside, the phone is reachable only
  through the relay, and its secret link.
- **Safety rails.** Claude is told to ask before anything outward or irreversible (sending,
  posting, buying, deleting). *Finish what I ask* in *Options*, off until you turn it on, drops
  that second question for things you asked for. Claude may still ask by its own rules. Thumbwire itself refuses to turn on airplane mode, turn off Wi-Fi or
  delete files unless you explicitly insist after hearing the consequence.
- Every action is listed in the app. Typed text is logged only as a character count.
- Some banking and payment apps refuse to run while an accessibility service is on.

## Troubleshooting

| Problem | Fix |
|---|---|
| Thumbwire's accessibility switch is greyed out, or Android says "App was denied access" or "Restricted setting" | Follow the three steps on Thumbwire's card, in order: tap the grey switch once and close the warning, then *Open app info › ⋮ › Allow restricted settings*, then *Turn Thumbwire on* (Quick start, step 1). Android hides *⋮ › Allow restricted settings* until you've seen the warning. |
| The app says Android's Advanced Protection is on | Advanced Protection blocks accessibility apps. Turn it off under *Settings › Security & privacy › Advanced Protection*. |
| Claude says the phone isn't connected to the relay | Open Thumbwire: the home screen says what's wrong (paused, switched off, or offline). It reconnects by itself once the phone is online. |
| Claude says Android doesn't let apps do something (switch Wi-Fi, press Tab) | That's Android's rule for every app. Claude does it on screen through quick settings instead. |
| Claude asks for approval on every action, or voice actions fail right after you approve | Set the Thumbwire connector's tools to *Always allow* (step 4.3). Claude asks again after an update that changes the tools. Approving brings the Claude app to the front; Thumbwire then switches back to the app Claude was working in before acting. |
| Voice mode stops when Claude opens another app | The Claude app can end its voice session when another app fills the screen. The line at the top of the phone then says so. Open Claude to go on, continue by text, or ask by voice for actions that don't need another app on screen. |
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

New to this? [How to make this yourself](HOW-TO-MAKE-THIS-YOURSELF.md) goes step by step, from the code
to your own app and your own relay, connected to Claude.

Requirements: the Android SDK (build-tools 35.0.1 and platform 35), JDK 17 or newer, and `zip`.

```sh
export ANDROID_HOME=~/Android/Sdk
app/build.sh  # the app, as app/build/thumbwire.apk
```

- One part of the official app isn't here: "Hey Thumbwire". The app you build does everything else.
- The app is plain Java, built by `app/build.sh` with aapt2, javac, d8 and apksigner. It doesn't
  use Gradle.
- The relay (`relay/`) is a small Go program: `go test ./...` there, and `app/test/relay-e2e.sh`
  runs the app's relay client against a real relay on one computer. `relay/README.md` explains how
  to run one. The public relay runs this code plus private additions, such as the phone key check and
  the "Hey Thumbwire" download. A build uses the relay named in `app/assets/relay.json`.
- `app/test/RelayKeyTest.java` checks the app's side of Thumbwire 2's phone key check against a
  scripted stand-in for the hosted relay. `app/test/check-all.sh` runs every automated check and
  the APK build in one go.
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

## Licence

MIT, see `LICENSE`. The bundled third-party software (the Inter typeface) and its licence are
listed in `THIRD_PARTY_NOTICES.txt`, and in the app under *Open-source licences*.
