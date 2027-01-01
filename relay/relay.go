package main

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base32"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"regexp"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/coder/websocket"
)

// Protocol between a phone and the relay, version 1. All messages are JSON text frames.
//
//	relay → phone  {"t":"challenge","nonce":"<base64url>"}
//	phone → relay  {"t":"hello","key":"<base64 SubjectPublicKeyInfo, P-256>","sig":"<base64 ASN.1 ECDSA>","app":"1.1.0"}
//	               sig is SHA256withECDSA over "thumbwire-relay-v1\n" + host + "\n" + nonce
//	relay → phone  {"t":"welcome","id":"<16 chars>","base":"https://host/p/<id>"}   or {"t":"error","msg":"…"}
//	               Thumbwire 1 ignores it.
//	relay → phone  {"t":"req","rid":7,"m":"POST","p":"/<secret>/mcp","h":{…},"b":"<base64>"}
//	phone → relay  {"t":"res","rid":7,"s":200,"h":{…},"b":"<base64>"}
//
// The relay pings every 25 s (WebSocket ping); a phone that doesn't answer is dropped.
const (
	subprotocol     = "thumbwire-relay.v1"
	signPrefix      = "thumbwire-relay-v1\n"
	maxMessage      = 32 << 20 // a screenshot is ~1-2 MB as base64 JSON
	maxRequestBody  = 2 << 20
	maxResponseBody = 24 << 20
	maxInflight     = 16
	helloTimeout    = 15 * time.Second
	pingEvery       = 25 * time.Second
)

var b32 = base32.StdEncoding.WithPadding(base32.NoPadding)

// phoneID is derived from the phone's public key, so a phone keeps its address across
// reconnects and relay restarts without the relay storing anything.
func phoneID(spki []byte) string {
	sum := sha256.Sum256(spki)
	return strings.ToLower(b32.EncodeToString(sum[:10]))
}

var idRe = regexp.MustCompile(`^[a-z2-7]{16}$`)

// Only Thumbwire's MCP endpoint and its health check are passed through, so the relay can't be
// used to host anything else.
var mcpPath = regexp.MustCompile(`^/[A-Za-z0-9_-]{16,128}/mcp$`)

var (
	forwardRequestHeaders  = []string{"Content-Type", "Accept", "Mcp-Session-Id", "Mcp-Protocol-Version", "Last-Event-Id", "User-Agent", "Origin", "Access-Control-Request-Method", "Access-Control-Request-Headers"}
	forwardResponseHeaders = []string{"Mcp-Session-Id", "Allow", "Access-Control-Allow-Origin", "Access-Control-Allow-Methods", "Access-Control-Allow-Headers", "Access-Control-Expose-Headers"}
)

type message struct {
	T     string            `json:"t"`
	Nonce string            `json:"nonce,omitempty"`
	Key   string            `json:"key,omitempty"`
	Sig   string            `json:"sig,omitempty"`
	App   string            `json:"app,omitempty"`
	ID    string            `json:"id,omitempty"`
	Base  string            `json:"base,omitempty"`
	Msg   string            `json:"msg,omitempty"`
	RID   uint64            `json:"rid,omitempty"`
	M     string            `json:"m,omitempty"`
	P     string            `json:"p,omitempty"`
	S     int               `json:"s,omitempty"`
	H     map[string]string `json:"h,omitempty"`
	B     string            `json:"b,omitempty"`
}

type phone struct {
	id       string
	app      string
	conn     *websocket.Conn
	ctx      context.Context
	cancel   context.CancelFunc
	since    time.Time
	nextRID  atomic.Uint64
	inflight atomic.Int32
	pending  sync.Map // rid -> chan *message
	limit    *bucket
}

func (p *phone) send(m *message) error {
	data, err := json.Marshal(m)
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(p.ctx, 30*time.Second)
	defer cancel()
	return p.conn.Write(ctx, websocket.MessageText, data)
}

