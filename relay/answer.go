package main

import (
	"encoding/json"
	"io"
	"net/http"
	"time"
)

// Requests the relay answers itself because the phone can't: what Claude is told, and the log line.

// Claude's apps show "the connector's server returned an error" for any HTTP error, whatever the
// body says, so nobody could tell a phone without signal from a broken connector. A tool call gets
// its reason as the tool's own (failed) result instead, which Claude reads.
const (
	msgOffline = "The phone isn't connected to Thumbwire's relay right now, so nothing was done on it. It usually comes back by " +
		"itself within a minute or two (a phone call, a weak signal or a change of network can cut it off): wait a moment and try again. " +
		"If it stays like this, ask the user to open Thumbwire on the phone and check that it says it is ready."
	msgUnreachable = "The connection to the phone broke as this was being sent, so it probably wasn't done. Wait a moment, " +
		"look at the screen first, then try again."
	msgDropped = "The phone's connection dropped before it answered. The action may or may not have been done: " +
		"wait a moment and look at the screen before doing it again."
	msgTimeout = "The phone is connected but didn't answer in time. The action may or may not have been done: " +
		"look at the screen before doing it again."
	msgBusy     = "Too many requests at once for this phone, so this one wasn't done. Wait a few seconds and try again."
	msgTooLarge = "This request is too large for the relay, so it wasn't done."
	msgOldLink  = "The phone is connected, but this connector's link is no longer the phone's link, so nothing was done. Ask the user to " +
		"open Thumbwire, copy the link it shows, and put it in place of the old one where Thumbwire was added (Claude's connectors, or ChatGPT's plugins)."
	msgBadAnswer = "The phone answered with something the relay doesn't pass on. The action may have been done: look at the screen before doing it again."
)

// requestTimeout is how long the phone gets to answer (a variable so a test can shorten it).
var requestTimeout = 150 * time.Second

// statusGone: Claude gave up waiting (the code web servers commonly log for that); never sent.
const statusGone = 499

// rpcCall is the part of a request the relay needs to answer it: never the tool or its arguments.
type rpcCall struct {
	Version string          `json:"jsonrpc"`
	ID      json.RawMessage `json:"id"`
	Method  string          `json:"method"`
}

// refuse answers a request the phone couldn't. A tool call gets the reason as a failed tool result;
// anything else keeps its HTTP status, with a JSON-RPC error when the request has an id.
func refuse(w http.ResponseWriter, body []byte, status int, msg string) {
	var c rpcCall
	if json.Unmarshal(body, &c) != nil || c.Version != "2.0" || !validID(c.ID) {
		writeJSONError(w, status, msg)
		return
	}
	out := map[string]any{"jsonrpc": "2.0", "id": c.ID}
	if c.Method == "tools/call" {
		status = http.StatusOK
		out["result"] = map[string]any{"isError": true, "content": []map[string]string{{"type": "text", "text": msg}}}
	} else {
		out["error"] = map[string]any{"code": -32000, "message": msg}
	}
	b, err := json.Marshal(out)
	if err != nil {
		writeJSONError(w, http.StatusBadGateway, msg)
		return
	}
	securityHeaders(w.Header())
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	w.Write(append(b, '\n'))
}

// phoneError is what to tell Claude when the phone answered with an error of its own, or "" to pass
// the answer on as it is: 404 is the phone refusing the link's secret, 502 Thumbwire on the phone
// not getting an answer from its own server (it says why).
func phoneError(status int, out []byte) string {
	switch status {
	case http.StatusNotFound:
		return msgOldLink
	case http.StatusBadGateway:
		var e struct {
			Error string `json:"error"`
		}
		if json.Unmarshal(out, &e) == nil && e.Error != "" {
			return sanitize(e.Error, 500) + " The action may or may not have been done: look at the screen before doing it again."
		}
		return msgBadAnswer
	}
	return ""
}

// validID: a JSON-RPC request id is a string or a number; null or none is a notification.
func validID(id json.RawMessage) bool {
	return len(id) > 0 && len(id) <= 256 && (id[0] == '"' || id[0] == '-' || id[0] >= '0' && id[0] <= '9')
}

const maxRefusedBody = 256 << 10 // plenty for a tool call; not worth holding more for an answer without the phone

// readBody reads a request for a phone that can't take it, only to answer it properly.
func readBody(w http.ResponseWriter, r *http.Request) []byte {
	if r.Method != http.MethodPost {
		return nil
	}
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxRefusedBody))
	if err != nil {
		return nil
	}
	return body
}

// ------------------------------------------------------------------ log lines

// logRequest writes the one line per request that thumbwire.com/privacy describes ("Claude sends a
// request"): relay ID, method, result code, time, sizes. Nothing may be added to it without
// changing that page. The code says what went wrong:
//
//	503 the phone isn't connected     502 its connection broke, or a bad answer
//	429 too many requests             413 too large      410 blocked
//	499 Claude stopped waiting        (no answer in time has its own line: "timeout")
//
// For a tool call Claude itself gets HTTP 200 with the reason (see refuse); the log keeps the real code.
func (rl *Relay) logRequest(id, method string, code int, start time.Time, in, out int) {
	rl.log.Printf("request id=%s %s %d %dms in=%d out=%d", id, method, code, time.Since(start).Milliseconds(), in, out)
}

// logRefused is logRequest for a request that got no answer from the phone. Anyone can make up an
// address, so addresses that haven't connected lately share one small allowance and can't flood the log.
func (rl *Relay) logRefused(id, method string, code int, start time.Time, in int) {
	key := id
	if !rl.seenLately(id) {
		key = "unknown"
	}
	if rl.refusedLog.allow(key) {
		rl.logRequest(id, method, code, start, in, 0)
	}
}

const seenFor = 14 * 24 * time.Hour // as long as the log itself keeps an ID

// markSeen is called with rl.mu held, when a phone connects or goes.
func (rl *Relay) markSeen(id string) {
	now := time.Now()
	if len(rl.seen) > 1000 && now.Sub(rl.seenSwept) > time.Hour {
		for k, t := range rl.seen {
			if now.Sub(t) > seenFor {
				delete(rl.seen, k)
			}
		}
		rl.seenSwept = now
	}
	rl.seen[id] = now
}

func (rl *Relay) seenLately(id string) bool {
	rl.mu.Lock()
	defer rl.mu.Unlock()
	if rl.phones[id] != nil {
		return true
	}
	t, ok := rl.seen[id]
	return ok && time.Since(t) < seenFor
}
