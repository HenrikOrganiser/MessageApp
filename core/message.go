package core

import (
	"bytes"
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"strings"
	"unicode"
	"unicode/utf8"

	"filippo.io/age"
)

// MaxFile is the largest file that can be sent.
const MaxFile = 100 << 20

const signContext = "messageapp/v1/message\n"

// Message is the signed content of one message, receipt or other event.
// Which fields are used depends on Type: text, photo, voice, file,
// reaction, receipt, delete, hide, saved, profile, phones, history or ask.
type Message struct {
	V      int      `json:"v"`
	Chat   string   `json:"chat"`
	ID     string   `json:"id"`
	Type   string   `json:"type"`
	Device string   `json:"device"`
	Seq    int64    `json:"seq"`
	At     int64    `json:"at"` // milliseconds since 1970
	Text   string   `json:"text,omitempty"`
	Hidden string   `json:"hidden,omitempty"` // text: what stands behind each HiddenMark
	Spans  []Span   `json:"spans,omitempty"`  // hide: the parts to hide in a message that was sent before
	Reply  string   `json:"reply,omitempty"`  // the message this one answers
	Photo  *Photo   `json:"photo,omitempty"`
	Voice  *Voice   `json:"voice,omitempty"`
	Doc    *Doc     `json:"doc,omitempty"`
	IDs    []string `json:"ids,omitempty"`   // the messages a receipt or saved event is about
	Refs   []Ref    `json:"refs,omitempty"`  // delete: the messages to remove
	State  string   `json:"state,omitempty"` // receipt: delivered or read
	Emoji  string   `json:"emoji,omitempty"` // reaction: empty takes it back
	Card   *Card    `json:"card,omitempty"`  // profile: lets a restore show names and check signatures. phones: a new phone of the sender's
	Out    []string `json:"out,omitempty"`   // phones: old phones of the sender's that are no longer used
	To     string   `json:"to,omitempty"`    // history and ask: the phone it is for
	File   *File    `json:"file,omitempty"`  // history: the keys, see HistoryMaker
}

// Ref points at a deleted message. Its running number lets the receiver see
// that the message was taken away by its sender and isn't missing.
type Ref struct {
	ID     string `json:"id"`
	Device string `json:"device"`
	Seq    int64  `json:"seq"`
}

// Photo describes the files of a photo message. The files are encrypted
// separately; their hashes are here, under the sender's signature.
type Photo struct {
	Full     File   `json:"full"`
	Thumb    File   `json:"thumb"`
	Width    int    `json:"w"`
	Height   int    `json:"h"`
	Original bool   `json:"original,omitempty"`
	Mime     string `json:"mime"`
}

// Voice describes the recording of a voice message.
type Voice struct {
	File File   `json:"file"`
	Ms   int64  `json:"ms"` // how long it is
	Mime string `json:"mime"`
}

// Doc describes any other file, sent exactly as it is.
type Doc struct {
	File File   `json:"file"`
	Name string `json:"name"`
	Mime string `json:"mime"`
}

// validName refuses names that could reach another folder or that look
// different from what they are.
func validName(s string) bool {
	if len(s) == 0 || len(s) > 255 || !utf8.ValidString(s) || s[0] == '.' {
		return false
	}
	return !strings.ContainsFunc(s, func(r rune) bool { return r == '/' || r == '\\' || unicode.IsControl(r) || unicode.Is(unicode.Cf, r) })
}

func (f File) valid() bool {
	return ValidID(f.ID) && f.Size >= 1 && f.Size <= MaxFile && len(f.SHA256) == 64
}

// File is one encrypted file: its ID on the server and the size and hash of
// what is inside.
type File struct {
	ID     string `json:"id"`
	Size   int64  `json:"size"`
	SHA256 string `json:"sha256"`
}

type signed struct {
	Message string `json:"message"`
	Sig     string `json:"sig"`
}

func recipients(cardsJSON, recovery string) ([]age.Recipient, error) {
	cards, err := parseCards(cardsJSON)
	if err != nil {
		return nil, err
	}
	return recipientsOf(cards, recovery)
}

