// Package server stores and passes on encrypted messages. It never holds a key
// that can open them. It runs on the Raspberry Pi, and inside the app for the
// test partner's chat.
package server

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"messageapp/core"
)

const (
	maxChunk    = 2 << 20
	maxJoin     = 16 << 10
	maxBody     = 1 << 20
	maxBlob     = core.MaxFile + 1<<20 // encryption adds a little
	clockWindow = 5 * time.Minute
	maxWait     = 50 * time.Second
	codeLife    = 30 * time.Minute
)

// Pusher wakes a phone. The signal carries no content.
type Pusher interface {
	Wake(ctx context.Context, token string) (gone bool, err error)
}

// Server is an http.Handler.
type Server struct {
	store *store
	push  Pusher
	mux   *http.ServeMux
	now   func() time.Time

	mu      sync.Mutex
	nonces  map[string]time.Time
	changed chan struct{} // closed and replaced when there is a new event
	joins   []time.Time
}

// New opens the data folder. push may be nil.
func New(dir string, push Pusher) (*Server, error) {
	st, err := openStore(dir)
	if err != nil {
		return nil, err
	}
	s := &Server{store: st, push: push, now: time.Now, mux: http.NewServeMux(),
		nonces: map[string]time.Time{}, changed: make(chan struct{})}
	s.mux.HandleFunc("GET /v1/health", func(w http.ResponseWriter, r *http.Request) { reply(w, 200, map[string]any{"ok": true}) })
	s.mux.HandleFunc("POST /v1/join", s.join)
	s.handle("POST /v1/invites", s.invite)
	s.handle("POST /v1/push", s.setPush)
	s.handle("GET /v1/devices", s.listDevices)
	s.handle("DELETE /v1/devices/{id}", s.removeDevice)
	s.handle("POST /v1/blobs/{id}", s.putBlob)
	s.handle("GET /v1/blobs/{id}/status", s.blobStatus)
	s.handle("GET /v1/blobs/{id}", s.getBlob)
	s.handle("POST /v1/events", s.postEvent)
	s.handle("GET /v1/events", s.getEvents)
	s.handle("GET /v1/headers", s.getHeaders)
	s.handle("POST /v1/headers", s.someHeaders)
	return s, nil
}

func (s *Server) Close() error { return s.store.close() }

func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) { s.mux.ServeHTTP(w, r) }

// Devices returns how many devices are registered.
func (s *Server) Devices() int {
	ds, _ := s.store.devices()
	return len(ds)
}

// NewCode makes a setup code that works once and expires.
func (s *Server) NewCode() (string, error) {
	b := make([]byte, 16)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	code := base64.RawURLEncoding.EncodeToString(b)
	return code, s.store.addCode(hashCode(code), s.now().Add(codeLife))
}

// RemoveDevice shuts a lost phone out. It is also available as a command on
// the Pi, for when both phones are lost.
func (s *Server) RemoveDevice(id string) error {
	err := s.store.removeDevice(id, s.now())
	s.announce() // ends its waiting call at once
	return err
}

// announce tells every waiting call that something has changed.
func (s *Server) announce() {
	s.mu.Lock()
	close(s.changed)
	s.changed = make(chan struct{})
	s.mu.Unlock()
}

func hashCode(c string) string {
	h := sha256.Sum256([]byte(c))
	return hex.EncodeToString(h[:])
}

func reply(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	json.NewEncoder(w).Encode(v)
}

func fail(w http.ResponseWriter, status int, code string) {
	reply(w, status, map[string]any{"error": code})
}

func (s *Server) internal(w http.ResponseWriter, err error) {
	log.Printf("error: %v", err)
	fail(w, 500, "storage")
}

type authed func(w http.ResponseWriter, r *http.Request, d *device, body []byte)

