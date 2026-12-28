// Command thumbwire-relay gives each Thumbwire phone a stable public HTTPS address, so Claude can
// reach it without the phone's owner setting up a domain or a tunnel.
//
// Phones keep one outbound WebSocket open to the relay. Claude's MCP requests to
// https://<domain>/p/<id>/<secret>/mcp are passed to that phone and its answers back. Only MCP
// traffic is passed (see relay.go); the relay never logs request or answer contents.
//
//	thumbwire-relay -domain relay.example.com -abuse abuse@example.com   (serve, TLS from Let's Encrypt)
//	thumbwire-relay -domain relay.example.com -proxy-listen 127.0.0.1:8080  (behind Caddy or nginx on the same server)
//	thumbwire-relay -dev-listen 127.0.0.1:8080                           (testing: plain HTTP)
//	thumbwire-relay block <id> [reason]  /  unblock <id>                 (stop or restore one address)
package main

import (
	"bufio"
	"context"
	"crypto/tls"
	"errors"
	"flag"
	"fmt"
	"html/template"
	"log"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"
	"time"

	"golang.org/x/crypto/acme/autocert"
)

const version = "0.1.0"

type Config struct {
	Domain      string // public hostname; empty in dev mode
	Abuse       string // abuse contact shown on the home page
	Email       string // optional contact for Let's Encrypt
	DataDir     string
	DevListen   string
	ProxyListen string // plain HTTP on a loopback address, behind a TLS reverse proxy on the same server
	Listen      string // HTTPS address (default :443)
	CertFile    string // optional: your own certificate instead of Let's Encrypt
	KeyFile     string
	MaxPhones   int
}

