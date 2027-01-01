package core

import (
	"bufio"
	"bytes"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"strings"

	"filippo.io/age"
)

// A new phone gets the whole history from a phone that already has it. That
// phone never gives away its own keys. It opens the lock of each message and
// file, and passes on the one key that fits only that message or file.

// Header is the lock of one encrypted message or file, as the server lists it.
type Header struct {
	ID string `json:"id"`
	H  []byte `json:"h"`
}

// ReadHeader returns the lock of an encrypted message or file.
func ReadHeader(r io.Reader) ([]byte, error) {
	return age.ExtractHeader(bufio.NewReader(io.LimitReader(r, 64<<10)))
}

// HistoryMaker collects keys for one new phone.
type HistoryMaker struct {
	id       age.Identity
	hidden   string
	card     string // the new phone's card, in a list
	recovery string
	out      bytes.Buffer
	n        int
}

// NewHistoryMaker starts a collection. hiddenKey may be empty, and hidden text
// then can't be opened on the new phone. cardsJSON is every card in the chat.
func NewHistoryMaker(identityJSON, hiddenKey, newCardJSON, cardsJSON, recovery string) (*HistoryMaker, error) {
	a, _, err := parseIdentity(identityJSON)
	if err != nil {
		return nil, err
	}
	h := &HistoryMaker{id: a, hidden: hiddenKey, card: "[" + newCardJSON + "]", recovery: recovery}
	if _, err := parseCards(h.card); err != nil {
		return nil, err
	}
	cards, err := parseCards(cardsJSON)
	if err != nil {
		return nil, err
	}
	for _, c := range cards {
		raw, err := json.Marshal(c)
		if err != nil {
			return nil, err
		}
		h.out.WriteString("card " + string(raw) + "\n")
	}
	return h, nil
}

// AddHeaders adds the keys for a list of Header. What this phone can't open is
// left out.
func (h *HistoryMaker) AddHeaders(headersJSON []byte) error {
	var hs []Header
	if err := json.Unmarshal(headersJSON, &hs); err != nil {
		return err
	}
	for _, x := range hs {
		if !ValidID(x.ID) {
			return errors.New("the list is not valid")
		}
		if key, err := age.DecryptHeader(x.H, h.id); err == nil {
			h.out.WriteString("key " + x.ID + " " + hex.EncodeToString(key) + "\n")
			h.n++
		}
	}
	return nil
}

// AddOld passes on a key that this phone got from a history itself, from before
// it was the one in use.
func (h *HistoryMaker) AddOld(id, fileKey string) error {
	if _, err := injected(fileKey); err != nil || !ValidID(id) {
		return errors.New("the key is damaged")
	}
	h.out.WriteString("key " + id + " " + fileKey + "\n")
	h.n++
	return nil
}

// AddHidden locks the hidden text of a message again, for the new phone.
func (h *HistoryMaker) AddHidden(id, sealed string) error {
	if h.hidden == "" || !ValidID(id) {
		return nil
	}
	parts, err := OpenHidden(h.hidden, sealed)
	if err != nil {
		return nil // locked for a key that this phone no longer has either
	}
	again, err := SealHidden(h.card, h.recovery, parts)
	if err != nil {
		return nil // the new phone has no key for hidden text
	}
	h.out.WriteString("hidden " + id + " " + again + "\n")
	return nil
}

// Count says how many keys there are.
func (h *HistoryMaker) Count() int { return h.n }

// Bytes returns the collection: one line each for a card, a key or a hidden
// text. It must be encrypted to the new phone before it goes anywhere.
func (h *HistoryMaker) Bytes() []byte { return h.out.Bytes() }

func injected(fileKey string) (age.Identity, error) {
	k, err := hex.DecodeString(fileKey)
	if err != nil || len(k) != 16 {
		return nil, errors.New("the key is damaged")
	}
	return age.NewInjectedFileKeyIdentity(k), nil
}

// OpenOldMessage is OpenMessage with a key from the history.
func OpenOldMessage(fileKey, cardsJSON, chat, wantID, wantDevice string, data []byte) (string, error) {
	id, err := injected(fileKey)
	if err != nil {
		return "", err
	}
	return openMessage(id, cardsJSON, chat, wantID, wantDevice, data)
}

// OpenOldFile is OpenFile with a key from the history.
func OpenOldFile(fileKey string, data []byte, wantSHA256 string) ([]byte, error) {
	id, err := injected(fileKey)
	if err != nil {
		return nil, err
	}
	return openFile(id, data, wantSHA256)
}

// CanOpen says whether a message is encrypted for this device.
func CanOpen(identityJSON string, data []byte) bool {
	a, _, err := parseIdentity(identityJSON)
	if err != nil {
		return false
	}
	h, err := ReadHeader(bytes.NewReader(data))
	if err != nil {
		return false
	}
	_, err = age.DecryptHeader(h, a)
	return err == nil
}

type hello struct {
	Card  string `json:"card"`
	Proof string `json:"proof"`
}

func proof(secret, card string) string {
	m := hmac.New(sha256.New, []byte(secret))
	m.Write([]byte("messageapp/v1/hello\n" + card))
	return hex.EncodeToString(m.Sum(nil))
}

// SealHello is how a new phone presents its card through the server. secret is
// from the code it scanned. The server never sees it, so it can't put a card
// of its own there instead.
func SealHello(secret, helperCardJSON, cardJSON string) ([]byte, error) {
	if !ValidID(secret) {
		return nil, errors.New("the code is not valid")
	}
	cards, err := parseCards("[" + helperCardJSON + "]")
	if err != nil {
		return nil, err
	}
	helper, err := age.ParseX25519Recipient(cards[0].Age)
	if err != nil {
		return nil, err
	}
	plain, err := json.Marshal(hello{cardJSON, proof(secret, cardJSON)})
	if err != nil {
		return nil, err
	}
	return encryptTo([]age.Recipient{helper}, plain)
}

// OpenHello returns the card of a new phone, if it had scanned the code.
func OpenHello(identityJSON, secret, device, person string, data []byte) (string, error) {
	a, _, err := parseIdentity(identityJSON)
	if err != nil {
		return "", err
	}
	if !ValidID(secret) {
		return "", errors.New("the code is not valid")
	}
	plain, err := decrypt(a, data)
	if err != nil {
		return "", err
	}
	var h hello
	if err := json.Unmarshal(plain, &h); err != nil {
		return "", err
	}
	if !hmac.Equal([]byte(h.Proof), []byte(proof(secret, h.Card))) {
		return "", errors.New("the new phone used another code")
	}
	cards, err := parseCards("[" + strings.TrimSpace(h.Card) + "]")
	if err != nil {
		return "", err
	}
	if len(cards) != 1 || cards[0].Device != device || cards[0].Person != person || cards[0].Out != 0 {
		return "", errors.New("the new phone's card is not valid")
	}
	out, err := json.Marshal(cards[0])
	return string(out), err
}