func (p *phone) close(why string) {
	p.conn.Close(websocket.StatusPolicyViolation, why)
	p.cancel()
}

// Relay holds the connected phones.
type Relay struct {
	cfg       Config
	mu        sync.Mutex
	phones    map[string]*phone
	blocked   atomic.Pointer[map[string]string]
	connectIP *limiter // connection attempts per client IP
	requestIP *limiter // requests per client IP
	// answer.go: log lines for requests that got no answer
	refusedLog *limiter
	seen       map[string]time.Time
	seenSwept  time.Time
	log        *log.Logger
	started    time.Time
	requests   atomic.Uint64
}

func NewRelay(cfg Config, logger *log.Logger) *Relay {
	r := &Relay{
		cfg:        cfg,
		phones:     map[string]*phone{},
		connectIP:  newLimiter(20, time.Minute),
		requestIP:  newLimiter(1200, time.Minute),
		refusedLog: newLimiter(60, time.Minute),
		seen:       map[string]time.Time{},
		log:        logger,
		started:    time.Now(),
	}
	empty := map[string]string{}
	r.blocked.Store(&empty)
	return r
}

func (rl *Relay) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/", rl.home)
	mux.HandleFunc("/healthz", rl.health)
	mux.HandleFunc("/v1/connect", rl.connect)
	mux.HandleFunc("/p/", rl.forward)
	return mux
}

func (rl *Relay) count() int {
	rl.mu.Lock()
	defer rl.mu.Unlock()
	return len(rl.phones)
}

func (rl *Relay) health(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	fmt.Fprintf(w, `{"ok":true,"phones":%d,"version":%q}`+"\n", rl.count(), version)
}

// publicHost is the host phones and Claude use: the configured domain, or (testing) the Host header.
func (rl *Relay) publicHost(r *http.Request) string {
	if rl.cfg.Domain != "" {
		return rl.cfg.Domain
	}
	return r.Host
}

func (rl *Relay) publicBase(r *http.Request) string {
	if rl.cfg.Domain != "" {
		return "https://" + rl.cfg.Domain
	}
	return "http://" + r.Host
}

