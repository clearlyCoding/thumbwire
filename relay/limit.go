package main

import (
	"sync"
	"time"
)

// bucket is a token bucket: n tokens per period, refilled continuously.
type bucket struct {
	mu     sync.Mutex
	tokens float64
	max    float64
	rate   float64 // tokens per second
	last   time.Time
}

func newBucket(n int, per time.Duration) *bucket {
	return &bucket{tokens: float64(n), max: float64(n), rate: float64(n) / per.Seconds(), last: time.Now()}
}

func (b *bucket) take() bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	now := time.Now()
	b.tokens += now.Sub(b.last).Seconds() * b.rate
	if b.tokens > b.max {
		b.tokens = b.max
	}
	b.last = now
	if b.tokens < 1 {
		return false
	}
	b.tokens--
	return true
}

// limiter keeps one bucket per key (a client IP), forgetting idle keys.
type limiter struct {
	mu      sync.Mutex
	n       int
	per     time.Duration
	buckets map[string]*bucket
	swept   time.Time
}

func newLimiter(n int, per time.Duration) *limiter {
	return &limiter{n: n, per: per, buckets: map[string]*bucket{}, swept: time.Now()}
}

func (l *limiter) allow(key string) bool {
	l.mu.Lock()
	if time.Since(l.swept) > 10*time.Minute {
		for k, b := range l.buckets {
			b.mu.Lock()
			idle := time.Since(b.last) > 2*l.per
			b.mu.Unlock()
			if idle {
				delete(l.buckets, k)
			}
		}
		l.swept = time.Now()
	}
	b := l.buckets[key]
	if b == nil {
		b = newBucket(l.n, l.per)
		l.buckets[key] = b
	}
	l.mu.Unlock()
	return b.take()
}
