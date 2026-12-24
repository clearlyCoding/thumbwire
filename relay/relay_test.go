package main

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"io"
	"log"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
)

const token = "0123456789abcdef0123456789abcdef0123456789abcdef"

type fakePhone struct {
	conn *websocket.Conn
	id   string
	base string
	plan string
}

// dialPhone connects like Thumbwire does and answers each request with answer(req).
func dialPhone(t *testing.T, srv *httptest.Server, key *ecdsa.PrivateKey, signHost string, answer func(*message) *message) (*fakePhone, string) {
	t.Helper()
	u, _ := url.Parse(srv.URL)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	c, _, err := websocket.Dial(ctx, "ws://"+u.Host+"/v1/connect", &websocket.DialOptions{Subprotocols: []string{subprotocol}})
	if err != nil {
		t.Fatalf("dial: %v", err)
	}
	c.SetReadLimit(maxMessage)
	read := func() *message {
		_, data, err := c.Read(context.Background())
		if err != nil {
			return &message{T: "closed", Msg: err.Error()}
		}
		var m message
		json.Unmarshal(data, &m)
		return &m
	}
	ch := read()
	if ch.T != "challenge" {
		t.Fatalf("want challenge, got %+v", ch)
	}
	spki, _ := x509.MarshalPKIXPublicKey(&key.PublicKey)
	if signHost == "" {
		signHost = u.Host
	}
	digest := sha256.Sum256([]byte(signPrefix + signHost + "\n" + ch.Nonce))
	sig, _ := ecdsa.SignASN1(rand.Reader, key, digest[:])
	hello, _ := json.Marshal(&message{T: "hello", Key: base64.StdEncoding.EncodeToString(spki), Sig: base64.StdEncoding.EncodeToString(sig), App: "test"})
	c.Write(context.Background(), websocket.MessageText, hello)
	w := read()
	if w.T != "welcome" {
		return &fakePhone{conn: c}, w.T + ": " + w.Msg
	}
	p := &fakePhone{conn: c, id: w.ID, base: w.Base, plan: w.Plan}
	go func() {
		for {
			m := read()
			if m.T == "closed" {
				return
			}
			if m.T == "req" {
				res := answer(m)
				res.T, res.RID = "res", m.RID
				data, _ := json.Marshal(res)
				c.Write(context.Background(), websocket.MessageText, data)
			}
		}
	}()
	return p, "welcome"
}

func newKey(t *testing.T) *ecdsa.PrivateKey {
	k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	return k
}

func newTestRelay(t *testing.T) (*Relay, *httptest.Server) {
	rl := NewRelay(Config{Abuse: "abuse@example.com", MaxPhones: 100}, log.New(io.Discard, "", 0))
	srv := httptest.NewServer(rl.Handler())
	t.Cleanup(srv.Close)
	return rl, srv
}

func jsonAnswer(body string) func(*message) *message {
	return func(m *message) *message {
		return &message{S: 200, H: map[string]string{"Content-Type": "application/json", "Mcp-Session-Id": "s1"},
			B: base64.StdEncoding.EncodeToString([]byte(body))}
	}
}

func post(t *testing.T, u string) (*http.Response, string) {
	t.Helper()
	req, _ := http.NewRequest("POST", u, strings.NewReader(`{"jsonrpc":"2.0","id":1,"method":"tools/list"}`))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Mcp-Protocol-Version", "2025-11-25")
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	b, _ := io.ReadAll(res.Body)
	res.Body.Close()
	return res, string(b)
}

func TestForwardsMCPRequests(t *testing.T) {
	_, srv := newTestRelay(t)
	var got *message
	p, st := dialPhone(t, srv, newKey(t), "", func(m *message) *message {
		got = m
		return jsonAnswer(`{"jsonrpc":"2.0","id":1,"result":{"tools":[]}}`)(m)
	})
	if st != "welcome" || !idRe.MatchString(p.id) || p.base != srv.URL+"/p/"+p.id {
		t.Fatalf("welcome: %s id=%q base=%q", st, p.id, p.base)
	}
	if p.plan != "plus" { // no accounts here, so the full app gets every tool
		t.Fatalf("welcome plan = %q, want plus", p.plan)
	}
	res, body := post(t, p.base+"/"+token+"/mcp")
	if res.StatusCode != 200 || !strings.Contains(body, `"tools"`) {
		t.Fatalf("status %d body %s", res.StatusCode, body)
	}
	if res.Header.Get("Mcp-Session-Id") != "s1" || !strings.Contains(res.Header.Get("Content-Security-Policy"), "sandbox") ||
		res.Header.Get("X-Content-Type-Options") != "nosniff" {
		t.Fatalf("headers %v", res.Header)
	}
	if got == nil || got.M != "POST" || got.P != "/"+token+"/mcp" || got.H["Mcp-Protocol-Version"] != "2025-11-25" {
		t.Fatalf("phone saw %+v", got)
	}
	in, _ := base64.StdEncoding.DecodeString(got.B)
	if !strings.Contains(string(in), "tools/list") {
		t.Fatalf("body %q", in)
	}
}

