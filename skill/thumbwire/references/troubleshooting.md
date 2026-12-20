# Troubleshooting

Tell the user the one thing to do, in plain words. They are often not technical.

## The phone is not reachable
- **"Thumbwire's accessibility service is off"**: Settings > Accessibility > Thumbwire ON (Samsung:
  Accessibility > Installed apps > Thumbwire). Greyed out or "Restricted setting": Settings > Apps >
  Thumbwire > ⋮ > Allow restricted settings, then switch it on again.
- **The bridge isn't running** (the connector itself errors or times out): open the Thumbwire
  app; its top card says what is wrong. Tap Start if it is stopped.
- **Claude says "Couldn't sign in" / "Couldn't reach" and the link ends in trycloudflare.com**:
  Cloudflare blocks Claude's requests to temporary trycloudflare links (403 for the `Claude-User`
  user agent). The phone's log shows the first request answered and nothing after. Fix: set up a
  fixed address (app > Options > Fixed address: a Cloudflare tunnel on the user's own domain,
  with Security > Settings > Block AI bots set to "Do not block").
- **The connector link changed** (the quick tunnel restarted, e.g. after a reboot): in the app tap
  "Copy link", then replace the link in Claude's settings. A fixed address avoids this.
- **Thumbwire got killed**: battery optimisation. Thumbwire > Optional permissions > "Run in the
  background" > Allow (or Settings > Apps > Thumbwire > Battery > Unrestricted). On Samsung also
  Settings > Battery > Background usage limits > Never sleeping apps > add Thumbwire; on Xiaomi
  enable Autostart.
- **Advanced Protection** (Android 16+): it blocks accessibility apps like Thumbwire. The user turns
  it off (Settings > Security & privacy > Advanced Protection) or uses Power mode.

## Power mode
- **"Power mode's adb link is down"**: Wireless debugging is off. Android turns it off after every
  reboot, when Wi-Fi disconnects or switches access point. Fix: Developer options > Wireless
  debugging ON (or its quick-settings tile); Thumbwire reconnects within seconds and switches it
  back on after a reboot on Wi-Fi networks marked "Always allow". Everything except the shell
  tool and the radio switches keeps working meanwhile.
- **"waiting for authorization"**: an "Allow USB debugging?" dialog is on the phone. Tick
  "Always allow from this computer" and tap Allow.
- **Not paired** (or pairing removed under Wireless debugging > Paired devices): open the Thumbwire
  app and tap "Pair again".

## Taps or typing don't work
- **"INJECT_EVENTS" / SecurityException when tapping** (Power mode only):
  - Xiaomi / Redmi / POCO (MIUI, HyperOS): Developer options > "USB debugging (Security
    settings)" ON (needs a Mi account; may require a SIM).
  - OPPO / realme / OnePlus (ColorOS, OxygenOS): Developer options > "Disable permission
    monitoring" ON.
- **Typing errors with emoji/accents** (Power mode without the accessibility service): switch
  Thumbwire on in Accessibility, or in Power mode use Options > "Turn Thumbwire's switches back on".
- **Text went into the wrong place**: tap the field first (`type_text element=<id>`).

## Can't see the screen
- **Empty element list / "could not get idle state"**: the app animates continuously (video,
  game, live map). Use `screen mode=screenshot`.
- **Black screenshot**: the app forbids screen capture (FLAG_SECURE: banking, password fields,
  DRM video). Only the user can see it.
- **Screen is off**: `press_key key=wake`. Locked with PIN: ask the user to unlock.

## Notifications
- Acting on a notification (reply/press/dismiss) needs Thumbwire's notification access; otherwise
  open the shade (`notifications action=open_shade`) and tap.
- Codes show as placeholders (`[code·a1]`); on Android 15+ Android may hide them completely
  ("Sensitive notification content hidden"). Open the message in its app, then use `fill_masked`.
- "history" covers only the time Thumbwire has been running.

## Data
- Contacts, call log, SMS and calendar need the user's OK the first time (Android asks on the phone;
  you can't see or tap that prompt). Call log on Android 11 isn't readable; use the Phone app.
- RCS / WhatsApp / Telegram messages aren't in the SMS database: use notifications or the app.

## Apps behave differently
- Some banking, payment and game apps refuse to open while Developer options or an accessibility
  service is enabled. The user can turn Developer options off temporarily (that also disconnects
  Thumbwire until turned back on).

## Check everything
The Thumbwire app's top card shows the state of each part (accessibility, notification access,
tunnel, and in Power mode Wireless debugging) with a button for the fix, and lists recent actions
under "What Claude did recently".