func recipientsOf(cards []Card, recovery string) ([]age.Recipient, error) {
	if len(cards) == 0 {
		return nil, errors.New("no device to encrypt to")
	}
	var out []age.Recipient
	for _, c := range cards {
		r, err := age.ParseX25519Recipient(c.Age)
		if err != nil {
			return nil, err
		}
		out = append(out, r)
	}
	r, err := age.ParseX25519Recipient(recovery)
	if err != nil {
		return nil, errors.New("the recovery key is missing")
	}
	return append(out, r), nil
}

func (m *Message) check() error {
	if m.V != 1 {
		return errors.New("this message needs a newer version of the app")
	}
	if !ValidID(m.ID) || !ValidID(m.Chat) || !ValidID(m.Device) || m.Seq < 1 {
		return errors.New("the message is not valid")
	}
	if m.Reply != "" && !ValidID(m.Reply) {
		return errors.New("the message is not valid")
	}
	for _, id := range m.IDs {
		if !ValidID(id) {
			return errors.New("the message is not valid")
		}
	}
	for _, r := range m.Refs {
		if !ValidID(r.ID) || !ValidID(r.Device) || r.Seq < 1 {
			return errors.New("the message is not valid")
		}
	}
	switch m.Type {
	case "text", "saved":
		if len(m.Hidden) > maxHidden {
			return errors.New("the message is not valid")
		}
	case "hide":
		if len(m.IDs) != 1 || len(m.Spans) == 0 || len(m.Spans) > 1000 {
			return errors.New("the message is not valid")
		}
		end := 0
		for _, s := range m.Spans {
			if s.Start < end || s.End <= s.Start {
				return errors.New("the message is not valid")
			}
			end = s.End
		}
	case "delete":
		if len(m.Refs) == 0 {
			return errors.New("the message is not valid")
		}
	case "reaction":
		if len(m.IDs) != 1 || len(m.Emoji) > 32 || !utf8.ValidString(m.Emoji) {
			return errors.New("the message is not valid")
		}
	case "receipt":
		if m.State != "delivered" && m.State != "read" {
			return errors.New("the message is not valid")
		}
	case "profile":
		if m.Card == nil || m.Card.Device != m.Device {
			return errors.New("the message is not valid")
		}
	case "phones":
		if m.Card == nil && len(m.Out) == 0 {
			return errors.New("the message is not valid")
		}
		if m.Card != nil && m.Card.check() != nil {
			return errors.New("the message is not valid")
		}
		for _, d := range m.Out {
			if !ValidID(d) {
				return errors.New("the message is not valid")
			}
		}
	case "history":
		if !ValidID(m.To) || m.File == nil || !m.File.valid() {
			return errors.New("the message is not valid")
		}
	case "ask":
		if !ValidID(m.To) || len(m.IDs) == 0 || len(m.IDs) > 1000 {
			return errors.New("the message is not valid")
		}
	case "photo":
		if m.Photo == nil {
			return errors.New("the message is not valid")
		}
		if !m.Photo.Full.valid() || !m.Photo.Thumb.valid() {
			return errors.New("the message is not valid")
		}
	case "voice":
		if m.Voice == nil || !m.Voice.File.valid() || m.Voice.Ms < 1 || m.Voice.Ms > 24*3600*1000 {
			return errors.New("the message is not valid")
		}
	case "file":
		if m.Doc == nil || !m.Doc.File.valid() || !validName(m.Doc.Name) || len(m.Doc.Mime) > 255 {
			return errors.New("the message is not valid")
		}
	default:
		return errors.New("this message needs a newer version of the app")
	}
	return nil
}

// SealMessage signs a message and encrypts it to every device in cardsJSON and
// to the recovery key.
func SealMessage(identityJSON, cardsJSON, recovery, messageJSON string) ([]byte, error) {
	_, sk, err := parseIdentity(identityJSON)
	if err != nil {
		return nil, err
	}
	var m Message
	if err := json.Unmarshal([]byte(messageJSON), &m); err != nil {
		return nil, err
	}
	m.V = 1
	if err := m.check(); err != nil {
		return nil, err
	}
	body, err := json.Marshal(m)
	if err != nil {
		return nil, err
	}
	env, err := json.Marshal(signed{string(body), b64.EncodeToString(ed25519.Sign(sk, append([]byte(signContext), body...)))})
	if err != nil {
		return nil, err
	}
	return encrypt(cardsJSON, recovery, env)
}

