package core

import (
	"encoding/base64"
	"encoding/json"
	"errors"
	"strings"

	"filippo.io/age"
)

// HiddenMark stands in a message where text is hidden. The text itself is
// encrypted once more, to keys that each phone only opens with a fingerprint
// or its PIN.
const HiddenMark = "\u2063"

const (
	maxHidden = 200_000
	padHidden = 256
)

// Span is a part of a message, counted as Kotlin and Java count (UTF-16).
type Span struct {
	Start int `json:"start"`
	End   int `json:"end"`
}

type hiddenParts struct {
	Parts []string `json:"parts"`
	Pad   string   `json:"pad"` // so that the size doesn't tell how long the text is
}

// NewHiddenKey makes the key that opens hidden text on one device.
func NewHiddenKey() (string, error) { return NewRecoveryKey() }

// HiddenRecipient returns the public half, which goes on the device's card.
func HiddenRecipient(key string) (string, error) {
	a, err := age.ParseX25519Identity(key)
	if err != nil {
		return "", errors.New("the key is damaged")
	}
	return a.Recipient().String(), nil
}

// SealHidden encrypts the hidden parts of a message to every device in
// cardsJSON and to the recovery key. partsJSON is a list of texts.
func SealHidden(cardsJSON, recovery, partsJSON string) (string, error) {
	cards, err := parseCards(cardsJSON)
	if err != nil {
		return "", err
	}
	for i := range cards {
		if cards[i].Hidden == "" {
			return "", errors.New("a phone can't open hidden text yet")
		}
		cards[i].Age = cards[i].Hidden
	}
	rs, err := recipientsOf(cards, recovery)
	if err != nil {
		return "", err
	}
	var p hiddenParts
	if err := json.Unmarshal([]byte(partsJSON), &p.Parts); err != nil || len(p.Parts) == 0 {
		return "", errors.New("nothing to hide")
	}
	plain, err := json.Marshal(p)
	if err != nil {
		return "", err
	}
	p.Pad = strings.Repeat(" ", (padHidden-len(plain)%padHidden)%padHidden)
	if plain, err = json.Marshal(p); err != nil {
		return "", err
	}
	out, err := encryptTo(rs, plain)
	return base64.StdEncoding.EncodeToString(out), err
}

// OpenHidden returns the list of hidden texts.
func OpenHidden(key, hidden string) (string, error) {
	id, err := age.ParseX25519Identity(key)
	if err != nil {
		return "", errors.New("the key is damaged")
	}
	raw, err := base64.StdEncoding.DecodeString(hidden)
	if err != nil {
		return "", errors.New("the hidden text is damaged")
	}
	plain, err := decrypt(id, raw)
	if err != nil {
		return "", err
	}
	var p hiddenParts
	if err := json.Unmarshal(plain, &p); err != nil {
		return "", errors.New("the hidden text is damaged")
	}
	out, err := json.Marshal(p.Parts)
	return string(out), err
}