func (s *Server) handle(pattern string, h authed) {
	s.mux.HandleFunc(pattern, func(w http.ResponseWriter, r *http.Request) {
		d, err := s.store.device(r.Header.Get("X-Device"))
		if err != nil {
			s.internal(w, err)
			return
		}
		if d == nil || d.RemovedAt != 0 {
			fail(w, 401, "unknown_device")
			return
		}
		limit := int64(maxBody)
		if r.Method == "POST" && strings.HasPrefix(r.URL.Path, "/v1/blobs/") {
			limit = maxChunk
		}
		body, ok := s.checkSigned(w, r, d.Sign, limit)
		if !ok {
			return
		}
		h(w, r, d, body)
	})
}

// checkSigned verifies the signature before it reads the body, so that
// strangers can't make the server do any work.
func (s *Server) checkSigned(w http.ResponseWriter, r *http.Request, signKey string, limit int64) ([]byte, bool) {
	ms, _ := strconv.ParseInt(r.Header.Get("X-Time"), 10, 64)
	nonce, hash := r.Header.Get("X-Nonce"), r.Header.Get("X-Body")
	if len(nonce) < 16 || len(nonce) > 64 ||
		!core.VerifyRequest(signKey, r.Header.Get("X-Signature"), r.Method, r.URL.RequestURI(), ms, nonce, hash) {
		fail(w, 401, "signature")
		return nil, false
	}
	now := s.now()
	if diff := now.Sub(time.UnixMilli(ms)); diff > clockWindow || diff < -clockWindow {
		reply(w, 401, map[string]any{"error": "clock", "now": now.UnixMilli()})
		return nil, false
	}
	if !s.freshNonce(signKey+nonce, now) {
		fail(w, 401, "repeated")
		return nil, false
	}
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, limit))
	if err != nil {
		var tooBig *http.MaxBytesError
		if errors.As(err, &tooBig) {
			fail(w, 413, "too_large")
		} else {
			fail(w, 400, "body")
		}
		return nil, false
	}
	if core.SHA256(body) != hash {
		fail(w, 400, "body")
		return nil, false
	}
	return body, true
}

func (s *Server) freshNonce(n string, now time.Time) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if len(s.nonces) > 5000 {
		for k, t := range s.nonces {
			if now.After(t) {
				delete(s.nonces, k)
			}
		}
	}
	if t, ok := s.nonces[n]; ok && now.Before(t) {
		return false
	}
	s.nonces[n] = now.Add(2 * clockWindow)
	return true
}

func (s *Server) allowJoin(now time.Time) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	keep := s.joins[:0]
	for _, t := range s.joins {
		if now.Sub(t) < time.Minute {
			keep = append(keep, t)
		}
	}
	s.joins = keep
	if len(s.joins) >= 20 {
		return false
	}
	s.joins = append(s.joins, now)
	return true
}

func (s *Server) join(w http.ResponseWriter, r *http.Request) {
	if !s.allowJoin(s.now()) {
		fail(w, 429, "slow_down")
		return
	}
	// The key that signs is itself in the body, so read a small body first.
	raw, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxJoin))
	var in struct {
		Code, Person, Age, Sign string
		Hello                   []byte
	}
	if err != nil || json.Unmarshal(raw, &in) != nil || !core.ValidID(in.Person) {
		fail(w, 400, "body")
		return
	}
	r.Body = io.NopCloser(strings.NewReader(string(raw)))
	if _, ok := s.checkSigned(w, r, in.Sign, maxJoin); !ok {
		return
	}
	d := &device{ID: core.DeviceIDFor(in.Age, in.Sign), Person: in.Person, Sign: in.Sign, JoinedAt: s.now().UnixMilli(), Hello: in.Hello}
	ok, err := s.store.join(hashCode(in.Code), d, s.now())
	if err != nil {
		s.internal(w, err)
		return
	}
	if !ok {
		fail(w, 403, "code")
		return
	}
	reply(w, 200, map[string]any{"device": d.ID, "cursor": d.Cursor})
}

