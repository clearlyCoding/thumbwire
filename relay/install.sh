#!/usr/bin/env bash
# Installs, or updates, the Thumbwire relay on a fresh Ubuntu (22.04 or newer) or Debian (12 or
# newer) server, amd64 or arm64. Run as root:
#
#   curl -fsSL https://raw.githubusercontent.com/clearlyCoding/thumbwire/v1.1/relay/install.sh \
#     | sudo THUMBWIRE_REF=v1.1 bash -s -- relay.example.com abuse@example.com
#
# It builds the relay from source with a pinned, checksum-verified Go, runs it as an unprivileged
# systemd service with HTTPS from Let's Encrypt, turns on automatic security updates and the
# firewall (SSH, 80, 443), and keeps the relay's log for 14 days. Run it again to update.
# THUMBWIRE_REF=<branch or tag> builds another version (default: main).
# RELAY_PROXY_LISTEN=127.0.0.1:8080 runs the relay behind a reverse proxy on the same server (such as
# Caddy) that serves HTTPS for the domain and forwards to that loopback address: the relay then
# doesn't bind 80 or 443 itself. Give it on every run, updates included.
set -euo pipefail

DOMAIN=${1:-}
ABUSE=${2:-}
if [ -z "$DOMAIN" ] || [ -z "$ABUSE" ]; then
  echo "usage: install.sh <relay domain, e.g. relay.example.com> <abuse email, e.g. abuse@example.com>" >&2
  exit 2
fi
[[ "$DOMAIN" =~ ^[A-Za-z0-9.-]+\.[A-Za-z]{2,}$ ]] || { echo "not a domain name: $DOMAIN" >&2; exit 2; }
[[ "$ABUSE" =~ ^[^@[:space:]]+@[^@[:space:]]+$ ]] || { echo "not an email address: $ABUSE" >&2; exit 2; }
[ "$(id -u)" = 0 ] || { echo "run as root (sudo)" >&2; exit 1; }
command -v apt-get >/dev/null || { echo "this script supports Ubuntu and Debian" >&2; exit 1; }

REF=${THUMBWIRE_REF:-main}
PROXY=${RELAY_PROXY_LISTEN:-}
if [ -n "$PROXY" ]; then
  [[ "$PROXY" =~ ^(127\.[0-9]+\.[0-9]+\.[0-9]+|\[::1\]|localhost):[0-9]+$ ]] \
    || { echo "RELAY_PROXY_LISTEN must be a loopback address such as 127.0.0.1:8080" >&2; exit 2; }
  EXTRA="-proxy-listen $PROXY"
  CAPS=""
else
  EXTRA=""
  CAPS="AmbientCapabilities=CAP_NET_BIND_SERVICE
CapabilityBoundingSet=CAP_NET_BIND_SERVICE"
fi
REPO=https://github.com/clearlyCoding/thumbwire.git
GO_VERSION=1.27.5
case "$(uname -m)" in
  x86_64) ARCH=amd64; GO_SHA256=174b28eaedab04ef98bf14ee72d24122d14f66fcde618c76028b61d9f88fff91 ;;
  aarch64|arm64) ARCH=arm64; GO_SHA256=6646f0fca41f88090aef3ebbfc2b93a80b33c329f16f8a140302809eea0ebbdb ;;
  *) echo "unsupported CPU: $(uname -m)" >&2; exit 1 ;;
esac
BASE=/opt/thumbwire-relay
DATA=/var/lib/thumbwire-relay
say() { printf '\n== %s\n' "$*"; }

say "Packages and automatic security updates"
export DEBIAN_FRONTEND=noninteractive
apt-get update -q
apt-get install -y -q ca-certificates curl git ufw unattended-upgrades >/dev/null
printf 'APT::Periodic::Update-Package-Lists "1";\nAPT::Periodic::Unattended-Upgrade "1";\n' > /etc/apt/apt.conf.d/20auto-upgrades

say "Go $GO_VERSION (to build the relay)"
if [ "$("$BASE/go/bin/go" env GOVERSION 2>/dev/null || true)" != "go$GO_VERSION" ]; then
  tmp=$(mktemp -d)
  curl -fsSL -o "$tmp/go.tgz" "https://dl.google.com/go/go$GO_VERSION.linux-$ARCH.tar.gz"
  echo "$GO_SHA256  $tmp/go.tgz" | sha256sum -c --quiet
  rm -rf "$BASE/go" && mkdir -p "$BASE" && tar -C "$BASE" -xzf "$tmp/go.tgz"
  rm -rf "$tmp"