// OpenMessage decrypts a message and checks who wrote it. wantID and
// wantDevice are what the server claims; the message itself must agree.
func OpenMessage(identityJSON, cardsJSON, chat, wantID, wantDevice string, data []byte) (string, error) {
	a, _, err := parseIdentity(identityJSON)
	if err != nil {
		return "", err
	}
	return openMessage(a, cardsJSON, chat, wantID, wantDevice, data)
}

func openMessage(a age.Identity, cardsJSON, chat, wantID, wantDevice string, data []byte) (string, error) {
	plain, err := decrypt(a, data)
	if err != nil {
		return "", err
	}
	cards, err := parseCards(cardsJSON)
	if err != nil {
		return "", err
	}
	m, err := verify(plain, cards)
	if err != nil {
		return "", err
	}
	if m.Chat != chat || m.ID != wantID || m.Device != wantDevice {
		return "", errors.New("the message doesn't belong here")
	}
	out, err := json.Marshal(m)
	return string(out), err
}

func verify(plain []byte, cards []Card) (*Message, error) {
	var env signed
	if err := json.Unmarshal(plain, &env); err != nil {
		return nil, errors.New("the message is not valid")
	}
	var m Message
	if err := json.Unmarshal([]byte(env.Message), &m); err != nil {
		return nil, errors.New("the message is not valid")
	}
	sig, err := b64.DecodeString(env.Sig)
	if err != nil {
		return nil, errors.New("the message is not valid")
	}
	for _, c := range cards {
		if c.Device != m.Device {
			continue
		}
		k, err := c.signKey()
		if err != nil {
			return nil, err
		}
		if !ed25519.Verify(k, append([]byte(signContext), env.Message...), sig) {
			return nil, errors.New("the signature is wrong")
		}
		return &m, m.check()
	}
	return nil, errors.New("the sender is unknown")
}

// SealFile encrypts a file as it is, so the free age program alone turns it
// back into an ordinary photo.
func SealFile(cardsJSON, recovery string, plain []byte) ([]byte, error) {
	if len(plain) == 0 || len(plain) > MaxFile {
		return nil, errors.New("the file is empty or too large")
	}
	return encrypt(cardsJSON, recovery, plain)
}

// OpenFile decrypts a file and checks it against the signed message.
func OpenFile(identityJSON string, data []byte, wantSHA256 string) ([]byte, error) {
	a, _, err := parseIdentity(identityJSON)
	if err != nil {
		return nil, err
	}
	return openFile(a, data, wantSHA256)
}

func openFile(a age.Identity, data []byte, wantSHA256 string) ([]byte, error) {
	plain, err := decrypt(a, data)
	if err != nil {
		return nil, err
	}
	if SHA256(plain) != wantSHA256 {
		return nil, errors.New("the file was changed on the way")
	}
	return plain, nil
}

// SHA256 returns a hash in hexadecimal.
func SHA256(b []byte) string {
	h := sha256.Sum256(b)
	return hex.EncodeToString(h[:])
}

func encrypt(cardsJSON, recovery string, plain []byte) ([]byte, error) {
	rs, err := recipients(cardsJSON, recovery)
	if err != nil {
		return nil, err
	}
	return encryptTo(rs, plain)
}

func encryptTo(rs []age.Recipient, plain []byte) ([]byte, error) {
	var buf bytes.Buffer
	buf.Grow(len(plain) + len(plain)/1024 + 2048)
	w, err := age.Encrypt(&buf, rs...)
	if err != nil {
		return nil, err
	}
	if _, err := w.Write(plain); err != nil {
		return nil, err
	}
	if err := w.Close(); err != nil {
		return nil, err
	}
	return buf.Bytes(), nil
}

func decrypt(id age.Identity, data []byte) ([]byte, error) {
	r, err := age.Decrypt(bytes.NewReader(data), id)
	if err != nil {
		return nil, errors.New("this can't be unlocked with this phone's key")
	}
	plain, err := io.ReadAll(io.LimitReader(r, MaxFile+1))
	if err != nil {
		return nil, errors.New("the content is damaged")
	}
	return plain, nil
}
