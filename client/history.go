package client

import (
	"encoding/json"
	"fmt"
	"strings"

	"messageapp/core"
)

// History is what a new phone gets from one that is already in the chat.
type History struct {
	Cards  []core.Card
	Keys   map[string]string // for each old message and file
	Hidden map[string]string // hidden text, locked for the new phone
}

// JoinAs registers a new phone with a code from another phone, and returns
// the last event before that.
func (c *Client) JoinAs(s core.Setup) (cursor uint64, err error) {
	card, err := json.Marshal(c.Card)
	if err != nil {
		return 0, err
	}
	helper, err := json.Marshal(s.Cards[0])
	if err != nil {
		return 0, err
	}
	hello, err := core.SealHello(s.Secret, string(helper), string(card))
	if err != nil {
		return 0, err
	}
	b, err := json.Marshal(map[string]any{"code": s.Code, "person": c.Card.Person, "age": c.Card.Age, "sign": c.Card.Sign, "hello": hello})
	if err != nil {
		return 0, err
	}
	var out struct{ Cursor uint64 }
	err = c.Do("POST", "/v1/join", b, &out)
	return out.Cursor, err
}

// Headers lists the locks of what came after a cursor.
func (c *Client) Headers(after uint64) (list json.RawMessage, next uint64, more bool, err error) {
	var out struct {
		Headers json.RawMessage
		Next    uint64
		More    bool
	}
	err = c.Do("GET", fmt.Sprintf("/v1/headers?after=%d", after), nil, &out)
	return out.Headers, out.Next, out.More, err
}

// ReadHistory fetches and reads the file of a history message.
func (c *Client) ReadHistory(f core.File) (*History, error) {
	raw, err := c.Download(f)
	if err != nil {
		return nil, err
	}
	h := &History{Keys: map[string]string{}, Hidden: map[string]string{}}
	for _, line := range strings.Split(strings.TrimSuffix(string(raw), "\n"), "\n") {
		kind, rest, _ := strings.Cut(line, " ")
		id, value, _ := strings.Cut(rest, " ")
		switch kind {
		case "card":
			var card core.Card
			if err := json.Unmarshal([]byte(rest), &card); err != nil {
				return nil, err
			}
			h.Cards = append(h.Cards, card)
		case "key":
			h.Keys[id] = value
		case "hidden":
			h.Hidden[id] = value
		}
	}
	return h, nil
}

// OpenOld opens an event from before this phone joined.
func (c *Client) OpenOld(h *History, e Event) (*core.Message, error) {
	key, ok := h.Keys[e.ID]
	if !ok {
		return c.Open(e)
	}
	s, err := core.OpenOldMessage(key, c.cards(), c.Chat, e.ID, e.Device, e.Data)
	if err != nil {
		return nil, err
	}
	var m core.Message
	return &m, json.Unmarshal([]byte(s), &m)
}
