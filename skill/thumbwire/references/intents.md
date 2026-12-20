# Deep links and intents (for `open_intent`)

`open_intent url=...` = VIEW that URI. Extras are a JSON object; numbers become int extras,
true/false boolean extras, lists array extras. URL-encode text inside URLs (space → %20,
newline → %0A, "&" → %26, "?" → %3F, "#" → %23, "+" → %2B).

Opening a screen never sends or buys anything by itself; a final tap still does.

## Communication
| Goal | open_intent |
|---|---|
| Open dialer with number | `url="tel:+15551234567"` |
| Call now (after confirming) | `action="android.intent.action.CALL" url="tel:+15551234567"` |
| SMS draft | `url="smsto:+15551234567" extras={"sms_body": "Running late"}` |
| SMS to several | `url="smsto:+1555111;+1555222"` |
| Email draft | `url="mailto:sam@example.com?subject=Hi&body=See%20you%20at%208"` |
| WhatsApp chat with draft | `url="https://wa.me/15551234567?text=Running%20late"` (digits only, country code, no +) |
| WhatsApp share text (pick chat) | `action="android.intent.action.SEND" mime_type="text/plain" package="com.whatsapp" extras={"android.intent.extra.TEXT": "..."}` |
| Telegram user/channel | `url="https://t.me/<username>"` |
| Signal number | open Signal and search: no reliable public deep link |
| Share text with any app | `action="android.intent.action.SEND" mime_type="text/plain" extras={"android.intent.extra.TEXT": "..."}` (opens the share sheet) |

## Maps and travel
| Goal | open_intent |
|---|---|
| Search places | `url="geo:0,0?q=coffee%20near%20me"` |
| Show an address | `url="geo:0,0?q=10%20Downing%20St%2C%20London"` |
| Start navigation (Google Maps) | `url="google.navigation:q=Heathrow%20Terminal%205&mode=d"` (d drive, w walk, b bike, l two-wheeler) |
| Directions page | `url="https://www.google.com/maps/dir/?api=1&destination=Paris&travelmode=transit"` |
| Uber / Bolt / others | `open_app` and use the UI |

## Media
| Goal | open_intent / tool |
|---|---|
| Play something by name | `media action=play_search query="Discover Weekly" app="spotify"` |
| YouTube search | `url="https://www.youtube.com/results?search_query=lofi%20beats"` |
| YouTube video | `url="https://www.youtube.com/watch?v=VIDEOID"` |
| Spotify search | `url="spotify:search:taylor%20swift"` |
| Camera (photo) | `action="android.media.action.STILL_IMAGE_CAMERA"` then shutter: `press_key key=camera`, volume key, or tap the shutter |
| Camera (video) | `action="android.media.action.VIDEO_CAMERA"` |

## Time
| Goal | open_intent |
|---|---|
| Alarm 07:30 | `action="android.intent.action.SET_ALARM" extras={"android.intent.extra.alarm.HOUR": 7, "android.intent.extra.alarm.MINUTES": 30, "android.intent.extra.alarm.MESSAGE": "Gym", "android.intent.extra.alarm.SKIP_UI": true}` |
| Repeating alarm (Mon-Fri) | add `"android.intent.extra.alarm.DAYS": [2,3,4,5,6]` (1 = Sunday) |
| Timer 10 min | `action="android.intent.action.SET_TIMER" extras={"android.intent.extra.alarm.LENGTH": 600, "android.intent.extra.alarm.MESSAGE": "Pasta", "android.intent.extra.alarm.SKIP_UI": true}` |
| Show alarms | `action="android.intent.action.SHOW_ALARMS"` |
| Calendar event draft | `action="android.intent.action.INSERT" data="content://com.android.calendar/events" extras={"title": "Dentist", "beginTime": 1767261600000, "endTime": 1767265200000, "eventLocation": "High St", "description": "..."}` (times = epoch ms, compute from the phone's clock and timezone) |

## People and accounts
| Goal | open_intent |
|---|---|
| New contact draft | `action="android.intent.action.INSERT" mime_type="vnd.android.cursor.dir/contact" extras={"name": "Sam Lee", "phone": "+15551234567", "email": "sam@example.com"}` |
| Open a contact | find it with `phone_data`, then open Contacts and search |

## Web and apps
| Goal | open_intent |
|---|---|
| Open a web page | `url="https://example.com"` |
| Web search | `action="android.intent.action.WEB_SEARCH" extras={"query": "weather tomorrow"}` |
| Play Store app page | `url="market://details?id=com.spotify.music"` |
| Play Store search | `url="market://search?q=pdf%20scanner"` |
| App's settings/info page | `action="android.settings.APPLICATION_DETAILS_SETTINGS" url="package:com.whatsapp"` |
| App's notification settings | `action="android.settings.APP_NOTIFICATION_SETTINGS" extras={"android.provider.extra.APP_PACKAGE": "com.whatsapp"}` |

## Settings pages (`action=` ...)
`android.settings.SETTINGS` (main) · `WIFI_SETTINGS` · `BLUETOOTH_SETTINGS` ·
`DISPLAY_SETTINGS` · `SOUND_SETTINGS` · `ZEN_MODE_SETTINGS` (Do Not Disturb) ·
`LOCATION_SOURCE_SETTINGS` · `AIRPLANE_MODE_SETTINGS` · `NFC_SETTINGS` ·
`DATA_ROAMING_SETTINGS` · `NETWORK_OPERATOR_SETTINGS` · `WIRELESS_SETTINGS` ·
`BATTERY_SAVER_SETTINGS` · `INTERNAL_STORAGE_SETTINGS` · `DATE_SETTINGS` · `LOCALE_SETTINGS` ·
`INPUT_METHOD_SETTINGS` · `ACCESSIBILITY_SETTINGS` · `SECURITY_SETTINGS` ·
`PRIVACY_SETTINGS` · `MANAGE_APPLICATIONS_SETTINGS` · `APPLICATION_DEVELOPMENT_SETTINGS` ·
`DEVICE_INFO_SETTINGS` · `NOTIFICATION_ASSISTANT_SETTINGS` · `CAST_SETTINGS` ·
`android.intent.action.POWER_USAGE_SUMMARY` (battery usage).
Quick panels (Android 10+): `android.settings.panel.action.INTERNET_CONNECTIVITY`,
`android.settings.panel.action.VOLUME`, `android.settings.panel.action.WIFI`,
`android.settings.panel.action.NFC`.
All names above are prefixed `android.settings.` unless shown in full. Hotspot has no public
intent: open `WIRELESS_SETTINGS` and tap through.

## If an intent fails
"unable to resolve Intent" = no app handles it (app not installed, or the deep link format is
wrong). Fall back to `open_app` + UI, or ask the user which app they use.
