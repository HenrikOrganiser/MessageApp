package core

import (
	"encoding/json"
	"strings"
	"testing"
)

func setup(t *testing.T) (id string, card Card, cards, chat, recovery string) {
	t.Helper()
	id, err := NewIdentity()
	if err != nil {
		t.Fatal(err)
	}
	c, err := MakeCard(id, NewID(), "Ada")
	if err != nil {
		t.Fatal(err)
	}
	json.Unmarshal([]byte(c), &card)
	k, _ := NewRecoveryKey()
	recovery, _ = RecoveryRecipient(k)
	return id, card, "[" + c + "]", NewID(), recovery
}

func seal(t *testing.T, id string, card Card, cards, chat, recovery string) (string, []byte) {
	t.Helper()
	m, _ := json.Marshal(Message{ID: NewID(), Chat: chat, Device: card.Device, Seq: 1, Type: "text", Text: "Hi"})
	var mm Message
	json.Unmarshal(m, &mm)
	d, err := SealMessage(id, cards, recovery, string(m))
	if err != nil {
		t.Fatal(err)
	}
	return mm.ID, d
}

func TestAlteredMessageIsRefused(t *testing.T) {
	id, card, cards, chat, rec := setup(t)
	mid, d := seal(t, id, card, cards, chat, rec)
	if _, err := OpenMessage(id, cards, chat, mid, card.Device, d); err != nil {
		t.Fatal(err)
	}
	for _, i := range []int{10, len(d) / 2, len(d) - 1} {
		x := append([]byte{}, d...)
		x[i] ^= 1
		if _, err := OpenMessage(id, cards, chat, mid, card.Device, x); err == nil {
			t.Fatalf("change at byte %d accepted", i)
		}
	}
	if _, err := OpenMessage(id, cards, NewID(), mid, card.Device, d); err == nil {
		t.Fatal("message from another chat accepted")
	}
	if _, err := OpenMessage(id, cards, chat, mid, card.Device, d[:len(d)-5]); err == nil {
		t.Fatal("cut message accepted")
	}
}

func TestForgedSenderIsRefused(t *testing.T) {
	id, card, cards, chat, rec := setup(t)
	evil, _ := NewIdentity()
	mid, d := seal(t, evil, card, cards, chat, rec) // claims card.Device
	if _, err := OpenMessage(id, cards, chat, mid, card.Device, d); err == nil || !strings.Contains(err.Error(), "signature") {
		t.Fatalf("got %v", err)
	}
}

func TestChangedFileIsRefused(t *testing.T) {
	id, _, cards, _, rec := setup(t)
	d, _ := SealFile(cards, rec, []byte("photo"))
	if _, err := OpenFile(id, d, SHA256([]byte("another"))); err == nil {
		t.Fatal("swapped photo accepted")
	}
}

func TestRecoveryKeyTyping(t *testing.T) {
	k, _ := NewRecoveryKey()
	want, _ := RecoveryRecipient(k)
	got, err := RecoveryRecipient(" " + strings.ToLower(k[:20]) + " \n" + k[20:])
	if err != nil || got != want {
		t.Fatal("spaces and small letters should not matter")
	}
	bad := []byte(k)
	if bad[30] == 'Q' {
		bad[30] = 'P'
	} else {
		bad[30] = 'Q'
	}
	if _, err := RecoveryRecipient(string(bad)); err == nil {
		t.Fatal("a typing mistake was accepted")
	}
}

func TestSetupCode(t *testing.T) {
	_, card, _, _, _ := setup(t)
	s, _ := json.Marshal(Setup{URL: "https://pi.example.net", Code: "x", Cards: []Card{card}})
	text, err := EncodeSetup(string(s))
	if err != nil {
		t.Fatal(err)
	}
	if _, err := DecodeSetup(text); err != nil {
		t.Fatal(err)
	}
	card.Sign = strings.Repeat("A", 43) // swapped key
	s, _ = json.Marshal(Setup{Cards: []Card{card}})
	text, _ = EncodeSetup(string(s))
	bad := []string{text, "hello", setupPrefix + "{", setupPrefix + `{"v":1,"u":"http://pi.example.net"}`,
		setupPrefix + `{"v":1,"u":"http://127.0.0.1.example.net"}`, setupPrefix + `{"v":1,"u":"file:///etc"}`}
	for _, b := range bad {
		if _, err := DecodeSetup(b); err == nil {
			t.Errorf("accepted %q", b)
		}
	}
}
