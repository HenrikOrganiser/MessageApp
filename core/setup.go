package core

import (
	"crypto/ed25519"
	"encoding/json"
	"errors"
	"net/url"
	"strconv"
	"strings"
)

// Setup is what a setup QR code holds. The Pi shows one with only the address
// and a code. The first phone then shows one that also carries the chat, the
// recovery key's public half and its own card, for the second phone.
type Setup struct {
	V        int             `json:"v"`
	URL      string          `json:"u,omitempty"`
	Code     string          `json:"c,omitempty"`
	Push     json.RawMessage `json:"f,omitempty"` // Firebase app values: identifiers, not secrets
	Chat     string          `json:"h,omitempty"`
	Recovery string          `json:"r,omitempty"`
	Cards    []Card          `json:"k,omitempty"`

	// A code for a new phone of someone who is already in the chat.
	Secret string `json:"s,omitempty"` // never sent to the server, see SealHello
	Who    *Who   `json:"w,omitempty"`
}

// Who is the person a new phone is for.
type Who struct {
	Person string `json:"p"`
	Name   string `json:"n"`
}

const setupPrefix = "MSGAPP1:"

// EncodeSetup turns setup details into the text of a QR code.
func EncodeSetup(setupJSON string) (string, error) {
	var s Setup
	if err := json.Unmarshal([]byte(setupJSON), &s); err != nil {
		return "", err
	}
	s.V = 1
	out, err := json.Marshal(s)
	return setupPrefix + string(out), err
}

// DecodeSetup reads and checks the text of a QR code.
func DecodeSetup(text string) (string, error) {
	text = strings.TrimSpace(text)
	if !strings.HasPrefix(text, setupPrefix) {
		return "", errors.New("This isn't a code from this app.")
	}
	var s Setup
	if err := json.Unmarshal([]byte(text[len(setupPrefix):]), &s); err != nil || s.V != 1 {
		return "", errors.New("The code can't be read. Try again.")
	}
	if s.URL != "" {
		u, err := url.Parse(s.URL)
		if err != nil || u.Host == "" || u.User != nil ||
			// Only the test partner inside the phone itself may be reached without https.
			(u.Scheme != "https" && !(u.Scheme == "http" && u.Hostname() == "127.0.0.1")) {
			return "", errors.New("The address in the code isn't valid.")
		}
	}
	for _, c := range s.Cards {
		if err := c.check(); err != nil {
			return "", errors.New("The code isn't valid.")
		}
	}
	if s.Who != nil && (!ValidID(s.Who.Person) || s.Who.Name == "" || !ValidID(s.Secret) || len(s.Cards) != 1 || s.Chat == "" || s.Code == "" || s.URL == "") {
		return "", errors.New("The code isn't valid.")
	}
	if s.Chat != "" && !ValidID(s.Chat) {
		return "", errors.New("The code isn't valid.")
	}
	out, err := json.Marshal(s)
	return string(out), err
}

const requestContext = "messageapp/v1/request\n"

// RequestText is what a device signs for each call to the server.
func RequestText(method, pathAndQuery string, timeMs int64, nonce, bodySHA256 string) []byte {
	return []byte(requestContext + strings.Join([]string{method, pathAndQuery,
		strconv.FormatInt(timeMs, 10), nonce, bodySHA256}, "\n"))
}

// SignRequest signs one call to the server.
func SignRequest(identityJSON, method, pathAndQuery string, timeMs int64, nonce, bodySHA256 string) (string, error) {
	_, sk, err := parseIdentity(identityJSON)
	if err != nil {
		return "", err
	}
	return b64.EncodeToString(ed25519.Sign(sk, RequestText(method, pathAndQuery, timeMs, nonce, bodySHA256))), nil
}

// VerifyRequest checks a signed call.
func VerifyRequest(signKey, sig, method, pathAndQuery string, timeMs int64, nonce, bodySHA256 string) bool {
	k, err := ParseSignKey(signKey)
	if err != nil {
		return false
	}
	s, err := b64.DecodeString(sig)
	return err == nil && ed25519.Verify(k, RequestText(method, pathAndQuery, timeMs, nonce, bodySHA256), s)
}