func (s *Server) invite(w http.ResponseWriter, r *http.Request, d *device, _ []byte) {
	code, err := s.NewCode()
	if err != nil {
		s.internal(w, err)
		return
	}
	reply(w, 200, map[string]any{"code": code})
}

func (s *Server) setPush(w http.ResponseWriter, r *http.Request, d *device, body []byte) {
	var in struct{ Token string }
	if json.Unmarshal(body, &in) != nil || len(in.Token) > 4096 {
		fail(w, 400, "body")
		return
	}
	if err := s.store.setPush(d.ID, in.Token); err != nil {
		s.internal(w, err)
		return
	}
	reply(w, 200, map[string]any{"ok": true})
}

func (s *Server) listDevices(w http.ResponseWriter, r *http.Request, d *device, _ []byte) {
	ds, err := s.store.devices()
	if err != nil {
		s.internal(w, err)
		return
	}
	out := []map[string]any{}
	for _, x := range ds {
		out = append(out, map[string]any{"id": x.ID, "person": x.Person, "joinedAt": x.JoinedAt, "hello": x.Hello})
	}
	reply(w, 200, map[string]any{"devices": out})
}

func (s *Server) removeDevice(w http.ResponseWriter, r *http.Request, d *device, _ []byte) {
	if err := s.RemoveDevice(r.PathValue("id")); err != nil {
		s.internal(w, err)
		return
	}
	reply(w, 200, map[string]any{"ok": true})
}

func (s *Server) putBlob(w http.ResponseWriter, r *http.Request, d *device, body []byte) {
	id, q := r.PathValue("id"), r.URL.Query()
	offset, err1 := strconv.ParseInt(q.Get("offset"), 10, 64)
	total, err2 := strconv.ParseInt(q.Get("total"), 10, 64)
	sum := q.Get("sha256")
	if !core.ValidID(id) || err1 != nil || err2 != nil || offset < 0 || total < 1 || len(sum) != 64 || len(body) == 0 {
		fail(w, 400, "request")
		return
	}
	if total > maxBlob {
		fail(w, 413, "too_large")
		return
	}
	received, complete, err := s.store.putChunk(id, d, offset, total, sum, body)
	switch {
	case errors.Is(err, errOffset):
		reply(w, 409, map[string]any{"error": "offset", "received": received, "complete": complete})
	case errors.Is(err, errDamaged):
		fail(w, 422, "damaged")
	case errors.Is(err, errTaken):
		fail(w, 409, "taken")
	case err != nil:
		s.internal(w, err)
	default:
		reply(w, 200, map[string]any{"received": received, "complete": complete})
	}
}

func (s *Server) blobStatus(w http.ResponseWriter, r *http.Request, d *device, _ []byte) {
	id := r.PathValue("id")
	if !core.ValidID(id) {
		fail(w, 400, "request")
		return
	}
	received, complete, err := s.store.blobStatus(id)
	if err != nil {
		s.internal(w, err)
		return
	}
	reply(w, 200, map[string]any{"received": received, "complete": complete})
}

func (s *Server) getBlob(w http.ResponseWriter, r *http.Request, d *device, _ []byte) {
	id := r.PathValue("id")
	if !core.ValidID(id) {
		fail(w, 400, "request")
		return
	}
	f, err := s.store.openBlob(id)
	if err != nil {
		s.internal(w, err)
		return
	}
	if f == nil {
		fail(w, 404, "missing")
		return
	}
	defer f.Close()
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("Cache-Control", "no-store")
	http.ServeContent(w, r, "", time.Time{}, f)
}

// getHeaders lists the locks of everything after a cursor, so that a phone can
// pass the history on to a new phone without fetching all of it.
func (s *Server) getHeaders(w http.ResponseWriter, r *http.Request, d *device, _ []byte) {
	after, err := strconv.ParseUint(r.URL.Query().Get("after"), 10, 64)
	if err != nil {
		fail(w, 400, "request")
		return
	}
	hs, next, more, err := s.store.headers(after, 500)
	if err != nil {
		s.internal(w, err)
		return
	}
	reply(w, 200, map[string]any{"headers": hs, "next": next, "more": more})
}

