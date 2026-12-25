package main

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"io"
	"log"
	"net/http"
	"net/http/httptest"
	"regexp"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/coder/websocket"
)

type syncBuf struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (s *syncBuf) Write(p []byte) (int, error) { s.mu.Lock(); defer s.mu.Unlock(); return s.b.Write(p) }
func (s *syncBuf) String() string              { s.mu.Lock(); defer s.mu.Unlock(); return s.b.String() }

func newLoggedRelay(t *testing.T) (*httptest.Server, *syncBuf) {
	buf := &syncBuf{}
	rl := NewRelay(Config{MaxPhones: 100}, log.New(buf, "", 0))
	srv := httptest.NewServer(rl.Handler())
	t.Cleanup(srv.Close)
	return srv, buf
}

const toolCall = `{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"secret_tool","arguments":{"text":"private words"}}}`

func send(t *testing.T, u, body string) (int, string) {
	t.Helper()
	res, err := http.Post(u, "application/json", strings.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	b, _ := io.ReadAll(res.Body)
	return res.StatusCode, string(b)
}

// toolText is what Claude reads: the text of a failed tool result, answering request 7.
func toolText(t *testing.T, status int, body string) string {
	t.Helper()
	var m struct {
		Version string `json:"jsonrpc"`
		ID      int    `json:"id"`
		Result  struct {
			IsError bool `json:"isError"`
			Content []struct{ Type, Text string }
		} `json:"result"`
	}
	if err := json.Unmarshal([]byte(body), &m); err != nil || status != 200 || m.Version != "2.0" || m.ID != 7 || !m.Result.IsError ||
		len(m.Result.Content) != 1 || m.Result.Content[0].Type != "text" {
		t.Fatalf("not a failed tool result: %d %s (%v)", status, body, err)
	}
	return m.Result.Content[0].Text
}

// waitLog waits for a line and checks that everything logged has exactly the shape the privacy page describes.
func waitLog(t *testing.T, buf *syncBuf, want string) {
	t.Helper()
	re := regexp.MustCompile(want)
	for i := 0; i < 100 && !re.MatchString(buf.String()); i++ {
		time.Sleep(20 * time.Millisecond)
	}
	if !re.MatchString(buf.String()) {
		t.Fatalf("no line like %q in the log:\n%s", want, buf.String())
	}
	shape := regexp.MustCompile(`^(phone connected id=[a-z2-7]{16} app=\S* phones=\d+|phone gone id=[a-z2-7]{16} after=\S+|` +
		`request id=[a-z2-7]{16} [A-Z]+ (\d{3} \d+ms in=\d+ out=\d+|timeout|refused answer type="[^"]*" status=\d+))$`)
	for _, l := range strings.Split(strings.TrimSpace(buf.String()), "\n") {
		if !shape.MatchString(l) && !strings.Contains(l, "refused answer") {
			t.Fatalf("a log line the privacy page doesn't describe: %q", l)
		}
	}
	if s := buf.String(); strings.Contains(s, "secret_tool") || strings.Contains(s, "private") || strings.Contains(s, token) {
		t.Fatalf("contents in the log:\n%s", s)
	}
}

func TestOfflinePhoneTellsClaude(t *testing.T) {
	srv, buf := newLoggedRelay(t)
	p, _ := dialPhone(t, srv, newKey(t), "", jsonAnswer(`{}`))
	p.conn.Close(websocket.StatusNormalClosure, "")
	waitLog(t, buf, "phone gone id="+p.id)
	u := p.base + "/" + token + "/mcp"

	st, body := send(t, u, toolCall)
	if txt := toolText(t, st, body); !strings.Contains(txt, "isn't connected") {
		t.Fatalf("text %q", txt)
	}
	waitLog(t, buf, `request id=`+p.id+` POST 503 \d+ms in=\d+ out=0`)

	// Adding the connector, or a notification: still an HTTP error, so Claude doesn't take the phone for connected.
	st, body = send(t, u, `{"jsonrpc":"2.0","id":"a","method":"initialize"}`)
	if st != 503 || !strings.Contains(body, `"id":"a"`) || !strings.Contains(body, `"error":{"code":-32000`) {
		t.Fatalf("initialize: %d %s", st, body)
	}
	for _, b := range []string{`{"jsonrpc":"2.0","method":"notifications/initialized"}`, `{"jsonrpc":"2.0","id":null,"method":"tools/call"}`,
		`[` + toolCall + `]`, `not json`, ``} {
		if st, body = send(t, u, b); st != 503 || strings.Contains(body, "jsonrpc") {
			t.Fatalf("%s: %d %s", b, st, body)
		}
	}
}

func TestDroppedWhileAnswering(t *testing.T) {
	srv, buf := newLoggedRelay(t)
	var p *fakePhone
	hold := make(chan struct{})
	t.Cleanup(func() { close(hold) })
	got := make(chan struct{})
	p, _ = dialPhone(t, srv, newKey(t), "", func(m *message) *message { close(got); <-hold; return &message{S: 200} })
	go func() { <-got; p.conn.CloseNow() }()
	st, body := send(t, p.base+"/"+token+"/mcp", toolCall)
	if txt := toolText(t, st, body); !strings.Contains(txt, "dropped before it answered") || !strings.Contains(txt, "look at the screen") {
		t.Fatalf("text %q", txt)
	}
	waitLog(t, buf, `request id=`+p.id+` POST 502 `)
}

func TestTimeoutAndClaudeGone(t *testing.T) {
	old := requestTimeout
	requestTimeout = 300 * time.Millisecond
	t.Cleanup(func() { requestTimeout = old })
	srv, buf := newLoggedRelay(t)
	hold := make(chan struct{})
	t.Cleanup(func() { close(hold) })
	p, _ := dialPhone(t, srv, newKey(t), "", func(m *message) *message { <-hold; return &message{S: 200} })
	u := p.base + "/" + token + "/mcp"
	st, body := send(t, u, toolCall)
	if txt := toolText(t, st, body); !strings.Contains(txt, "didn't answer in time") {
		t.Fatalf("text %q", txt)
	}
	waitLog(t, buf, `request id=`+p.id+` POST timeout`)

	ctx, cancel := context.WithTimeout(t.Context(), 100*time.Millisecond)
	defer cancel()
	req, _ := http.NewRequestWithContext(ctx, "POST", u, strings.NewReader(toolCall))
	if _, err := http.DefaultClient.Do(req); err == nil {
		t.Fatal("expected to give up")
	}
	waitLog(t, buf, `request id=`+p.id+` POST 499 \d+ms`)
}

func TestPhoneSaysWhy(t *testing.T) {
	srv, buf := newLoggedRelay(t)
	answer := &message{}
	p, _ := dialPhone(t, srv, newKey(t), "", func(m *message) *message { a := *answer; return &a })
	u := p.base + "/" + token + "/mcp"
	jsonH := map[string]string{"Content-Type": "application/json"}

	*answer = message{S: 404, H: map[string]string{"Content-Type": "text/plain"}, B: base64.StdEncoding.EncodeToString([]byte("not found"))}
	st, body := send(t, u, toolCall)
	if txt := toolText(t, st, body); !strings.Contains(txt, "no longer the phone's link") {
		t.Fatalf("text %q", txt)
	}
	if st, _ = send(t, u, `{"jsonrpc":"2.0","id":1,"method":"initialize"}`); st != 404 {
		t.Fatalf("initialize with an old link: %d", st)
	}
	waitLog(t, buf, `request id=`+p.id+` POST 404 \d+ms in=\d+ out=9`)

	*answer = message{S: 502, H: jsonH, B: base64.StdEncoding.EncodeToString([]byte(`{"error":"Thumbwire on the phone couldn't answer: refused"}`))}
	st, body = send(t, u, toolCall)
	if txt := toolText(t, st, body); !strings.Contains(txt, "couldn't answer: refused") {
		t.Fatalf("text %q", txt)
	}

	*answer = message{S: 200, H: map[string]string{"Content-Type": "text/html"}, B: ""}
	st, body = send(t, u, toolCall)
	if txt := toolText(t, st, body); !strings.Contains(txt, "doesn't pass on") {
		t.Fatalf("text %q", txt)
	}
	waitLog(t, buf, `refused answer type="text/html"`)
}

func TestMadeUpAddressesDontFloodTheLog(t *testing.T) {
	srv, buf := newLoggedRelay(t)
	p, _ := dialPhone(t, srv, newKey(t), "", jsonAnswer(`{}`))
	p.conn.Close(websocket.StatusNormalClosure, "")
	waitLog(t, buf, "phone gone")
	const letters = "abcdefghijklmnopqrstuvwxyz"
	for i := range 200 {
		id := "aaaaaaaaaaaaaa" + string(letters[i/26]) + string(letters[i%26])
		if st, _ := send(t, srv.URL+"/p/"+id+"/"+token+"/mcp", toolCall); st != 200 {
			t.Fatalf("status %d", st)
		}
	}
	if n := strings.Count(buf.String(), " POST 503 "); n < 50 || n > 70 {
		t.Fatalf("%d lines for made-up addresses", n)
	}
	// A real phone's own failures still get their line.
	send(t, p.base+"/"+token+"/mcp", toolCall)
	waitLog(t, buf, `request id=`+p.id+` POST 503 `)
}
