// Package core holds everything that must be identical on every device:
// keys, encryption, signatures and the message format. It is used by the
// phone app (through gomobile), by the test partner and by the restore tool.
//
// The exported functions only use strings, byte slices and simple numbers, so
// that gomobile can expose them to Kotlin.
package core

import (
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"strings"

	"filippo.io/age"
)

var b64 = base64.RawURLEncoding

// identity is the secret half of a device. It never leaves the device.
type identity struct {
	Age  string `json:"age"`
	Sign string `json:"sign"` // Ed25519 seed
}

// Card is the public half of a device. Cards are exchanged by QR code, never
// through the server, so the server can't put its own key in their place.
type Card struct {
	Device string `json:"d"`
	Person string `json:"p"`
	Name   string `json:"n"`
	Age    string `json:"a"`
	Sign   string `json:"s"`
	Hidden string `json:"h,omitempty"`   // the public half of the key for hidden text
	Out    int64  `json:"out,omitempty"` // when the device was shut out. Only kept to check what it sent before
}

func parseIdentity(s string) (*age.X25519Identity, ed25519.PrivateKey, error) {
	var id identity
	if err := json.Unmarshal([]byte(s), &id); err != nil {
		return nil, nil, errors.New("the device key is damaged")
	}
	a, err := age.ParseX25519Identity(id.Age)
	if err != nil {
		return nil, nil, errors.New("the device key is damaged")
	}
	seed, err := b64.DecodeString(id.Sign)
	if err != nil || len(seed) != ed25519.SeedSize {
		return nil, nil, errors.New("the device key is damaged")
	}
	return a, ed25519.NewKeyFromSeed(seed), nil
}

// NewIdentity makes the keys for a new device.
func NewIdentity() (string, error) {
	a, err := age.GenerateX25519Identity()
	if err != nil {
		return "", err
	}
	seed := make([]byte, ed25519.SeedSize)
	if _, err := rand.Read(seed); err != nil {
		return "", err
	}
	out, err := json.Marshal(identity{Age: a.String(), Sign: b64.EncodeToString(seed)})
	return string(out), err
}

// NewID returns a random identifier for a message, file, person or chat.
func NewID() string {
	b := make([]byte, 16)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return hex.EncodeToString(b)
}

// ValidID reports whether s looks like something NewID made. Identifiers are
// used in file names, so everything else is refused.
func ValidID(s string) bool {
	if len(s) != 32 {
		return false
	}
	for _, c := range s {
		if !strings.ContainsRune("0123456789abcdef", c) {
			return false
		}
	}
	return true
}

// deviceID is derived from the keys, so a card can't claim another's identity.
func deviceID(ageRecipient, signKey string) string {
	h := sha256.Sum256([]byte("messageapp/v1/device\n" + ageRecipient + "\n" + signKey))
	return hex.EncodeToString(h[:16])
}

// MakeCard returns the public card for a device.
func MakeCard(identityJSON, person, name string) (string, error) {
	a, sk, err := parseIdentity(identityJSON)
	if err != nil {
		return "", err
	}
	c := Card{Person: person, Name: strings.TrimSpace(name), Age: a.Recipient().String(),
		Sign: b64.EncodeToString(sk.Public().(ed25519.PublicKey))}
	c.Device = deviceID(c.Age, c.Sign)
	if err := c.check(); err != nil {
		return "", err
	}
	out, err := json.Marshal(c)
	return string(out), err
}

func (c Card) check() error {
	if !ValidID(c.Person) || c.Device != deviceID(c.Age, c.Sign) {
		return errors.New("the code is not valid")
	}
	if c.Name == "" || len(c.Name) > 80 {
		return errors.New("the name is missing or too long")
	}
	if _, err := age.ParseX25519Recipient(c.Age); err != nil {
		return errors.New("the code is not valid")
	}
	if c.Hidden != "" {
		if _, err := age.ParseX25519Recipient(c.Hidden); err != nil {
			return errors.New("the code is not valid")
		}
	}
	_, err := c.signKey()
	return err
}

func (c Card) signKey() (ed25519.PublicKey, error) { return ParseSignKey(c.Sign) }

// ParseSignKey reads a public signing key.
func ParseSignKey(s string) (ed25519.PublicKey, error) {
	k, err := b64.DecodeString(s)
	if err != nil || len(k) != ed25519.PublicKeySize {
		return nil, errors.New("the code is not valid")
	}
	return ed25519.PublicKey(k), nil
}

// DeviceIDFor returns the ID that belongs to a pair of public keys.
func DeviceIDFor(ageRecipient, signKey string) string { return deviceID(ageRecipient, signKey) }

func parseCards(cardsJSON string) ([]Card, error) {
	var cards []Card
	if err := json.Unmarshal([]byte(cardsJSON), &cards); err != nil {
		return nil, fmt.Errorf("device list: %w", err)
	}
	for _, c := range cards {
		if err := c.check(); err != nil {
			return nil, err
		}
	}
	return cards, nil
}

// NewRecoveryKey makes the key that is written on paper. Only the public half
// (RecoveryRecipient) may be stored on a device.
func NewRecoveryKey() (string, error) {
	a, err := age.GenerateX25519Identity()
	if err != nil {
		return "", err
	}
	return a.String(), nil
}

// RecoveryRecipient returns the public half of a recovery key. It also serves
// to check that a key was typed in correctly.
func RecoveryRecipient(key string) (string, error) {
	key = strings.ToUpper(strings.Join(strings.Fields(key), ""))
	a, err := age.ParseX25519Identity(key)
	if err != nil {
		return "", errors.New("the recovery key is not typed correctly")
	}
	return a.Recipient().String(), nil
}
