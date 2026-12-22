# Changelog

## 1.1.0 (in beta)

**After updating, Claude asks for approval again.** 1.1 changes Thumbwire's tool descriptions, and
Claude asks again for tools that changed, even ones set to *Always allow*. In Claude's connector
settings, open Thumbwire and set its tools to *Always allow* once more; the app shows a reminder.

- **No Wireless debugging, no Developer options.** Thumbwire works through its own accessibility
  service and notification access, survives restarts, and works on mobile data.
- **Simpler setup.** One step per screen with one button each, moving on by itself: turn on
  Thumbwire, notifications, keep it running, connect Claude. The home screen shows one status;
  everything else is under *Settings and help*.
- **Thumbwire relay.** A relay gives each phone a permanent link with no domain or Cloudflare
  account. Copies of Thumbwire built with a relay (`app/assets/relay.json`) connect by themselves.
  Your own Cloudflare address remains as the advanced option.
- **Privacy masking.** One-time codes, card, bank and ID numbers reach Claude as placeholders.
  `fill_masked` types one into a field without Claude seeing it; `reveal_masked` asks you first.
  Banking and similar apps show Claude labels only.
- **Full control, stated in every tool.** Each tool tells Claude what the whole set can do, so it
  never concludes Thumbwire is read-only when only some tools are offered to it.
- **Visible action.** Claude starts with a visible step right away. `open_app` shows the launch
  within half a second; if Android doesn't start the app, Thumbwire opens it from the home screen
  or the app drawer, so you see it happening.
- **Retries.** Slow screens, buttons that appear late and apps slow to open are retried before
  Claude gives up, without repeating anything that was sent.

## 1.0.0

First release.
