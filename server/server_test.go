package server_test

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"messageapp/client"
	"messageapp/core"
	"messageapp/server"
)

type fakePush struct{ got chan string }

func (f fakePush) Wake(_ context.Context, t string) (bool, error) { f.got <- t; return false, nil }

type world struct {
	t        *testing.T
	dir      string
	srv      *server.Server
	http     *httptest.Server
	a, b     *client.Client
	recovery string
	push     fakePush
}

func must(t *testing.T, err error) {
	t.Helper()
	if err != nil {
		t.Fatal(err)
	}
}

func newClient(t *testing.T, name, url, chat, recipient string) *client.Client {
	t.Helper()
	id, err := core.NewIdentity()
	must(t, err)
	cs, err := core.MakeCard(id, core.NewID(), name)
	must(t, err)
	c := &client.Client{URL: url, Identity: id, Chat: chat, Recovery: recipient}
	must(t, json.Unmarshal([]byte(cs), &c.Card))
	return c
}

func newWorld(t *testing.T) *world {
	w := &world{t: t, dir: t.TempDir(), push: fakePush{make(chan string, 9)}}
	var err error
	w.srv, err = server.New(w.dir, w.push)
	must(t, err)
	w.http = httptest.NewServer(w.srv)
	t.Cleanup(func() { w.http.Close(); w.srv.Close() })
	w.recovery, err = core.NewRecoveryKey()
	must(t, err)
	r, err := core.RecoveryRecipient(w.recovery)
	must(t, err)
	chat := core.NewID()
	w.a, w.b = newClient(t, "Ada Example", w.http.URL, chat, r), newClient(t, "Ben Example", w.http.URL, chat, r)
	for _, c := range []*client.Client{w.a, w.b} {
		code, err := w.srv.NewCode()
		must(t, err)
		must(t, c.Join(code))
		c.Cards = []core.Card{w.a.Card, w.b.Card}
	}
	return w
}

func (w *world) text(c *client.Client, seq int64, s string) core.Message {
	w.t.Helper()
	m := core.Message{ID: core.NewID(), Type: "text", Seq: seq, At: time.Now().UnixMilli(), Text: s}
	must(w.t, c.Send(m, client.Outgoing{}))
	return m
}

func status(err error) (int, string) {
	var e *client.Error
	if errors.As(err, &e) {
		return e.Status, e.Code
	}
	return 0, ""
}

func want(t *testing.T, err error, st int, code string) {
	t.Helper()
	if s, c := status(err); s != st || c != code {
		t.Fatalf("got %v, want %d %s", err, st, code)
	}
}

func TestTextAndWakeUp(t *testing.T) {
	w := newWorld(t)
	must(t, w.b.Do("POST", "/v1/push", []byte(`{"token":"tok-b"}`), nil))
	must(t, w.a.Do("POST", "/v1/push", []byte(`{"token":"tok-a"}`), nil))
	w.text(w.a, 1, "Hello å 👋")
	if got := <-w.push.got; got != "tok-b" {
		t.Fatalf("woke %s", got)
	}
	ev, next, err := w.b.Events(0, 0)
	must(t, err)
	m, err := w.b.Open(ev[0])
	must(t, err)
	if m.Text != "Hello å 👋" || next != 1 {
		t.Fatalf("%+v next %d", m, next)
	}
	// A receipt doesn't wake anyone.
	must(t, w.b.Send(core.Message{ID: core.NewID(), Type: "receipt", State: "read", Seq: 1, IDs: []string{m.ID}}, client.Outgoing{Quiet: true}))
	select {
	case x := <-w.push.got:
		t.Fatalf("receipt woke %s", x)
	case <-time.After(100 * time.Millisecond):
	}
}

func TestRepeatedSendIsStoredOnce(t *testing.T) {
	w := newWorld(t)
	raw, _ := json.Marshal(core.Message{ID: core.NewID(), Chat: w.a.Chat, Device: w.a.Card.Device, Type: "text", Seq: 1, Text: "x"})
	cards, _ := json.Marshal(w.a.Cards)
	data, err := core.SealMessage(w.a.Identity, string(cards), w.a.Recovery, string(raw))
	must(t, err)
	o := client.Outgoing{ID: core.NewID(), Data: data}
	must(t, w.a.Post(o))
	must(t, w.a.Post(o))
	ev, _, _ := w.b.Events(0, 0)
	if len(ev) != 1 {
		t.Fatalf("%d copies", len(ev))
	}
	o.Data = append([]byte{}, append(data, 1)...)
	want(t, w.a.Post(o), 409, "taken")
	// The other phone can't take over an ID either.
	o.Data = data
	want(t, w.b.Post(o), 409, "taken")
	// The server claims an ID that isn't the signed one: refused by the phone.
	if _, err := w.b.Open(ev[0]); err == nil {
		t.Fatal("accepted a message under the wrong ID")
	}
}