func TestAddressStaysTheSame(t *testing.T) {
	_, srv := newTestRelay(t)
	k := newKey(t)
	a, _ := dialPhone(t, srv, k, "", jsonAnswer(`{}`))
	a.conn.Close(websocket.StatusNormalClosure, "")
	b, _ := dialPhone(t, srv, k, "", jsonAnswer(`{}`))
	other, _ := dialPhone(t, srv, newKey(t), "", jsonAnswer(`{}`))
	if a.id != b.id || a.id == other.id {
		t.Fatalf("ids %s %s %s", a.id, b.id, other.id)
	}
}

func TestRefusesWrongSignature(t *testing.T) {
	_, srv := newTestRelay(t)
	// Signed for another host: a hello captured elsewhere can't be replayed here.
	if _, st := dialPhone(t, srv, newKey(t), "relay.other.example", jsonAnswer(`{}`)); st == "welcome" {
		t.Fatal("accepted a signature made for another host")
	}
}

func TestOnlyMCPPathsPassed(t *testing.T) {
	_, srv := newTestRelay(t)
	p, _ := dialPhone(t, srv, newKey(t), "", jsonAnswer(`{}`))
	for _, path := range []string{"/" + token + "/debug", "/short/mcp", "/" + token + "/mcp/../x", "/"} {
		res, _ := post(t, p.base+path)
		if res.StatusCode != 404 {
			t.Errorf("%s: status %d, want 404", path, res.StatusCode)
		}
	}
	res, err := http.Get(p.base + "/healthz")
	if err != nil || res.StatusCode != 200 {
		t.Fatalf("healthz through the relay: %v %v", err, res)
	}
}

func TestRefusesWebPagesFromPhones(t *testing.T) {
	_, srv := newTestRelay(t)
	p, _ := dialPhone(t, srv, newKey(t), "", func(m *message) *message {
		return &message{S: 200, H: map[string]string{"Content-Type": "text/html"}, B: base64.StdEncoding.EncodeToString([]byte("<h1>login</h1>"))}
	})
	res, body := post(t, p.base+"/"+token+"/mcp")
	if res.StatusCode != 502 || strings.Contains(body, "login") {
		t.Fatalf("status %d body %s", res.StatusCode, body)
	}
}

func TestOfflinePhone(t *testing.T) {
	_, srv := newTestRelay(t)
	res, body := post(t, srv.URL+"/p/abcdefghijklmnop/"+token+"/mcp")
	if res.StatusCode != 503 || !strings.Contains(body, "Thumbwire") {
		t.Fatalf("status %d body %s", res.StatusCode, body)
	}
}

func TestNewerConnectionWins(t *testing.T) {
	_, srv := newTestRelay(t)
	k := newKey(t)
	dialPhone(t, srv, k, "", jsonAnswer(`{"from":"first"}`))
	p2, _ := dialPhone(t, srv, k, "", jsonAnswer(`{"from":"second"}`))
	time.Sleep(100 * time.Millisecond)
	if _, body := post(t, p2.base+"/"+token+"/mcp"); !strings.Contains(body, "second") {
		t.Fatalf("body %s", body)
	}
}

func TestBlockList(t *testing.T) {
	rl, srv := newTestRelay(t)
	k := newKey(t)
	p, _ := dialPhone(t, srv, k, "", jsonAnswer(`{}`))
	dir := t.TempDir()
	if code := blockCommand("block", []string{"-data", dir, p.base + "/" + token + "/mcp", "test", "reason"}); code != 0 {
		t.Fatalf("block exit %d", code)
	}
	m, _ := readBlockList(filepath.Join(dir, "blocked.txt"))
	if m[p.id] != "test reason" {
		t.Fatalf("block list %v", m)
	}
	rl.blocked.Store(&m)
	rl.disconnectBlocked()
	if res, _ := post(t, p.base+"/"+token+"/mcp"); res.StatusCode != 410 {
		t.Fatalf("blocked address answered %d", res.StatusCode)
	}
	if _, st := dialPhone(t, srv, k, "", jsonAnswer(`{}`)); st == "welcome" {
		t.Fatal("blocked phone reconnected")
	}
	blockCommand("unblock", []string{"-data", dir, p.id})
	m, _ = readBlockList(filepath.Join(dir, "blocked.txt"))
	if _, still := m[p.id]; still {
		t.Fatal("unblock didn't remove it")
	}
	_ = os.Remove(filepath.Join(dir, "blocked.txt"))
}

func TestHomeAndHealth(t *testing.T) {
	_, srv := newTestRelay(t)
	res, err := http.Get(srv.URL + "/")
	if err != nil {
		t.Fatal(err)
	}
	b, _ := io.ReadAll(res.Body)
	if !strings.Contains(string(b), "abuse@example.com") {
		t.Fatalf("home page: %s", b)
	}
	res, _ = http.Get(srv.URL + "/healthz")
	b, _ = io.ReadAll(res.Body)
	if !strings.Contains(string(b), `"ok":true`) {
		t.Fatalf("healthz: %s", b)
	}
}
