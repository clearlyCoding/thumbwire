# Troubleshooting

Tell the user the one thing to do, in plain words. They are often not technical.

## The phone is not reachable
- **"Thumbwire is switched off"** (accessibility is off): Settings > Accessibility > Thumbwire ON (Samsung:
  Accessibility > Installed apps > Thumbwire). Greyed out or "Restricted setting": Settings > Apps >
  Thumbwire > ⋮ > Allow restricted settings, then switch it on again.
- **The bridge isn't running** (the connector itself errors or times out): open the Thumbwire
  app; its home screen says what is wrong. Tap "Turn Thumbwire on" if it is paused.
- **Claude says "Couldn't sign in" / "Couldn't reach" and the link ends in trycloudflare.com**:
  Cloudflare blocks Claude's requests to temporary trycloudflare links (403 for the `Claude-User`
  user agent). The phone's log shows the first request answered and nothing after. Fix: use a
  Thumbwire relay (app > Settings and help > Options > How Claude reaches this phone > Thumbwire relay) or a fixed
  address (same place > My own Cloudflare address: a Cloudflare tunnel on the user's own domain,
  with Security > Settings > Block AI bots set to "Do not block").
- **"The phone isn't connected to the relay right now"** (from a relay link): Thumbwire on the phone
  is paused, the phone is offline, or the relay is down. Open Thumbwire: its home screen says which.
  Relay links don't change unless the user taps New link or switches relay.
- **The connector link changed** (the quick tunnel restarted, e.g. after a reboot): in the app,
  Settings and help > "Copy link", then replace the link in Claude's settings. A relay or a fixed
  address avoids this.
- **Thumbwire got killed**: battery optimisation. Thumbwire > Settings and help > Optional permissions > "Run in the
  background" > Allow (or Settings > Apps > Thumbwire > Battery > Unrestricted). On Samsung also
  Settings > Battery > Background usage limits > Never sleeping apps > add Thumbwire; on Xiaomi
  enable Autostart.
- **Advanced Protection** (Android 16+): it blocks accessibility apps like Thumbwire. The user turns
  it off (Settings > Security & privacy > Advanced Protection) to use Thumbwire.
- **Updated from 1.0 and the old helper app is still installed**: Thumbwire keeps working through
  it, but its home screen asks the user to turn on Thumbwire's own accessibility service and then
  remove the helper. Thumbwire never uses Wireless debugging or USB debugging; the user can turn
  Developer options off.

## Slow or flaky steps
- **An app didn't open, a tap changed nothing, "nothing on screen matches"**: usually the phone is
  slow. Thumbwire already waits and looks again for a couple of seconds. Tell the user briefly
  that you're trying again, `wait seconds=2`, read the screen, and retry, up to 3 times. Check the
  screen before repeating anything outward (send, post, pay): never do it twice.
- **"interrupted … may or may not have landed"**: Android cut the tap short because the screen
  changed. Read the screen to see whether it worked before trying again.

## Taps or typing don't work
- **"Android doesn't let apps press the … key"** (Tab, Escape, arrows): tap the on-screen
  control instead.
- **Text went into the wrong place**: tap the field first (`type_text element=<id>`).

## Can't see the screen
- **Empty element list**: the app may still be loading (wait and read again), or it draws its
  own content (video, game, live map). Use `screen mode=screenshot`.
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
- Some banking, payment and game apps refuse to open while an accessibility service is enabled,
  and some also check Developer options. Thumbwire doesn't need Developer options, so they can
  stay off. For the accessibility check, the user can switch Thumbwire off while using that app.

## Check everything
The Thumbwire app's home screen says whether Claude can use the phone ("Thumbwire is on") or
what is wrong, with a button for the fix. Settings and help lists the optional permissions and
recent actions ("What Claude did recently").
