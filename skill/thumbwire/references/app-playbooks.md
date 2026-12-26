# App playbooks

UIs change between versions and phone brands, so treat these as starting points: always read the
screen and follow what is actually there. Prefer matching visible text ("Send", "Search") over
remembered positions.

## WhatsApp (com.whatsapp; Business: com.whatsapp.w4b)
- Draft to a number: `open_intent url="https://wa.me/<digits>?text=<urlencoded>"` → chat opens
  with the text in the box → verify → tap the Send button (content description "Send").
- To a contact by name: open WhatsApp → tap the search icon ("Search") → type the name → tap the
  matching chat row → `type_text` into "Message" → Send.
- Groups: search the group name the same way.
- Read: chat rows show the last message; open the chat and scroll up for history.
- Voice notes, calls: buttons "Voice message", "Voice call"/"Video call" in the chat header;
  calls are outward actions (confirm).
- Reply from a notification (needs Thumbwire's notification access): `notifications action=reply`.

## Google Messages / Samsung Messages (SMS, RCS)
- Draft: `open_intent url="smsto:<number>" extras={"sms_body": "..."}` → tap Send (often
  "Send SMS"/"Send message"/arrow).
- RCS chats aren't in `phone_data kind=sms`; read them on screen.
- New conversation from the app: "Start chat" / "+" → type name → pick contact.

## Telegram (org.telegram.messenger), Signal (org.thoughtcrime.securesms)
- Open the app → search (magnifier) → chat → type → Send. Telegram usernames: `https://t.me/<user>`.

## Phone / Contacts
- Lookups: `phone_data kind=contacts query=...`, `phone_data kind=calls`.
- Call: confirm the person and number, then `open_intent action="android.intent.action.CALL"
  url="tel:<number>"`. End a call: `press_key key=end_call` (or tap the red button).
- During a call: speaker/mute buttons on screen.

## Gmail (com.google.android.gm)
- Compose: `open_intent url="mailto:<to>?subject=...&body=..."` → verify → tap "Send".
- Search mail: open Gmail → tap "Search in mail" → type → Enter.
- Read: open the email row; long emails need scrolling.

## Chrome / browser
- Open a site: `open_intent url="https://..."`.
- Search: tap the address bar ("Search or type web address") → type → `submit=true`.
- Pages are WebViews: element lists usually work; use screenshots for visual layouts.

## YouTube / YouTube Music / Spotify
- Play by name: `media action=play_search query="..." app="youtube music"|"spotify"`; some apps
  then need a tap on the first result or Play.
- Spotify search UI: Search tab → "What do you want to listen to?" → type → pick result.
- Control: `media play|pause|next|previous`; volume: `device_setting volume_media`.

## Google Maps (com.google.android.apps.maps)
- Navigate: `open_intent url="google.navigation:q=<destination>&mode=d"` (starts guidance).
- Search nearby: `open_intent url="geo:0,0?q=<query>"`, then read results (screenshot helps).
- Share ETA / save place: UI buttons on the place card.

## Camera
- `open_intent action="android.media.action.STILL_IMAGE_CAMERA"` → `press_key key=camera` or
  `volume_down` (most camera apps shoot on volume keys) or tap the shutter (screenshot to find it).
- Photo appears in `files action=recent` (DCIM/Camera) a moment later.

## Clock (alarms/timers)
- Use the SET_ALARM / SET_TIMER intents with SKIP_UI (see intents.md). To delete or change an
  existing alarm, open the Clock app → Alarm tab and use the UI.

## Settings
- Try `device_setting` first. Otherwise open the specific page with an intent and tap.
- Search inside Settings: the magnifier/"Search settings" at the top.
- Samsung/One UI and Xiaomi/HyperOS use different menu names than Pixel; search is the most
  reliable path.

## Play Store (com.android.vending)
- App page: `open_intent url="market://details?id=<pkg>"`; search: `market://search?q=...`.
- "Install"/"Update"/"Uninstall" are outward actions: confirm first, unless *Finish what I ask*
  is on and the user asked for it. Paid apps the same way; Google may ask for the user's password/fingerprint: hand over.

## Banking, payments, password managers
- Many block screenshots (black image) and some refuse to run while Developer options are on.
  Read what you can from the element list; a password or fingerprint is
  the user's to enter. A payment or confirmation they asked for goes by section 3 of the skill.

## Social apps (Instagram, X, Facebook, TikTok, LinkedIn)
- Posting, commenting, liking, following and DMs are outward actions: confirm exact content.
- Feeds are long: scroll a page at a time and summarise; don't open private profiles or DMs the
  task doesn't need.

## The Claude app (com.anthropic.claude)
- If the user started the task by talking to you in the Claude app, reopen it when finished:
  `open_app app="Claude"`. Don't tap inside the Claude app unless asked.
- During a voice call, a small Claude or Claude Duet card can float over other apps. Thumbwire swipes
  it aside by itself before touching the screen, so don't try to close it: that could end the call.
  If a reply says the card wouldn't move and it's in the way, ask the user to swipe it away.