func TestPhotoResumesAndOpensWithPlainAge(t *testing.T) {
	w := newWorld(t)
	photo := bytes.Repeat([]byte("made-up picture "), 200_000) // 3.2 MB
	cards, _ := json.Marshal(w.a.Cards)
	sealed, err := core.SealFile(string(cards), w.a.Recovery, photo)
	must(t, err)
	f := core.File{ID: core.NewID(), Size: int64(len(photo)), SHA256: core.SHA256(photo)}
	path := func(off string) string {
		return "/v1/blobs/" + f.ID + "?offset=" + off + "&total=" + jsonNum(len(sealed)) + "&sha256=" + core.SHA256(sealed)
	}
	must(t, w.a.Do("POST", path("0"), sealed[:1<<20], nil))
	// The answer got lost and the phone repeats the part.
	err = w.a.Do("POST", path("0"), sealed[:1<<20], nil)
	want(t, err, 409, "offset")
	if e := err.(*client.Error); e.Received != 1<<20 {
		t.Fatal(e)
	}
	// The message can't be sent before its photo.
	m := core.Message{ID: core.NewID(), Type: "photo", Seq: 1, Photo: &core.Photo{Full: f, Thumb: f, Mime: "image/jpeg"}}
	want(t, w.a.Send(m, client.Outgoing{Blobs: []string{f.ID}}), 409, "missing_file")
	// The server restarts in the middle.
	w.restart()
	var st struct{ Received int }
	must(t, w.a.Do("GET", "/v1/blobs/"+f.ID+"/status", nil, &st))
	for off := st.Received; off < len(sealed); off += 1 << 20 {
		must(t, w.a.Do("POST", path(jsonNum(off)), sealed[off:min(off+1<<20, len(sealed))], nil))
	}
	must(t, w.a.Send(m, client.Outgoing{Blobs: []string{f.ID}}))
	got, err := w.b.Download(f)
	must(t, err)
	if !bytes.Equal(got, photo) {
		t.Fatal("photo differs")
	}

	// Nothing readable is stored on the server.
	filepath.Walk(w.dir, func(p string, i os.FileInfo, _ error) error {
		if !i.IsDir() {
			raw, _ := os.ReadFile(p)
			for _, s := range []string{"made-up picture", "Ada Example", "Ben Example", w.recovery} {
				if bytes.Contains(raw, []byte(s)) {
					t.Errorf("%s contains %q", p, s)
				}
			}
		}
		return nil
	})

	// The ordinary age program and the paper key are enough.
	ageBin, err := exec.LookPath("age")
	if err != nil {
		t.Skip("age program not installed")
	}
	key := filepath.Join(t.TempDir(), "key")
	must(t, os.WriteFile(key, []byte(w.recovery), 0o600))
	out, err := exec.Command(ageBin, "-d", "-i", key, filepath.Join(w.dir, "blobs", f.ID+".age")).Output()
	must(t, err)
	if !bytes.Equal(out, photo) {
		t.Fatal("age gives a different photo")
	}
}

func jsonNum(n int) string { b, _ := json.Marshal(n); return string(b) }

func (w *world) restart() {
	w.t.Helper()
	w.http.Close()
	must(w.t, w.srv.Close())
	var err error
	w.srv, err = server.New(w.dir, w.push)
	must(w.t, err)
	w.http = httptest.NewServer(w.srv)
	w.a.URL, w.b.URL = w.http.URL, w.http.URL
}

func TestDamagedUploadStartsAgain(t *testing.T) {
	w := newWorld(t)
	id, data := core.NewID(), []byte("abcdef")
	p := "/v1/blobs/" + id + "?offset=0&total=6&sha256=" + core.SHA256(data)
	want(t, w.a.Do("POST", p, []byte("abcdeX"), nil), 422, "damaged")
	must(t, w.a.Do("POST", p, data, nil))
	want(t, w.b.Do("POST", p, data, nil), 409, "taken")
}

