# Troubleshooting

Tell the user the one thing to do, in plain words. They are often not technical.

## The phone is not reachable
The error includes a hint. Common causes:
- **Wireless debugging is off.** Android turns it off after every reboot, when Wi-Fi disconnects
  or switches access point, and sometimes when the phone moves between networks. Fix: Settings >
  System > Developer options > Wireless debugging ON (or the "Wireless debugging" quick-settings
  tile). Thumbwire reconnects within seconds.
  - Thumbwire opens a stable port after connecting, so Wi-Fi changes don't break the
    connection until the next reboot. After a reboot the app switches Wireless debugging back
    on by itself on Wi-Fi networks the user marked "Always allow".
- **"waiting for authorization"**: an "Allow USB debugging?" dialog is on the phone. Tick
  "Always allow from this computer" and tap Allow.
- **Not paired** (or pairing removed under Wireless debugging > Paired devices): open the Thumbwire
  app and tap "Pair again".
- **The bridge isn't running** (the connector itself errors or times out): open the Thumbwire
  app; its top card says what is wrong. Tap Start if it is stopped.
- **Claude says "Couldn't sign in" / "Couldn't reach" and the link ends in trycloudflare.com**:
  Cloudflare blocks Claude's requests to temporary trycloudflare links (403 for the `Claude-User`
  user agent). The phone's log shows the first request answered and nothing after. Fix: set up a
  fixed address (app > Options > Fixed address: a Cloudflare tunnel on the user's own domain,
  with Security > Settings > Block AI bots set to "Do not block").
- **The connector link changed** (the quick tunnel restarted, e.g. after a reboot): in the app tap
  "Copy link", then replace the link in Claude's settings (Settings > Connectors). A fixed
  address avoids this (app > Options > Fixed address, needs a Cloudflare account and domain).
- **Thumbwire got killed**: battery optimisation. Settings > Apps > Thumbwire > Battery >
  Unrestricted (the app also applies this itself once connected). On Xiaomi also enable
  Autostart; on Samsung remove it from "Sleeping apps".

## Taps or typing don't work
- **"INJECT_EVENTS" / SecurityException when tapping**:
  - Xiaomi / Redmi / POCO (MIUI, HyperOS): Developer options > "USB debugging (Security
    settings)" ON (needs a Mi account; may require a SIM).
  - OPPO / realme / OnePlus (ColorOS, OxygenOS): Developer options > "Disable permission
    monitoring" ON.
- **Typing errors with emoji/accents**: the helper (companion) app isn't active. In the Thumbwire
  app: Options > "Repair helper app".
- **Text went into the wrong place**: tap the field first (`type_text element=<id>`).

## Can't see the screen
- **Empty element list / "could not get idle state"**: the app animates continuously (video,
  game, live map). Use `screen mode=screenshot`. The companion app avoids most of these.
- **Black screenshot**: the app forbids screen capture (FLAG_SECURE: banking, password fields,
  DRM video). Only the user can see it.
- **Screen is off**: `press_key key=wake`. Locked with PIN: ask the user to unlock.

## Notifications
- Acting on a notification (reply/press/dismiss) needs the companion app with notification access;
  otherwise open the shade (`notifications action=open_shade`) and tap.
- "history" covers only the time Thumbwire has been running.

## Data
- Call log on Android 11 isn't readable over adb (Android 12+ is). Use the Phone app's history.
- RCS / WhatsApp / Telegram messages aren't in the SMS database: use notifications or the app.

## Apps behave differently
- Some banking, payment and game apps refuse to open while Developer options or an accessibility
  service is enabled. The user can turn Developer options off temporarily (that also disconnects
  Thumbwire until turned back on).

## Check everything
The Thumbwire app's top card shows the state of each link (Wireless debugging, pairing,
connection, tunnel) with a button for the fix, and lists recent actions under "What Claude did
recently".