fi

say "Thumbwire relay source ($REF)"
if [ -d "$BASE/src/.git" ]; then
  git -C "$BASE/src" fetch -q --depth 1 origin "$REF"
  git -C "$BASE/src" checkout -q -f FETCH_HEAD
else
  rm -rf "$BASE/src"
  git clone -q --depth 1 --branch "$REF" "$REPO" "$BASE/src"
fi
echo "commit $(git -C "$BASE/src" rev-parse --short HEAD)"

say "Build"
(cd "$BASE/src/relay" && GOTOOLCHAIN=local GOPATH="$BASE/gopath" GOCACHE="$BASE/gocache" CGO_ENABLED=0 \
  "$BASE/go/bin/go" build -trimpath -o "$BASE/thumbwire-relay.new" .)
install -m 0755 "$BASE/thumbwire-relay.new" /usr/local/bin/thumbwire-relay
rm -f "$BASE/thumbwire-relay.new"
/usr/local/bin/thumbwire-relay version

say "Service account and data folder"
id thumbwire-relay >/dev/null 2>&1 || useradd --system --no-create-home --shell /usr/sbin/nologin thumbwire-relay
install -d -m 0750 -o thumbwire-relay -g thumbwire-relay "$DATA"

say "systemd service"
cat > /etc/systemd/system/thumbwire-relay.service <<EOF
[Unit]
Description=Thumbwire relay ($DOMAIN)
After=network-online.target
Wants=network-online.target

[Service]
User=thumbwire-relay
Group=thumbwire-relay
ExecStart=/usr/local/bin/thumbwire-relay -domain $DOMAIN -abuse $ABUSE -data $DATA $EXTRA
Restart=always
RestartSec=2
LimitNOFILE=65536
$CAPS
NoNewPrivileges=yes
ProtectSystem=strict
ReadWritePaths=$DATA
ProtectHome=yes
PrivateTmp=yes
PrivateDevices=yes
ProtectKernelTunables=yes
ProtectKernelModules=yes
ProtectKernelLogs=yes
ProtectControlGroups=yes
ProtectClock=yes
ProtectHostname=yes
RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX
RestrictNamespaces=yes
RestrictRealtime=yes
RestrictSUIDSGID=yes
LockPersonality=yes
MemoryDenyWriteExecute=yes
SystemCallArchitectures=native

[Install]
WantedBy=multi-user.target
EOF

say "Logs kept for 14 days"
mkdir -p /etc/systemd/journald.conf.d
printf '[Journal]\nMaxRetentionSec=14day\n' > /etc/systemd/journald.conf.d/thumbwire-relay.conf
systemctl restart systemd-journald

say "Firewall: SSH, 80 and 443 only"
SSH_PORT=${SSH_CONNECTION##* }
[[ "$SSH_PORT" =~ ^[0-9]+$ ]] || SSH_PORT=22
ufw allow "$SSH_PORT"/tcp >/dev/null
ufw allow 80/tcp >/dev/null
ufw allow 443/tcp >/dev/null
ufw --force enable >/dev/null
ufw status | sed -n '1,12p'

say "Start"
systemctl daemon-reload
systemctl enable thumbwire-relay >/dev/null 2>&1
systemctl restart thumbwire-relay
sleep 3
systemctl --no-pager --lines=5 status thumbwire-relay | sed -n '1,12p' || true

say "Check"
if [ -n "$PROXY" ]; then
  echo "Behind a reverse proxy: the relay answers on http://$PROXY/healthz:"
  curl -fsS --max-time 10 "http://$PROXY/healthz" || echo "(no answer yet: see journalctl -u thumbwire-relay)"
  echo
  echo "Point the proxy's HTTPS site for $DOMAIN at $PROXY (it must set X-Forwarded-For)."
fi
echo "DNS for $DOMAIN: $(getent ahostsv4 "$DOMAIN" | awk '{print $1; exit}') (should be this server's address)"
# The first HTTPS request makes the relay fetch its certificate from Let's Encrypt.
if curl -fsS --max-time 60 "https://$DOMAIN/healthz"; then
  echo
  echo "Done: https://$DOMAIN/ is up. In Thumbwire on each phone: Settings and help › Options › How Claude reaches this phone › Thumbwire relay › $DOMAIN › Use this relay."
else
  echo "HTTPS isn't answering yet. Check that $DOMAIN points to this server (DNS only, not proxied) and that"
  echo "ports 80 and 443 are open in your provider's firewall too, then: journalctl -u thumbwire-relay -n 50"
fi