func TestDelete(t *testing.T) {
	w := newWorld(t)
	f, err := w.a.Upload([]byte("picture"))
	must(t, err)
	m := core.Message{ID: core.NewID(), Type: "photo", Seq: 1, Photo: &core.Photo{Full: f, Thumb: f, Mime: "image/jpeg"}}
	must(t, w.a.Send(m, client.Outgoing{Blobs: []string{f.ID}}))
	del := func(c *client.Client, seq int64) {
		must(t, c.Send(core.Message{ID: core.NewID(), Type: "delete", Seq: seq, Refs: []core.Ref{{ID: m.ID, Device: w.a.Card.Device, Seq: 1}}}, client.Outgoing{Quiet: true, Deletes: []string{m.ID}}))
	}
	del(w.b, 1) // only the sender can delete
	if _, err := w.b.Download(f); err != nil {
		t.Fatal(err)
	}
	del(w.a, 2)
	_, err = w.b.Download(f)
	want(t, err, 404, "missing")
	ev, _, _ := w.b.Events(0, 0)
	if len(ev) != 2 {
		t.Fatalf("%d events left", len(ev))
	}
	for _, p := range []string{"events/" + m.ID, "blobs/" + f.ID} {
		if _, err := os.Stat(filepath.Join(w.dir, p+".age")); err == nil {
			t.Fatal("still on disk: " + p)
		}
	}
}

func TestStrangersAreRefused(t *testing.T) {
	w := newWorld(t)
	x := newClient(t, "Eve", w.http.URL, w.a.Chat, w.a.Recovery)
	x.Cards = w.a.Cards
	_, _, err := x.Events(0, 0)
	want(t, err, 401, "unknown_device")
	want(t, x.Join("guess"), 403, "code")
	code, _ := w.srv.NewCode()
	must(t, x.Join(code))
	must(t, x.Join(code)) // same phone asks again after losing the answer
	y := newClient(t, "Eve", w.http.URL, w.a.Chat, w.a.Recovery)
	want(t, y.Join(code), 403, "code")

	// Even a registered stranger isn't trusted by the phones, nor can it read.
	must(t, x.Send(core.Message{ID: core.NewID(), Type: "text", Seq: 1, Text: "It's me, Ada"}, client.Outgoing{}))
	ev, _, _ := w.b.Events(0, 0)
	if _, err := w.b.Open(ev[0]); err == nil || !strings.Contains(err.Error(), "unknown") {
		t.Fatalf("stranger accepted: %v", err)
	}
	w.text(w.a, 1, "secret")
	ev, _, _ = x.Events(1, 0)
	if _, err := x.Open(ev[0]); err == nil {
		t.Fatal("stranger could read")
	}

	// Removed: shut out at once, also in the middle of a waiting call, and so is
	// anyone it has invited.
	left, _ := w.srv.NewCode()
	_, last, _ := x.Events(0, 0)
	waiting := make(chan error)
	go func() { _, _, err := x.Events(last, 20); waiting <- err }()
	time.Sleep(200 * time.Millisecond)
	must(t, w.a.Do("DELETE", "/v1/devices/"+x.Card.Device, nil, nil))
	_, _, err = x.Events(0, 0)
	want(t, err, 401, "unknown_device")
	want(t, x.Join(code), 403, "code")
	select {
	case err := <-waiting:
		want(t, err, 401, "unknown_device")
	case <-time.After(5 * time.Second):
		t.Fatal("the removed phone is still listening")
	}
	want(t, newClient(t, "Mallory", w.http.URL, w.a.Chat, w.a.Recovery).Join(left), 403, "code")
	w.text(w.a, 2, "still works")
}

func TestStolenIdentityFieldsAreRefused(t *testing.T) {
	w := newWorld(t)
	x := newClient(t, "Eve", w.http.URL, w.a.Chat, w.a.Recovery)
	x.Card.Device = w.a.Card.Device // claims to be Ada, signs with another key
	_, _, err := x.Events(0, 0)
	want(t, err, 401, "signature")
}

func TestReplayIsRefused(t *testing.T) {
	w := newWorld(t)
	var req *http.Request
	w.a.HTTP = &http.Client{Transport: rt(func(r *http.Request) (*http.Response, error) {
		req = r.Clone(context.Background())
		return http.DefaultTransport.RoundTrip(r)
	})}
	_, _, err := w.a.Events(0, 0)
	must(t, err)
	req.Body = nil
	resp, err := http.DefaultTransport.RoundTrip(req)
	must(t, err)
	if resp.StatusCode != 401 {
		t.Fatalf("replay got %d", resp.StatusCode)
	}
}

type rt func(*http.Request) (*http.Response, error)

func (f rt) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

func TestOpenChatHearsAtOnce(t *testing.T) {
	w := newWorld(t)
	go func() { time.Sleep(200 * time.Millisecond); w.text(w.a, 1, "hi") }()
	start := time.Now()
	ev, _, err := w.b.Events(0, 20)
	must(t, err)
	if len(ev) != 1 || time.Since(start) > 5*time.Second {
		t.Fatalf("%d events after %v", len(ev), time.Since(start))
	}
}
