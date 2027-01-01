package testpartner

import (
	"encoding/json"
	"errors"
	"fmt"

	"messageapp/client"
	"messageapp/core"
)

func (p *Partner) arriving() bool { p.mu.Lock(); defer p.mu.Unlock(); return p.st.Arriving }

// NewPhone is the partner scanning the code for a new phone, after the old one
// was lost. The old phone's keys are thrown away.
func (p *Partner) NewPhone(code string) error {
	text, err := core.DecodeSetup(code)
	if err != nil {
		return err
	}
	var s core.Setup
	if err := json.Unmarshal([]byte(text), &s); err != nil {
		return err
	}
	if s.Who == nil {
		return errors.New("this code isn't for a new phone")
	}
	id, err := core.NewIdentity()
	if err != nil {
		return err
	}
	made, err := core.MakeCard(id, s.Who.Person, s.Who.Name)
	if err != nil {
		return err
	}
	hidden, err := core.NewHiddenKey()
	if err != nil {
		return err
	}
	var card core.Card
	if err := json.Unmarshal([]byte(made), &card); err != nil {
		return err
	}
	if card.Hidden, err = core.HiddenRecipient(hidden); err != nil {
		return err
	}
	c := p.client()
	c.Identity, c.Card, c.Chat, c.Recovery = id, card, s.Chat, s.Recovery
	cursor, err := c.JoinAs(s)
	if err != nil {
		return err
	}
	p.sendMu.Lock()
	defer p.sendMu.Unlock()
	p.mu.Lock()
	defer p.mu.Unlock()
	p.st = state{Identity: id, Card: card, Chat: s.Chat, Recovery: s.Recovery, Peer: s.Cards[0], Cursor: cursor, Count: p.st.Count, Hidden: hidden, Told: true, Arriving: true}
	return p.save()
}

// arrive waits for the history and reads all of it, like a real new phone.
func (p *Partner) arrive(c *client.Client) bool {
	p.mu.Lock()
	cursor := p.st.Cursor
	p.mu.Unlock()
	events, _, err := c.Events(cursor, 20)
	if err != nil {
		return false
	}
	for _, e := range events {
		m, err := c.Open(e)
		if err != nil || m.Type != "history" || m.To != c.Card.Device {
			continue
		}
		h, err := c.ReadHistory(*m.File)
		if err != nil {
			return false
		}
		c.Cards = h.Cards
		read, closed := 0, 0
		for at := uint64(0); at < e.Cursor; {
			old, next, err := c.Events(at, 0)
			if err != nil {
				return false
			}
			if next == at {
				break
			}
			at = next
			for _, o := range old {
				if o.Cursor > e.Cursor || o.Device == c.Card.Device {
					continue
				}
				switch m, err := c.OpenOld(h, o); {
				case err != nil:
					closed++
				case m.Type == "text" || m.Type == "photo" || m.Type == "voice" || m.Type == "file":
					read++
				}
			}
		}
		p.mu.Lock()
		for _, card := range h.Cards { // with the key for hidden text, which the code leaves out
			if card.Device == p.st.Peer.Device {
				p.st.Peer = card
			}
		}
		p.st.Arriving, p.st.Cursor = false, e.Cursor
		err = p.save()
		card := p.st.Card
		p.mu.Unlock()
		if err != nil {
			return false
		}
		text := fmt.Sprintf("I'm back, on a new phone. I can read all %d messages from before.", read)
		if closed > 0 {
			text = fmt.Sprintf("I'm back, on a new phone. I can read %d messages from before, but not %d others.", read, closed)
		}
		p.send(core.Message{Type: "phones", Card: &card, IDs: []string{m.ID}}, client.Outgoing{Quiet: true})
		p.sendText(text)
		return true
	}
	return true
}
