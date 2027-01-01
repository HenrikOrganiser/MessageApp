package testpartner

import (
	"encoding/json"
	"strings"
	"testing"
	"time"

	"messageapp/client"
	"messageapp/core"
)

func TestWholeConversation(t *testing.T) {
	dir := t.TempDir()
	p, err := Start(dir)
	if err != nil {
		t.Fatal(err)
	}
	p.Pace = 10
	defer func() { p.Stop() }()

	// The phone's side of the setup.
	text, err := p.SetupCode()
	if err != nil {
		t.Fatal(err)
	}
	raw, err := core.DecodeSetup(text)
	if err != nil {
		t.Fatal(err)
	}
	var s core.Setup
	json.Unmarshal([]byte(raw), &s)
	id, _ := core.NewIdentity()
	card, _ := core.MakeCard(id, core.NewID(), "Me")
	me := &client.Client{URL: s.URL, Identity: id, Chat: s.Chat, Recovery: s.Recovery}
	json.Unmarshal([]byte(card), &me.Card)
	me.Cards = append(s.Cards, me.Card)
	if err := me.Join(s.Code); err != nil {
		t.Fatal(err)
	}
	mine, _ := json.Marshal(core.Setup{Cards: []core.Card{me.Card}})
	code, _ := core.EncodeSetup(string(mine))
	if err := p.Accept(code); err != nil {
		t.Fatal(err)
	}

	var cursor uint64
	var seen []string
	next := func(want string) *core.Message {
		t.Helper()
		for deadline := time.Now().Add(20 * time.Second); time.Now().Before(deadline); {
			ev, n, err := me.Events(cursor, 5)
			if err != nil {
				t.Fatal(err)
			}
			for _, e := range ev {
				if e.Device == me.Card.Device {
					cursor = e.Cursor
					continue
				}
				m, err := me.Open(e)
				if err != nil {
					t.Fatal(err)
				}
				cursor = e.Cursor
				seen = append(seen, m.Type+m.State)
				if m.Type+m.State == want {
					return m
				}
			}
			if len(ev) == 0 {
				cursor = n
			}
		}
		t.Fatalf("no %s, only %v", want, seen)
		return nil
	}

	first := core.Message{ID: core.NewID(), Type: "text", Seq: 1, At: 1, Text: "Hello"}
	if err := me.Send(first, client.Outgoing{}); err != nil {
		t.Fatal(err)
	}
	if m := next("receiptdelivered"); m.IDs[0] != first.ID {
		t.Fatal(m)
	}
	next("receiptread")
	next("text")

	// The Pi is off: nothing gets through. Then it comes back.
	p.SetOff(true)
	m2 := core.Message{ID: core.NewID(), Type: "text", Seq: 2, At: 2, Text: "send a photo"}
	if err := me.Send(m2, client.Outgoing{}); err == nil {
		t.Fatal("sent although the Pi is off")
	}
	if err := p.SetOff(false); err != nil {
		t.Fatal(err)
	}
	if err := me.Send(m2, client.Outgoing{}); err != nil {
		t.Fatal(err)
	}
	ph := next("photo").Photo
	if d, err := me.Download(ph.Full); err != nil || len(d) < 10_000 {
		t.Fatal(len(d), err)
	}

	m3 := core.Message{ID: core.NewID(), Type: "text", Seq: 3, At: 3, Text: "please react"}
	if err := me.Send(m3, client.Outgoing{}); err != nil {
		t.Fatal(err)
	}
	if r := next("reaction"); r.IDs[0] != m3.ID || r.Emoji == "" {
		t.Fatal(r)
	}

	m4 := core.Message{ID: core.NewID(), Type: "text", Seq: 4, At: 4, Text: "voice"}
	if err := me.Send(m4, client.Outgoing{}); err != nil {
		t.Fatal(err)
	}
	v := next("voice").Voice
	d, err := me.Download(v.File)
	if err != nil || string(d[:4]) != "RIFF" || v.Ms != 4000 {
		t.Fatal(v, err)
	}
	f, err := me.Upload(d)
	if err != nil {
		t.Fatal(err)
	}
	m5 := core.Message{ID: core.NewID(), Type: "voice", Seq: 5, At: 5, Voice: &core.Voice{File: f, Ms: 4000, Mime: "audio/wav"}}
	if err := me.Send(m5, client.Outgoing{Blobs: []string{f.ID}}); err != nil {
		t.Fatal(err)
	}
	if m := next("text"); !strings.Contains(m.Text, "4 seconds") {
		t.Fatal(m.Text)
	}

	m6 := core.Message{ID: core.NewID(), Type: "text", Seq: 6, At: 6, Text: "a PDF"}
	if err := me.Send(m6, client.Outgoing{}); err != nil {
		t.Fatal(err)
	}
	doc := next("file").Doc
	if d, err = me.Download(doc.File); err != nil || string(d[:5]) != "%PDF-" || doc.Name != "Test document.pdf" {
		t.Fatal(doc, err)
	}
	if f, err = me.Upload(d); err != nil {
		t.Fatal(err)
	}
	m7 := core.Message{ID: core.NewID(), Type: "file", Seq: 7, At: 7, Doc: &core.Doc{File: f, Name: "My file.pdf"}}
	if err := me.Send(m7, client.Outgoing{Blobs: []string{f.ID}}); err != nil {
		t.Fatal(err)
	}
	if m := next("text"); !strings.Contains(m.Text, "My file.pdf") {
		t.Fatal(m.Text)
	}
	for i, name := range []string{"", "../a", "a/b", "a\\b", ".hidden", "a\u202efdp.apk", "a\nb"} {
		m := core.Message{ID: core.NewID(), Type: "file", Seq: 8, At: 8, Doc: &core.Doc{File: f, Name: name}}
		if me.Send(m, client.Outgoing{Blobs: []string{f.ID}}) == nil {
			t.Fatal("accepted a bad name", i)
		}
	}

	// Replies, both ways.
	ask := core.Message{ID: core.NewID(), Type: "text", Seq: 8, At: 8, Text: "please reply"}
	me.Send(ask, client.Outgoing{})
	r := next("text")
	if r.Reply != ask.ID {
		t.Fatal(r)
	}
	again := core.Message{ID: core.NewID(), Type: "text", Seq: 9, At: 9, Text: "photo", Reply: r.ID}
	me.Send(again, client.Outgoing{})
	if m := next("text"); m.Reply != again.ID {
		t.Fatal(m)
	}
	if me.Send(core.Message{ID: core.NewID(), Type: "text", Seq: 10, At: 10, Reply: "../x"}, client.Outgoing{}) == nil {
		t.Fatal("a reply to something that isn't a message was sent")
	}

	// Hidden text, both ways. The phone's key comes with its profile.
	m8 := core.Message{ID: core.NewID(), Type: "text", Seq: 10, At: 10, Text: "hidden"}
	me.Send(m8, client.Outgoing{})
	if m := next("text"); m.Hidden != "" || !strings.Contains(m.Text, "screen lock") {
		t.Fatal(m)
	}
	key, _ := core.NewHiddenKey()
	me.Card.Hidden, _ = core.HiddenRecipient(key)
	if err := me.Send(core.Message{ID: core.NewID(), Type: "profile", Seq: 11, At: 11, Card: &me.Card}, client.Outgoing{Quiet: true}); err != nil {
		t.Fatal(err)
	}
	me.Send(core.Message{ID: core.NewID(), Type: "text", Seq: 12, At: 12, Text: "hidden"}, client.Outgoing{})
	m := next("text")
	parts, err := core.OpenHidden(key, m.Hidden)
	if err != nil || len(parts) != 8 || strings.Count(m.Text, core.HiddenMark) != 1 || strings.Contains(m.Text, parts[2:6]) {
		t.Fatal(m, parts, err)
	}
	cards, _ := json.Marshal([]core.Card{me.Card, s.Cards[0]})
	hidden, err := core.SealHidden(string(cards), s.Recovery, `["12345","åä"]`)
	if err != nil {
		t.Fatal(err)
	}
	if one, _ := core.SealHidden(string(cards), s.Recovery, `["1"]`); len(one) != len(hidden) {
		t.Fatal("the size tells how long the text is")
	}
	me.Send(core.Message{ID: core.NewID(), Type: "text", Seq: 13, At: 13, Text: "a" + core.HiddenMark + "b" + core.HiddenMark, Hidden: hidden}, client.Outgoing{})
	if m := next("text"); !strings.Contains(m.Text, "7 characters") {
		t.Fatal(m.Text)
	}

	// The app is closed and opened again.
	p.Stop()
	if p, err = Start(dir); err != nil {
		t.Fatal(err)
	}
	p.Pace = 10
	me.URL = p.URL()
	if err := p.SayHello("text"); err != nil {
		t.Fatal(err)
	}
	if m := next("text"); m.Seq < 4 {
		t.Fatalf("running number started again: %d", m.Seq)
	}
}