// someHeaders does the same for the events that are asked for.
func (s *Server) someHeaders(w http.ResponseWriter, r *http.Request, d *device, body []byte) {
	var in struct{ IDs []string }
	if json.Unmarshal(body, &in) != nil || len(in.IDs) > 1000 {
		fail(w, 400, "body")
		return
	}
	hs, err := s.store.headersOf(in.IDs)
	if err != nil {
		s.internal(w, err)
		return
	}
	reply(w, 200, map[string]any{"headers": hs})
}

type eventIn struct {
	ID      string   `json:"id"`
	Quiet   bool     `json:"quiet"`
	Blobs   []string `json:"blobs"`
	Deletes []string `json:"deletes"`
	Saved   []string `json:"saved"`
	Data    []byte   `json:"data"`
}

func (s *Server) postEvent(w http.ResponseWriter, r *http.Request, d *device, body []byte) {
	var in eventIn
	if json.Unmarshal(body, &in) != nil || !core.ValidID(in.ID) || len(in.Data) == 0 {
		fail(w, 400, "body")
		return
	}
	for _, id := range append(append(append([]string{}, in.Blobs...), in.Deletes...), in.Saved...) {
		if !core.ValidID(id) {
			fail(w, 400, "body")
			return
		}
	}
	at := s.now()
	isNew, err := s.store.addEvent(&in, d, at)
	switch {
	case errors.Is(err, errNoBlob):
		fail(w, 409, "missing_file")
		return
	case errors.Is(err, errTaken):
		fail(w, 409, "taken")
		return
	case err != nil:
		s.internal(w, err)
		return
	}
	reply(w, 200, map[string]any{"at": at.UnixMilli()})
	if !isNew {
		return
	}
	s.announce()
	if !in.Quiet {
		go s.wake(d)
	}
}

func (s *Server) wake(from *device) {
	if s.push == nil {
		return
	}
	ds, err := s.store.devices()
	if err != nil {
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	for _, d := range ds {
		if d.Person == from.Person || d.Push == "" {
			continue
		}
		gone, err := s.push.Wake(ctx, d.Push)
		if err != nil {
			log.Printf("wake-up signal failed: %v", err)
		}
		if gone {
			s.store.clearPush(d.ID, d.Push)
		}
	}
}

type eventOut struct {
	Cursor uint64 `json:"cursor"`
	ID     string `json:"id"`
	Device string `json:"device"`
	At     int64  `json:"at"`
	Data   []byte `json:"data"`
}

// getEvents returns events after a cursor. With wait, it holds the call until
// there is something new, which keeps an open chat up to date.
func (s *Server) getEvents(w http.ResponseWriter, r *http.Request, d *device, _ []byte) {
	after, err := strconv.ParseUint(r.URL.Query().Get("after"), 10, 64)
	if err != nil {
		fail(w, 400, "request")
		return
	}
	secs, _ := strconv.Atoi(r.URL.Query().Get("wait"))
	wait := min(time.Duration(max(secs, 0))*time.Second, maxWait)
	timer := time.NewTimer(wait)
	defer timer.Stop()
	for {
		s.mu.Lock()
		changed := s.changed
		s.mu.Unlock()
		events, next, more, err := s.store.events(after, 100, 4<<20)
		if err != nil {
			s.internal(w, err)
			return
		}
		// The device may have been removed while it was waiting.
		if now, err := s.store.device(d.ID); err != nil {
			s.internal(w, err)
			return
		} else if now == nil || now.RemovedAt != 0 {
			fail(w, 401, "unknown_device")
			return
		}
		if len(events) > 0 || wait == 0 {
			reply(w, 200, map[string]any{"events": events, "next": next, "more": more})
			return
		}
		select {
		case <-changed:
		case <-timer.C:
			wait = 0
		case <-r.Context().Done():
			return
		}
	}
}
