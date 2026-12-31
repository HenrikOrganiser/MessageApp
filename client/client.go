// Package client is a small Go device: it signs calls and sends and reads
// messages. The test partner uses it, and so do the server's tests.
package client

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"time"

	"messageapp/core"
)

// Client is one device's connection to the server.
type Client struct {
	URL      string
	Identity string // from core.NewIdentity
	Card     core.Card
	Chat     string
	Recovery string
	Cards    []core.Card // every device that may read, this one included
	HTTP     *http.Client
}

// Error is a refusal from the server.
type Error struct {
	Status   int
	Code     string `json:"error"`
	Received int64  `json:"received"`
	Complete bool   `json:"complete"`
}

func (e *Error) Error() string { return fmt.Sprintf("server answered %d %s", e.Status, e.Code) }

// Event is one encrypted event from the server.
type Event struct {
	Cursor uint64 `json:"cursor"`
	ID     string `json:"id"`
	Device string `json:"device"`
	At     int64  `json:"at"`
	Data   []byte `json:"data"`
}

// Outgoing is what is sent with an event for the server to act on.
type Outgoing struct {
	ID      string   `json:"id"`
	Quiet   bool     `json:"quiet"`
	Blobs   []string `json:"blobs,omitempty"`
	Deletes []string `json:"deletes,omitempty"`
	Saved   []string `json:"saved,omitempty"`
	Data    []byte   `json:"data"`
}

// Do signs and sends one call. out may be nil, a *[]byte or a JSON target.
func (c *Client) Do(method, path string, body []byte, out any) error {
	now, nonce, sum := time.Now().UnixMilli(), core.NewID(), core.SHA256(body)
	sig, err := core.SignRequest(c.Identity, method, path, now, nonce, sum)
	if err != nil {
		return err
	}
	req, err := http.NewRequest(method, c.URL+path, bytes.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("X-Device", c.Card.Device)
	req.Header.Set("X-Time", fmt.Sprint(now))
	req.Header.Set("X-Nonce", nonce)
	req.Header.Set("X-Body", sum)
	req.Header.Set("X-Signature", sig)
	h := c.HTTP
	if h == nil {
		h = http.DefaultClient
	}
	resp, err := h.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(resp.Body)
	if err != nil {
		return err
	}
	if resp.StatusCode/100 != 2 {
		e := &Error{Status: resp.StatusCode}
		json.Unmarshal(raw, e)
		return e
	}
	switch t := out.(type) {
	case nil:
		return nil
	case *[]byte:
		*t = raw
		return nil
	default:
		return json.Unmarshal(raw, out)
	}
}

// Join registers this device with a setup code.
func (c *Client) Join(code string) error {
	b, err := json.Marshal(map[string]string{"code": code, "person": c.Card.Person, "age": c.Card.Age, "sign": c.Card.Sign})
	if err != nil {
		return err
	}
	return c.Do("POST", "/v1/join", b, nil)
}

func (c *Client) cards() string {
	b, _ := json.Marshal(c.Cards)
	return string(b)
}

// Send encrypts and sends one event. The caller sets Seq.
func (c *Client) Send(m core.Message, o Outgoing) error {
	m.Chat, m.Device = c.Chat, c.Card.Device
	raw, err := json.Marshal(m)
	if err != nil {
		return err
	}
	if o.Data, err = core.SealMessage(c.Identity, c.cards(), c.Recovery, string(raw)); err != nil {
		return err
	}
	o.ID = m.ID
	return c.Post(o)
}

// Post sends an event that is already encrypted.
func (c *Client) Post(o Outgoing) error {
	b, err := json.Marshal(o)
	if err != nil {
		return err
	}
	return c.Do("POST", "/v1/events", b, nil)
}

// Upload encrypts and uploads a file, and returns how to refer to it.
func (c *Client) Upload(plain []byte) (core.File, error) {
	f := core.File{ID: core.NewID(), Size: int64(len(plain)), SHA256: core.SHA256(plain)}
	sealed, err := core.SealFile(c.cards(), c.Recovery, plain)
	if err != nil {
		return f, err
	}
	return f, c.UploadSealed(f.ID, sealed, 1<<20)
}

// UploadSealed sends an encrypted file in parts.
func (c *Client) UploadSealed(id string, sealed []byte, part int) error {
	for off := 0; off < len(sealed); off += part {
		q := url.Values{"offset": {fmt.Sprint(off)}, "total": {fmt.Sprint(len(sealed))}, "sha256": {core.SHA256(sealed)}}
		if err := c.Do("POST", "/v1/blobs/"+id+"?"+q.Encode(), sealed[off:min(off+part, len(sealed))], nil); err != nil {
			return err
		}
	}
	return nil
}

// Download fetches and decrypts a file.
func (c *Client) Download(f core.File) ([]byte, error) {
	var raw []byte
	if err := c.Do("GET", "/v1/blobs/"+f.ID, nil, &raw); err != nil {
		return nil, err
	}
	return core.OpenFile(c.Identity, raw, f.SHA256)
}

// Events lists what is new after a cursor.
func (c *Client) Events(after uint64, wait int) (events []Event, next uint64, err error) {
	var out struct {
		Events []Event
		Next   uint64
	}
	err = c.Do("GET", fmt.Sprintf("/v1/events?after=%d&wait=%d", after, wait), nil, &out)
	return out.Events, out.Next, err
}

// Open decrypts an event and checks its signature.
func (c *Client) Open(e Event) (*core.Message, error) {
	s, err := core.OpenMessage(c.Identity, c.cards(), c.Chat, e.ID, e.Device, e.Data)
	if err != nil {
		return nil, err
	}
	var m core.Message
	return &m, json.Unmarshal([]byte(s), &m)
}