func main() {
	if len(os.Args) > 1 {
		switch os.Args[1] {
		case "block", "unblock":
			os.Exit(blockCommand(os.Args[1], os.Args[2:]))
		case "version", "-version", "--version":
			fmt.Println("thumbwire-relay", version)
			return
		}
	}
	var cfg Config
	flag.StringVar(&cfg.Domain, "domain", "", "public hostname of this relay, e.g. relay.example.com (gets a Let's Encrypt certificate)")
	flag.StringVar(&cfg.Abuse, "abuse", "", "abuse contact shown on the home page, e.g. abuse@example.com")
	flag.StringVar(&cfg.Email, "email", "", "optional contact address for Let's Encrypt")
	flag.StringVar(&cfg.DataDir, "data", "/var/lib/thumbwire-relay", "directory for certificates and the block list")
	flag.StringVar(&cfg.DevListen, "dev-listen", "", "testing only: serve plain HTTP on this address instead of HTTPS")
	flag.StringVar(&cfg.ProxyListen, "proxy-listen", "", "serve plain HTTP on this loopback address, behind a reverse proxy on the same server that terminates HTTPS for -domain and sets X-Forwarded-For (e.g. 127.0.0.1:8080)")
	flag.StringVar(&cfg.Listen, "listen", ":443", "HTTPS address")
	flag.StringVar(&cfg.CertFile, "cert", "", "certificate file (PEM) to use instead of Let's Encrypt; needs -key")
	flag.StringVar(&cfg.KeyFile, "key", "", "private key file (PEM) for -cert")
	flag.IntVar(&cfg.MaxPhones, "max-phones", 20000, "most phones connected at once")
	flag.Parse()

	logger := log.New(os.Stdout, "", log.LstdFlags)
	if cfg.DevListen == "" && cfg.Domain == "" {
		logger.Fatal("give -domain (or -dev-listen for testing)")
	}
	if cfg.ProxyListen != "" {
		if cfg.Domain == "" || cfg.DevListen != "" {
			logger.Fatal("-proxy-listen needs -domain and doesn't go with -dev-listen")
		}
		if !isLoopbackAddr(cfg.ProxyListen) {
			logger.Fatal("-proxy-listen must be a loopback address such as 127.0.0.1:8080")
		}
	}
	if err := os.MkdirAll(cfg.DataDir, 0o750); err != nil {
		logger.Fatalf("data directory: %v", err)
	}
	rl := NewRelay(cfg, logger)
	go rl.watchBlockList(filepath.Join(cfg.DataDir, "blocked.txt"))

	srv := &http.Server{
		Handler:           rl.Handler(),
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       120 * time.Second,
		MaxHeaderBytes:    32 << 10,
		ErrorLog:          log.New(discard{}, "", 0), // TLS handshake noise from scanners
	}
	stop := make(chan os.Signal, 1)
	signal.Notify(stop, syscall.SIGINT, syscall.SIGTERM)
	errc := make(chan error, 2)

	if cfg.ProxyListen != "" {
		srv.Addr = cfg.ProxyListen
		logger.Printf("thumbwire-relay %s for %s behind a reverse proxy on %s", version, cfg.Domain, cfg.ProxyListen)
		go func() { errc <- srv.ListenAndServe() }()
	} else if cfg.DevListen != "" {
		srv.Addr = cfg.DevListen
		logger.Printf("thumbwire-relay %s (testing, plain HTTP) on %s", version, cfg.DevListen)
		go func() { errc <- srv.ListenAndServe() }()
	} else if cfg.CertFile != "" || cfg.KeyFile != "" {
		if cfg.CertFile == "" || cfg.KeyFile == "" {
			logger.Fatal("-cert and -key go together")
		}
		srv.Addr = cfg.Listen
		srv.TLSConfig = &tls.Config{MinVersion: tls.VersionTLS12}
		logger.Printf("thumbwire-relay %s for %s (own certificate) on %s", version, cfg.Domain, cfg.Listen)
		go func() { errc <- srv.ListenAndServeTLS(cfg.CertFile, cfg.KeyFile) }()
	} else {
		m := &autocert.Manager{
			Prompt:     autocert.AcceptTOS,
			HostPolicy: autocert.HostWhitelist(cfg.Domain),
			Cache:      autocert.DirCache(filepath.Join(cfg.DataDir, "certs")),
			Email:      cfg.Email,
		}
		srv.Addr = cfg.Listen
		srv.TLSConfig = m.TLSConfig()
		srv.TLSConfig.MinVersion = tls.VersionTLS12
		// Port 80: Let's Encrypt's checks, and a redirect to HTTPS for everything else.
		plain := &http.Server{Addr: ":80", Handler: m.HTTPHandler(nil), ReadHeaderTimeout: 10 * time.Second}
		logger.Printf("thumbwire-relay %s for %s", version, cfg.Domain)
		go func() { errc <- plain.ListenAndServe() }()
		go func() { errc <- srv.ListenAndServeTLS("", "") }()
	}

	select {
	case sig := <-stop:
		logger.Printf("stopping (%s)", sig)
	case err := <-errc:
		if !errors.Is(err, http.ErrServerClosed) {
			logger.Printf("server error: %v", err)
		}
	}
	rl.CloseAll()
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	_ = srv.Shutdown(ctx)
}

type discard struct{}

func (discard) Write(p []byte) (int, error) { return len(p), nil }

// ------------------------------------------------------------------ block list

// readBlockList: one address id per line, optionally followed by "# reason".
func readBlockList(path string) (map[string]string, error) {
	f, err := os.Open(path)
	if err != nil {
		return map[string]string{}, err
	}
	defer f.Close()
	out := map[string]string{}
	sc := bufio.NewScanner(f)
	for sc.Scan() {
		line := strings.TrimSpace(sc.Text())
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		id, reason, _ := strings.Cut(line, "#")
		id = strings.ToLower(strings.TrimSpace(id))
		if idRe.MatchString(id) {
			out[id] = strings.TrimSpace(reason)
		}
	}
	return out, sc.Err()
}

func (rl *Relay) watchBlockList(path string) {
	var last time.Time
	for {
		if st, err := os.Stat(path); err == nil && !st.ModTime().Equal(last) {
			last = st.ModTime()
			if m, err := readBlockList(path); err == nil {
				rl.blocked.Store(&m)
				rl.log.Printf("block list loaded: %d address(es)", len(m))
				rl.disconnectBlocked()
			}
		}
		time.Sleep(5 * time.Second)
	}
}

