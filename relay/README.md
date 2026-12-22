# Thumbwire relay

The relay gives each Thumbwire phone a stable public HTTPS address, so Claude can reach it without
the phone's owner buying a domain or setting up Cloudflare. Each phone keeps one outbound
connection open to the relay. Claude's requests to `https://<relay>/p/<id>/<secret>/mcp` are passed
to that phone, and its answers come back.

What's new, how the public relay at relay.thumbwire.com works and what protects it: [CHANGELOG.md](CHANGELOG.md).

- **Addresses don't change.** A phone's address comes from a key that Thumbwire keeps in the
  phone's secure keystore. The relay stores nothing about phones, so it needs no database and no
  backups. Phones reconnect by themselves after a restart or a network change.
- **Only Thumbwire traffic passes.** A phone must prove it holds its key at every connection.
  Requests reach only Thumbwire's MCP endpoint (`/<secret>/mcp`) and its health check. Answers must
  be JSON, server-sent events or plain text, so nobody can host a web page or file on the relay.
  Requests are limited per phone and per IP address, and any address can be blocked instantly.
- **What the relay sees.** Traffic is encrypted between Claude and the relay and between the relay
  and the phone, but the relay itself handles it in readable form, as any web service does. That
  includes screen contents a phone sends to Claude. The relay doesn't record contents: its log
  keeps which address was used, when, the HTTP status and the sizes, for 14 days. Run a relay only
  if you're willing to be trusted with that, and tell your users so (the relay's home page does).

## What you need

- **A domain just for the relay**, for example `thumbwire-relay.net` (about $10 a year), not your
  personal domain. Turn on WHOIS privacy where your registrar offers it.
- **A small Linux server** running Ubuntu 22.04 or newer, or Debian 12 or newer, on amd64 or
  arm64, from any mainstream host (about $5 a month). 1 CPU and 1 GB of memory carry thousands of
  phones.
- **An inbox for abuse reports.** Cloudflare's free Email Routing can forward `abuse@` on your
  domain to your usual address.

## Set it up (about an hour, once)

1. **Create the server.** Choose Ubuntu 24.04, add your SSH key, and note its public IPv4 address
   (and IPv6, if it has one). If your host has its own firewall, allow TCP 22, 80 and 443.
2. **Point the domain at it.** In your DNS (on Cloudflare, *DNS › Records*), add an `A` record:
   name `relay`, the server's IPv4 address, proxy status **DNS only** (grey cloud). Add an `AAAA`
   record the same way if the server has IPv6. Keep it DNS only: Cloudflare's proxy doesn't allow
   proxy services such as this one, and its bot rules would block Claude.
3. **Set up the abuse inbox.** On Cloudflare: *Email › Email Routing*, create `abuse@yourdomain`,
   and forward it to your usual email.
4. **Install.** Log in to the server over SSH and run, with your names:

   ```sh
   curl -fsSL https://raw.githubusercontent.com/clearlyCoding/thumbwire/main/relay/install.sh \
     | sudo bash -s -- relay.yourdomain.com abuse@yourdomain.com
   ```

   Until 1.1 is released, the relay is on the `v1.1` branch, so use this instead:

   ```sh
   curl -fsSL https://raw.githubusercontent.com/clearlyCoding/thumbwire/v1.1/relay/install.sh \
     | sudo THUMBWIRE_REF=v1.1 bash -s -- relay.yourdomain.com abuse@yourdomain.com
   ```

   **Behind a reverse proxy** (such as Caddy serving HTTPS for the domain on the same server): add
   `RELAY_PROXY_LISTEN=127.0.0.1:8080` after `sudo`, on every run, updates included. The relay then
   listens only on that loopback address and leaves ports 80 and 443 to the proxy, which must
   forward the domain's HTTPS to it and set `X-Forwarded-For`.

   No SSH client? Most hosts have a browser console for the server where you can paste it.
   The script builds the relay from this repository with a checksum-verified Go, installs it as a
   locked-down systemd service, turns on automatic security updates and the firewall, and keeps
   the relay's log for 14 days. At the end, it checks `https://relay.yourdomain.com/healthz`.
5. **Check it.** Open `https://relay.yourdomain.com/` in a browser: you should see the relay's
   page with your abuse address.
6. **Watch it.** Add a free uptime monitor (UptimeRobot, Better Stack or similar) for
   `https://relay.yourdomain.com/healthz`, alerting you by email or phone.
7. **Turn off SSH passwords** if your host didn't already: in `/etc/ssh/sshd_config`, set
   `PasswordAuthentication no`, then `sudo systemctl restart ssh`. Make sure your SSH key works first.

## Connect phones

To make your relay the default for the copies of Thumbwire you hand out, set `default_host` in
`app/assets/relay.json` to `relay.yourdomain.com` and build the app: those phones then connect by
themselves, with no setup. On a phone that already has Thumbwire: *Settings and help › Options ›
How Claude reaches this phone › Thumbwire relay*, enter
`relay.yourdomain.com` and tap *Use this relay*. The app shows the phone's new link; paste it into
Claude's connector settings (replacing the old link).

To make your relay the default for new installs, set `default_host` in `app/assets/relay.json` and
build the app.

## Running it

| Task | Command |
|---|---|
| Update to the latest version | Run the install command again. Phones reconnect within seconds. |
| See what's happening | `journalctl -u thumbwire-relay -f` |
| Status | `curl https://relay.yourdomain.com/healthz` (number of connected phones, version) |
| Block an address | `sudo thumbwire-relay block <id or the whole link> "reason"` (takes effect within 5 seconds) |
| Unblock it | `sudo thumbwire-relay unblock <id>` |
| Restart | `sudo systemctl restart thumbwire-relay` |

**Abuse reports.** Check the inbox every few days. If a report is about an address on your relay
(`/p/<id>/…`), block it, reply that you did, and keep the email. The relay only passes Claude's MCP
traffic to phones, so reports should be rare.

**If the server goes down,** every phone on the relay is offline until it's back; the phones
reconnect by themselves. Your uptime monitor tells you.

## How it works

- `main.go`: flags, HTTPS with certificates from Let's Encrypt (`autocert`), the block list, the
  home page.
- `relay.go`: phone connections (WebSocket, challenge and ECDSA P-256 signature), forwarding,
  filters and limits. The protocol is described at the top of the file.
- `relay_test.go`: tests with simulated phones: `go test ./...`
- `../app/test/relay-e2e.sh`: the app's own relay client against a real relay on one computer.
- For local testing, `thumbwire-relay -dev-listen 127.0.0.1:8080 -data /tmp/relay` serves plain
  HTTP; the app accepts plain-HTTP relays only on the phone itself (`127.0.0.1`) or the
  emulator's host (`10.0.2.2`).
- To use your own certificate instead of Let's Encrypt: `-cert fullchain.pem -key key.pem`
  (and `-listen` for another address than `:443`).
