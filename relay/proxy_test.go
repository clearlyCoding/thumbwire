package main

import (
	"io"
	"log"
	"net/http/httptest"
	"testing"
)

func TestClientIPBehindProxy(t *testing.T) {
	quiet := log.New(io.Discard, "", 0)
	direct := NewRelay(Config{Domain: "relay.example.com"}, quiet)
	proxied := NewRelay(Config{Domain: "relay.example.com", ProxyListen: "127.0.0.1:8080"}, quiet)

	r := httptest.NewRequest("GET", "/healthz", nil)
	r.RemoteAddr = "127.0.0.1:5555"
	r.Header.Set("X-Forwarded-For", "198.51.100.7")
	if got := proxied.clientIP(r); got != "198.51.100.7" {
		t.Errorf("behind proxy: got %s, want the forwarded address", got)
	}
	if got := direct.clientIP(r); got != "127.0.0.1" {
		t.Errorf("without -proxy-listen the header must be ignored, got %s", got)
	}
	r.Header.Set("X-Forwarded-For", "203.0.113.9, 198.51.100.8")
	if got := proxied.clientIP(r); got != "198.51.100.8" {
		t.Errorf("last entry is the proxy's own, got %s", got)
	}
	r2 := httptest.NewRequest("GET", "/healthz", nil)
	r2.RemoteAddr = "192.0.2.4:4444"
	r2.Header.Set("X-Forwarded-For", "198.51.100.7")
	if got := proxied.clientIP(r2); got != "192.0.2.4" {
		t.Errorf("a non-loopback peer can't choose its address, got %s", got)
	}
	r3 := httptest.NewRequest("GET", "/healthz", nil)
	r3.RemoteAddr = "127.0.0.1:5555"
	r3.Header.Set("X-Forwarded-For", "not an ip")
	if got := proxied.clientIP(r3); got != "127.0.0.1" {
		t.Errorf("a bad header falls back to the peer, got %s", got)
	}
	for addr, want := range map[string]bool{"127.0.0.1:8080": true, "[::1]:8080": true, "localhost:8080": true, ":8080": false, "0.0.0.0:8080": false, "10.0.0.1:80": false} {
		if isLoopbackAddr(addr) != want {
			t.Errorf("isLoopbackAddr(%q) = %v", addr, !want)
		}
	}
}