func remoteHost(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

// clientIP is the address used for the per-IP limits. Behind a reverse proxy (-proxy-listen), every
// request comes from loopback, so the client's address is taken from the last X-Forwarded-For
// entry, which the proxy on the same server writes. Nothing else is trusted to set it.
func (rl *Relay) clientIP(r *http.Request) string {
	host := remoteHost(r)
	if rl.cfg.ProxyListen != "" {
		if ip := net.ParseIP(host); ip != nil && ip.IsLoopback() {
			xff := r.Header.Values("X-Forwarded-For")
			if len(xff) > 0 {
				parts := strings.Split(xff[len(xff)-1], ",")
				if fwd := net.ParseIP(strings.TrimSpace(parts[len(parts)-1])); fwd != nil {
					return fwd.String()
				}
			}
		}
	}
	return host
}

// isLoopbackAddr reports whether host:port names a loopback address.
func isLoopbackAddr(addr string) bool {
	host, _, err := net.SplitHostPort(addr)
	if err != nil {
		return false
	}
	if host == "localhost" {
		return true
	}
	ip := net.ParseIP(host)
	return ip != nil && ip.IsLoopback()
}

func (rl *Relay) isBlocked(id string) (string, bool) {
	reason, ok := (*rl.blocked.Load())[id]
	return reason, ok
}

// ------------------------------------------------------------------ phones

// replacedFor: how long a phone's older connection keeps its requests once a newer one is up.
const replacedFor = 300 * time.Millisecond

func (rl *Relay) connect(w http.ResponseWriter, r *http.Request) {
	if !rl.connectIP.allow(rl.clientIP(r)) {
		http.Error(w, "too many connection attempts; try again in a minute", http.StatusTooManyRequests)
		return
	}
	c, err := websocket.Accept(w, r, &websocket.AcceptOptions{Subprotocols: []string{subprotocol}})
	if err != nil {
		return
	}
	c.SetReadLimit(maxMessage)
	ctx, cancel := context.WithCancel(context.Background())
	p := &phone{conn: c, ctx: ctx, cancel: cancel, since: time.Now(), limit: newBucket(600, time.Minute)}
	defer cancel()

	if err := rl.handshake(p, r); err != nil {
		c.Close(websocket.StatusPolicyViolation, err.Error())
		return
	}
	if old := rl.register(p); old != nil {
		// Mostly the old one has gone silent, and a goodbye into silence takes the library up to
		// ten seconds. The phone is asking for signs of life on this one meanwhile, so don't wait.
		go func() {
			t := time.AfterFunc(replacedFor, old.cancel)
			defer t.Stop()
			old.close("replaced by a newer connection from the same phone")
		}()
	}
	rl.log.Printf("phone connected id=%s app=%s phones=%d", p.id, p.app, rl.count())
	defer func() {
		rl.unregister(p)
		rl.log.Printf("phone gone id=%s after=%s", p.id, time.Since(p.since).Round(time.Second))
	}()

	go rl.pinger(p)
	for {
		_, data, err := c.Read(ctx)
		if err != nil {
			return
		}
		var m message
		if json.Unmarshal(data, &m) != nil {
			continue
		}
		switch m.T {
		case "res":
			if ch, ok := p.pending.Load(m.RID); ok {
				select {
				case ch.(chan *message) <- &m:
				default:
				}
			}
		case "ping":
			_ = p.send(&message{T: "pong"})
		}
	}
}

func (rl *Relay) handshake(p *phone, r *http.Request) error {
	nonceBytes := make([]byte, 32)
	if _, err := rand.Read(nonceBytes); err != nil {
		return err
	}
	nonce := base64.RawURLEncoding.EncodeToString(nonceBytes)
	if err := p.send(&message{T: "challenge", Nonce: nonce}); err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(p.ctx, helloTimeout)
	defer cancel()
	_, data, err := p.conn.Read(ctx)
	if err != nil {
		return errors.New("no hello")
	}
	var hello message
	if json.Unmarshal(data, &hello) != nil || hello.T != "hello" {
		return errors.New("expected hello")
	}
	spki, err1 := base64.StdEncoding.DecodeString(hello.Key)
	sig, err2 := base64.StdEncoding.DecodeString(hello.Sig)
	if err1 != nil || err2 != nil || len(spki) > 512 || len(sig) > 128 {
		return errors.New("bad key or signature encoding")
	}
	pub, err := x509.ParsePKIXPublicKey(spki)
	if err != nil {
		return errors.New("bad key")
	}
	ec, ok := pub.(*ecdsa.PublicKey)
	if !ok || ec.Curve != elliptic.P256() {
		return errors.New("key must be EC P-256")
	}
	digest := sha256.Sum256([]byte(signPrefix + rl.publicHost(r) + "\n" + nonce))
	if !ecdsa.VerifyASN1(ec, digest[:], sig) {
		return errors.New("signature check failed")
	}
	p.id = phoneID(spki)
	p.app = sanitize(hello.App, 32)
	if reason, blocked := rl.isBlocked(p.id); blocked {
		_ = p.send(&message{T: "error", Msg: "This address was blocked by the relay operator" + suffix(reason) + "."})
		return errors.New("blocked")
	}
	if rl.cfg.MaxPhones > 0 && rl.count() >= rl.cfg.MaxPhones && rl.get(p.id) == nil {
		_ = p.send(&message{T: "error", Msg: "The relay is full right now. Try again later."})
		return errors.New("full")
	}
	return p.send(&message{T: "welcome", ID: p.id, Base: rl.publicBase(r) + "/p/" + p.id})
}

func suffix(reason string) string {
	if reason == "" {
		return ""
	}
	return " (" + reason + ")"
}

func sanitize(s string, max int) string {
	s = strings.Map(func(r rune) rune {
		if r < 32 || r == 127 {
			return -1
		}
		return r
	}, s)
	if len(s) > max {
		s = s[:max]
	}
	return s
}

func (rl *Relay) register(p *phone) *phone {
	rl.mu.Lock()
	defer rl.mu.Unlock()
	old := rl.phones[p.id]
	rl.phones[p.id] = p
	rl.markSeen(p.id)
	return old
}

func (rl *Relay) unregister(p *phone) {
	rl.mu.Lock()
	defer rl.mu.Unlock()
	rl.markSeen(p.id)
	if rl.phones[p.id] == p {
		delete(rl.phones, p.id)
	}
}

func (rl *Relay) get(id string) *phone {
	rl.mu.Lock()
	defer rl.mu.Unlock()
	return rl.phones[id]
}

func (rl *Relay) pinger(p *phone) {
	t := time.NewTicker(pingEvery)
	defer t.Stop()
	for {
		select {
		case <-p.ctx.Done():
			return
		case <-t.C:
			ctx, cancel := context.WithTimeout(p.ctx, 20*time.Second)
			err := p.conn.Ping(ctx)
			cancel()
			if err != nil {
				p.close("no answer to ping")
				return
			}
		}
	}
}

// disconnectBlocked drops connected phones that are now on the block list.
func (rl *Relay) disconnectBlocked() {
	rl.mu.Lock()
	var gone []*phone
	for id, p := range rl.phones {
		if _, b := rl.isBlocked(id); b {
			gone = append(gone, p)
		}
	}
	rl.mu.Unlock()
	for _, p := range gone {
		_ = p.send(&message{T: "error", Msg: "This address was blocked by the relay operator."})
		p.close("blocked")
		rl.log.Printf("blocked phone disconnected id=%s", p.id)
	}
}

// CloseAll tells every phone the relay is going away (they reconnect by themselves).
func (rl *Relay) CloseAll() {
	rl.mu.Lock()
	all := make([]*phone, 0, len(rl.phones))
	for _, p := range rl.phones {
		all = append(all, p)
	}
	rl.mu.Unlock()
	for _, p := range all {
		p.conn.Close(websocket.StatusGoingAway, "relay restarting")
		p.cancel()
	}
}

// ------------------------------------------------------------------ Claude's requests

func writeJSONError(w http.ResponseWriter, status int, msg string) {
	securityHeaders(w.Header())
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	b, _ := json.Marshal(map[string]string{"error": msg})
	w.Write(append(b, '\n'))
}

func securityHeaders(h http.Header) {
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Content-Security-Policy", "sandbox; default-src 'none'")
	h.Set("Cache-Control", "no-store")
	h.Set("Referrer-Policy", "no-referrer")
	h.Set("X-Frame-Options", "DENY")
}

// allowedType: what a phone may answer with. Anything else (a web page, a file) is refused, so
// the relay can't serve content to browsers.
func allowedType(ct string) bool {
	base := strings.ToLower(strings.TrimSpace(strings.SplitN(ct, ";", 2)[0]))
	switch base {
	case "", "application/json", "text/event-stream", "text/plain":
		return true
	}
	return false
}

func (rl *Relay) forward(w http.ResponseWriter, r *http.Request) {
	rest := strings.TrimPrefix(r.URL.Path, "/p/")
	id, sub, _ := strings.Cut(rest, "/")
	sub = "/" + sub
	if !idRe.MatchString(id) {
		writeJSONError(w, http.StatusNotFound, "not found")
		return
	}
	okPath := (mcpPath.MatchString(sub) && (r.Method == http.MethodPost || r.Method == http.MethodGet ||
		r.Method == http.MethodDelete || r.Method == http.MethodOptions)) ||
		(sub == "/healthz" && r.Method == http.MethodGet)
	if !okPath {
		writeJSONError(w, http.StatusNotFound, "not found")
		return
	}
	if !rl.requestIP.allow(rl.clientIP(r)) {
		writeJSONError(w, http.StatusTooManyRequests, "too many requests")
		return
	}
	start := time.Now()
	// The phone can't take this request: say why, in a form Claude reads, and log the code.
	fail := func(body []byte, code int, msg string) {
		refuse(w, body, code, msg)
		rl.logRefused(id, r.Method, code, start, len(body))
	}
	if reason, b := rl.isBlocked(id); b {
		fail(readBody(w, r), http.StatusGone, "This phone's address was blocked by the relay operator"+suffix(reason)+".")
		return
	}
	p := rl.get(id)
	if p == nil {
		fail(readBody(w, r), http.StatusServiceUnavailable, msgOffline)
		return
	}
	if !p.limit.take() {
		fail(readBody(w, r), http.StatusTooManyRequests, msgBusy)
		return
	}
	if p.inflight.Add(1) > maxInflight {
		p.inflight.Add(-1)
		fail(readBody(w, r), http.StatusTooManyRequests, msgBusy)
		return
	}
	defer p.inflight.Add(-1)

	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxRequestBody))
	if err != nil {
		var tooLarge *http.MaxBytesError
		if errors.As(err, &tooLarge) {
			fail(nil, http.StatusRequestEntityTooLarge, msgTooLarge)
		} else {
			rl.logRefused(id, r.Method, statusGone, start, len(body)) // Claude went away while sending
		}
		return
	}
	h := map[string]string{}
	for _, k := range forwardRequestHeaders {
		if v := r.Header.Get(k); v != "" {
			h[k] = sanitize(v, 1024)
		}
	}
	rid := p.nextRID.Add(1)
	ch := make(chan *message, 1)
	p.pending.Store(rid, ch)
	defer p.pending.Delete(rid)
	if err := p.send(&message{T: "req", RID: rid, M: r.Method, P: sub, H: h, B: base64.StdEncoding.EncodeToString(body)}); err != nil {
		fail(body, http.StatusBadGateway, msgUnreachable)
		return
	}
	timer := time.NewTimer(requestTimeout)
	defer timer.Stop()
	var res *message
	select {
	case res = <-ch:
	case <-timer.C:
		refuse(w, body, http.StatusGatewayTimeout, msgTimeout)
		rl.log.Printf("request id=%s %s timeout", id, r.Method)
		return
	case <-p.ctx.Done():
		fail(body, http.StatusBadGateway, msgDropped)
		return
	case <-r.Context().Done():
		rl.logRefused(id, r.Method, statusGone, start, len(body))
		return
	}
	out, err := base64.StdEncoding.DecodeString(res.B)
	if err != nil || len(out) > maxResponseBody {
		fail(body, http.StatusBadGateway, msgBadAnswer)
		return
	}
	ct := res.H["Content-Type"]
	if !allowedType(ct) || res.S < 200 || res.S > 599 {
		refuse(w, body, http.StatusBadGateway, msgBadAnswer)
		rl.log.Printf("request id=%s refused answer type=%q status=%d", id, sanitize(ct, 64), res.S)
		return
	}
	if msg := phoneError(res.S, out); msg != "" {
		refuse(w, body, res.S, msg)
		rl.requests.Add(1)
		rl.logRequest(id, r.Method, res.S, start, len(body), len(out))
		return
	}
	hdr := w.Header()
	securityHeaders(hdr)
	if ct != "" {
		hdr.Set("Content-Type", sanitize(ct, 128))
	}
	for _, k := range forwardResponseHeaders {
		if v := res.H[k]; v != "" {
			hdr.Set(k, sanitize(v, 1024))
		}
	}
	w.WriteHeader(res.S)
	w.Write(out)
	rl.requests.Add(1)
	rl.logRequest(id, r.Method, res.S, start, len(body), len(out))
}