func blockCommand(cmd string, args []string) int {
	fs := flag.NewFlagSet(cmd, flag.ExitOnError)
	dir := fs.String("data", "/var/lib/thumbwire-relay", "the relay's data directory")
	fs.Parse(args)
	if fs.NArg() < 1 {
		fmt.Fprintf(os.Stderr, "usage: thumbwire-relay %s <address id or link> [reason]\n", cmd)
		return 2
	}
	id := idFromArg(fs.Arg(0))
	if !idRe.MatchString(id) {
		fmt.Fprintln(os.Stderr, "not an address id (16 letters and digits) or a relay link:", fs.Arg(0))
		return 2
	}
	path := filepath.Join(*dir, "blocked.txt")
	m, _ := readBlockList(path)
	if cmd == "block" {
		reason := strings.Join(fs.Args()[1:], " ")
		m[id] = strings.ReplaceAll(reason, "\n", " ")
	} else {
		if _, ok := m[id]; !ok {
			fmt.Println(id, "isn't blocked")
			return 0
		}
		delete(m, id)
	}
	var b strings.Builder
	b.WriteString("# Blocked Thumbwire relay addresses: one id per line, optionally \"# reason\". The relay reloads this file by itself.\n")
	for k, reason := range m {
		b.WriteString(k)
		if reason != "" {
			b.WriteString(" # " + reason)
		}
		b.WriteString("\n")
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, []byte(b.String()), 0o644); err != nil { // the relay runs as its own user and must read it
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	if err := os.Rename(tmp, path); err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	if cmd == "block" {
		fmt.Println("blocked", id, "(the relay drops it within 5 seconds)")
	} else {
		fmt.Println("unblocked", id)
	}
	return 0
}

// idFromArg accepts an id or a whole link such as https://relay.example.com/p/<id>/<secret>/mcp.
func idFromArg(s string) string {
	s = strings.TrimSpace(s)
	if i := strings.Index(s, "/p/"); i >= 0 {
		s = s[i+3:]
		if j := strings.Index(s, "/"); j >= 0 {
			s = s[:j]
		}
	}
	return strings.ToLower(s)
}

// ------------------------------------------------------------------ home page

var homePage = template.Must(template.New("home").Parse(`<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Thumbwire relay</title>
<style>body{font:16px/1.55 system-ui,sans-serif;max-width:640px;margin:40px auto;padding:0 20px;color:#15181d}
h1{font-size:26px}h2{font-size:18px;margin-top:28px}code{background:#f3f5f8;padding:1px 4px;border-radius:4px}</style></head>
<body>
<h1>Thumbwire relay</h1>
<p>This server gives <a href="https://github.com/clearlyCoding/thumbwire">Thumbwire</a> phones an address that Claude or ChatGPT
can reach. Each phone keeps a connection open to the relay; the assistant's requests to that phone's address are passed to it, and its
answers back. Nothing else is served here.</p>
<h2>Privacy</h2>
<p>Requests and answers pass through this server encrypted on the way in and out, but the server itself handles them in
readable form, as any web service does. It does not record their contents. Its log keeps, for about two weeks, only which
address was used, when, the HTTP status and the sizes. The relay's code is open source.</p>
<h2>Rules</h2>
<p>Use it only to connect your own phone to Claude or ChatGPT. Addresses used for anything else, or reported for abuse, are blocked.
The service is provided as is, without any guarantee of availability.</p>
<h2>Report abuse</h2>
<p>{{if .Abuse}}Email <a href="mailto:{{.Abuse}}">{{.Abuse}}</a> with the address (the part after <code>/p/</code>) and what happened.{{else}}This relay hasn't published an abuse contact.{{end}}</p>
<p style="color:#5b6472;font-size:13px">thumbwire-relay {{.Version}} · {{.Phones}} phone(s) connected.
Thumbwire is an independent project, not affiliated with Anthropic or Google.</p>
</body></html>
`))

func (rl *Relay) home(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != "/" {
		writeJSONError(w, http.StatusNotFound, "not found")
		return
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	homePage.Execute(w, map[string]any{"Abuse": rl.cfg.Abuse, "Version": version, "Phones": rl.count()})
}
