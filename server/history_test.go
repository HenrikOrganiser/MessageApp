package server_test

import (
	"encoding/json"
	"testing"

	"messageapp/client"
	"messageapp/core"
)

func asJSON(t *testing.T, v any) string {
	t.Helper()
	b, err := json.Marshal(v)
	must(t, err)
	return string(b)
}

// A phone is lost. The person joins again on a new one, helped by the other.
func TestNewPhoneGetsTheHistory(t *testing.T) {
	w := newWorld(t)
	keys := map[*client.Client]string{}
	for _, c := range []*client.Client{w.a, w.b} {
		k, err := core.NewHiddenKey()
		must(t, err)
		keys[c] = k
		c.Card.Hidden, err = core.HiddenRecipient(k)
		must(t, err)
	}
	w.a.Cards = []core.Card{w.a.Card, w.b.Card}
	w.b.Cards = w.a.Cards

	w.text(w.b, 1, "From the phone that will be lost")
	secret, err := core.SealHidden(asJSON(t, w.a.Cards), w.a.Recovery, `["4711"]`)
	must(t, err)
	door := core.Message{ID: core.NewID(), Type: "text", Seq: 1, Text: "The code is " + core.HiddenMark, Hidden: secret}
	must(t, w.a.Send(door, client.Outgoing{}))
	picture := []byte("a made-up picture")
	f, err := w.b.Upload(picture)
	must(t, err)
	must(t, w.b.Send(core.Message{ID: core.NewID(), Type: "file", Seq: 2, Doc: &core.Doc{File: f, Name: "made-up.txt"}}, client.Outgoing{Blobs: []string{f.ID}}))

	// Lost, and shut out.
	must(t, w.a.Do("DELETE", "/v1/devices/"+w.b.Card.Device, nil, nil))

	// The code goes from screen to camera, and not through the server.
	code, err := w.srv.NewCode()
	must(t, err)
	text, err := core.EncodeSetup(asJSON(t, core.Setup{URL: "https://pi.example", Code: code, Chat: w.a.Chat, Recovery: w.a.Recovery, Cards: []core.Card{w.a.Card},
		Secret: core.NewID(), Who: &core.Who{Person: w.b.Card.Person, Name: w.b.Card.Name}}))
	must(t, err)
	text, err = core.DecodeSetup(text)
	must(t, err)
	var s core.Setup
	must(t, json.Unmarshal([]byte(text), &s))

	n := newClient(t, s.Who.Name, w.http.URL, s.Chat, s.Recovery)
	n.Card.Person = s.Who.Person
	newKey, err := core.NewHiddenKey()
	must(t, err)
	n.Card.Hidden, err = core.HiddenRecipient(newKey)
	must(t, err)
	cursor, err := n.JoinAs(s)
	must(t, err)
	if again, err := n.JoinAs(s); err != nil || again != cursor || cursor != 3 {
		t.Fatal(cursor, again, err)
	}
	ev, _, err := n.Events(0, 0)
	must(t, err)
	n.Cards = []core.Card{w.a.Card, w.b.Card, n.Card}
	if _, err := n.Open(ev[0]); err == nil {
		t.Fatal("opened before it was let in")
	}

	// The helper sees who it is, if the secret fits.
	var list struct {
		Devices []struct {
			ID, Person string
			Hello      []byte
		}
	}
	must(t, w.a.Do("GET", "/v1/devices", nil, &list))
	var card string
	for _, d := range list.Devices {
		if len(d.Hello) == 0 {
			continue
		}
		if _, err := core.OpenHello(w.a.Identity, core.NewID(), d.ID, d.Person, d.Hello); err == nil {
			t.Fatal("any secret will do")
		}
		if _, err := core.OpenHello(w.a.Identity, s.Secret, w.b.Card.Device, d.Person, d.Hello); err == nil {
			t.Fatal("the server can swap the phone")
		}
		card, err = core.OpenHello(w.a.Identity, s.Secret, d.ID, d.Person, d.Hello)
		must(t, err)
	}
	if card != asJSON(t, n.Card) {
		t.Fatal("wrong card: " + card)
	}

	h, err := core.NewHistoryMaker(w.a.Identity, keys[w.a], card, asJSON(t, append(w.a.Cards, n.Card)), w.a.Recovery)
	must(t, err)
	for after, more := uint64(0), true; more; {
		var page json.RawMessage
		page, after, more, err = w.a.Headers(after)
		must(t, err)
		must(t, h.AddHeaders(page))
	}
	if h.Count() != 4 {
		t.Fatalf("%d keys", h.Count())
	}
	must(t, h.AddHidden(door.ID, secret))
	w.a.Cards = []core.Card{w.a.Card, n.Card}
	file, err := w.a.Upload(h.Bytes())
	must(t, err)
	must(t, w.a.Send(core.Message{ID: core.NewID(), Type: "history", Seq: 2, To: n.Card.Device, File: &file}, client.Outgoing{Quiet: true, Blobs: []string{file.ID}}))

	// The new phone reads everything, with the right senders.
	n.Cards = []core.Card{w.a.Card}
	late, _, err := n.Events(cursor, 0)
	must(t, err)
	m, err := n.Open(late[0])
	must(t, err)
	got, err := n.ReadHistory(*m.File)
	must(t, err)
	n.Cards = got.Cards
	first, err := n.OpenOld(got, ev[0])
	must(t, err)
	if first.Text != "From the phone that will be lost" || first.Device != w.b.Card.Device {
		t.Fatal(first)
	}
	if s, err := core.OpenHidden(newKey, got.Hidden[door.ID]); err != nil || s != `["4711"]` {
		t.Fatal(s, err)
	}
	doc, err := n.OpenOld(got, ev[2])
	must(t, err)
	var raw []byte
	must(t, n.Do("GET", "/v1/blobs/"+doc.Doc.File.ID, nil, &raw))
	if b, err := core.OpenOldFile(got.Keys[doc.Doc.File.ID], raw, doc.Doc.File.SHA256); err != nil || string(b) != string(picture) {
		t.Fatal(string(b), err)
	}
	if _, err := n.Open(ev[1]); err == nil {
		t.Fatal("the key for everything was passed on")
	}

	// It can help the next new phone in turn, with what it can't open by its own key.
	h, err = core.NewHistoryMaker(n.Identity, newKey, card, asJSON(t, n.Cards), w.a.Recovery)
	must(t, err)
	for id, key := range got.Keys {
		must(t, h.AddOld(id, key))
	}
	if h.Count() != 4 || h.AddOld(door.ID, "short") == nil {
		t.Fatalf("%d keys", h.Count())
	}

	// And the lost one still can't.
	_, _, err = w.b.Events(0, 0)
	want(t, err, 401, "unknown_device")
}
