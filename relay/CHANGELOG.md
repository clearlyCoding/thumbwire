# Thumbwire relay

The relay at `relay.thumbwire.com` is how Claude reaches a Thumbwire phone without the phone's
owner buying a domain or setting up Cloudflare. Thumbwire 1.1 will use it as the default way in.

## Changelog

### Thumbwire 2 (not released yet)

- **A relay you run yourself gives the full app every tool.** Thumbwire 2 follows the plan the relay
  tells it. This relay has no accounts or Plus check, so it tells every phone "plus". Thumbwire 1
  ignores it.

### December 22, 2026: public relay (Thumbwire 1.1 betas)

- **First public relay, at relay.thumbwire.com.** Thumbwire 1.1 will use it by default, so setup
  will be: install the app, turn on two switches, copy the link, paste it into Claude. (It goes live
  once the server is set up and thumbwire.com points to it.)
- **thumbwire.com** has a one-page site that explains Thumbwire and links to the code on GitHub.
- **Runs behind a hardened web server.** HTTPS for thumbwire.com and relay.thumbwire.com is handled
  by Caddy with automatically renewed certificates. The relay itself only listens on the server's
  own loopback address and can't be reached from the internet directly.
- **New relay option `-proxy-listen`.** Lets the relay sit behind a reverse proxy on the same server
  while keeping its per-client limits accurate. Covered by a new test.

### December 22, 2026: relay 0.1.0

- First version: phones connect out to the relay and get a permanent address; only Claude's
  requests to Thumbwire pass through; per-address blocking.

## What the relay is

A small open-source server that passes Claude's requests to your phone and your phone's answers
back to Claude. It has no accounts, no database and no copy of your data.

```
Claude (app, claude.ai, Claude Code)
   |  HTTPS
   v
relay.thumbwire.com  ----  passes requests for one phone address to that phone only
   ^
   |  HTTPS (WebSocket), opened by the phone
Thumbwire app on your phone: runs the tools, masks codes and card numbers first
```

The phone always connects *out* to the relay. Nothing on the internet can connect *in* to the phone,
and the phone needs no open ports, no router changes and no domain.

## How it works with the rest of Thumbwire

1. When Thumbwire starts, it opens one encrypted connection to the relay and keeps it open. It
   reconnects by itself after a network change or a relay restart.
2. The relay asks the phone to prove who it is. The phone signs a one-time challenge with its own
   private key, which is created and kept in the phone's secure keystore and never leaves it.
3. The relay gives the phone its permanent address, derived from that key. The app shows the
   finished link, ready to copy.
4. When Claude calls a tool, the request goes to the relay, the relay hands it to the right phone,
   the app checks the link's secret, runs the tool, masks sensitive values, and answers.

## One address per phone, one secret per link

Every phone gets its own link, shaped like:

`https://relay.thumbwire.com/p/<phone address>/<secret>/mcp`

- **Phone address:** comes from the phone's own key, so it stays the same across restarts,
  updates and relay restarts. Two phones never share one.
- **Secret:** a long random value made on the phone. The phone, not the relay, checks it on every
  request, so the relay can't forge access to a phone. Resetting it in the app makes a new link and
  the old one stops working at once.
- **Many phones, one relay:** each phone has its own connection and its own address, and requests
  for one address can only ever reach that phone.

## Many agents, one phone

The link is a standard MCP connector URL. You can add the same link wherever you use Claude: the
Claude app, claude.ai, Claude Code, or another MCP-capable agent. Each one becomes a connector that
plugs back into Claude and reaches the same phone. The relay keeps each phone's requests apart and
limits how many can run at once, so several agents can't overload one phone. To cut off every
agent at once, reset the link in the app.

## Security

What protects the relay and the traffic through it:

- **Encryption in transit.** Claude to relay and relay to phone are both HTTPS (TLS 1.2 or newer),
  with certificates renewed automatically. Nobody on the network between them, including other
  users or automated agents on the same Wi-Fi or provider, can read or change the traffic.
- **Strong phone identity.** A phone proves itself with a signature from a key that never leaves
  the phone. A copied address alone can't take over a phone's connection.
- **Secret links.** Requests without the right secret are refused by the phone.
- **Only Thumbwire traffic.** The relay passes only Claude's MCP requests and only text and JSON
  answers. It can't be used to host web pages or files, or to reach anything other than a
  connected phone.
- **Limits and blocking.** Requests are limited per phone and per client, request and answer sizes
  are capped, and any address can be blocked immediately.
- **No content kept.** The relay never writes request or answer contents to disk. For running the
  service it keeps a short-lived record of which address was used, when, the result code and the
  size, deleted automatically after 14 days. The web server keeps no access log.
- **Isolated service.** The relay runs as its own unprivileged account in a locked-down sandbox
  with no write access outside its own folder and no network access except from the web server
  on the same machine.
- **Hardened server.** Key-only administrator access with passwords turned off, a firewall that
  allows only what the service needs, automatic banning of repeated failed logins, automatic
  security updates, and kernel and network hardening.
- **Open source.** The relay's code is in this repository, so anyone can check what it does.

What the relay can see: like any web service, it handles requests in readable form while passing
them on, in memory only. That includes screen contents a phone sends to Claude. One-time codes,
card numbers and similar values are already masked on the phone before they leave it. If you'd
rather no third party handles your traffic at all, use your own Cloudflare Tunnel or run your own
relay (see [README.md](README.md)).

## Reporting abuse

Email abuse@thumbwire.com with the address (the part after `/p/`) and what happened.
