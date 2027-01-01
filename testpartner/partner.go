// Package testpartner runs the real server and a pretend partner inside the
// app, so that everything can be tried on one phone without disturbing anyone.
// It has its own keys and storage and never touches the real chat.
package testpartner

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"image"
	"image/color"
	"image/jpeg"
	"math"
	"math/rand/v2"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"messageapp/client"
	"messageapp/core"
	"messageapp/server"
)

type state struct {
	Identity string    `json:"identity"`
	Card     core.Card `json:"card"`
	Chat     string    `json:"chat"`
	Recovery string    `json:"recovery"`
	Peer     core.Card `json:"peer"`
	Cursor   uint64    `json:"cursor"`
	Seq      int64     `json:"seq"`
	Count    int       `json:"count"`
	Hidden   string    `json:"hidden"`             // the key for hidden text
	Told     bool      `json:"told"`               // the phone has been sent its public half
	Arriving bool      `json:"arriving,omitempty"` // on a new phone, waiting for the history
}

// Partner is the pretend partner together with the pretend Pi.
type Partner struct {
	dir string
	srv *server.Server

	mu     sync.Mutex // guards what follows
	st     state
	ln     net.Listener
	web    *http.Server
	port   int
	off    bool
	closed bool
	stop   chan struct{}
	wg     sync.WaitGroup

	sendMu sync.Mutex // one message at a time, so the running numbers stay in order

	// Pause before the partner receives, reads and answers.
	Pace int // milliseconds
}

// Start opens or creates the test chat in dir.
func Start(dir string) (*Partner, error) {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	p := &Partner{dir: dir, stop: make(chan struct{}), Pace: 1500}
	raw, err := os.ReadFile(p.file())
	switch {
	case errors.Is(err, os.ErrNotExist):
		if err := p.create(); err != nil {
			return nil, err
		}
	case err != nil:
		return nil, err
	default:
		if err := json.Unmarshal(raw, &p.st); err != nil {
			return nil, err
		}
	}
	if p.st.Hidden == "" { // new, or made before version 0.6
		if p.st.Hidden, err = core.NewHiddenKey(); err != nil {
			return nil, err
		}
		if p.st.Card.Hidden, err = core.HiddenRecipient(p.st.Hidden); err != nil {
			return nil, err
		}
		if err := p.save(); err != nil {
			return nil, err
		}
	}
	if p.srv, err = server.New(filepath.Join(dir, "server"), nil); err != nil {
		return nil, err
	}
	if err := p.listen(); err != nil {
		p.srv.Close()
		return nil, err
	}
	if p.srv.Devices() == 0 {
		code, err := p.srv.NewCode()
		if err == nil {
			err = p.client().Join(code)
		}
		if err != nil {
			p.Stop()
			return nil, err
		}
	}
	p.wg.Add(1)
	go p.run()
	return p, nil
}

func (p *Partner) file() string { return filepath.Join(p.dir, "partner.json") }

func (p *Partner) create() error {
	id, err := core.NewIdentity()
	if err != nil {
		return err
	}
	card, err := core.MakeCard(id, core.NewID(), "Test partner")
	if err != nil {
		return err
	}
	key, err := core.NewRecoveryKey()
	if err != nil {
		return err
	}
	p.st = state{Identity: id, Chat: core.NewID()}
	if p.st.Recovery, err = core.RecoveryRecipient(key); err != nil {
		return err
	}
	if err := json.Unmarshal([]byte(card), &p.st.Card); err != nil {
		return err
	}
	return p.save()
}

func (p *Partner) save() error {
	raw, err := json.Marshal(p.st)
	if err != nil {
		return err
	}
	tmp := p.file() + ".tmp"
	if err := os.WriteFile(tmp, raw, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, p.file())
}

func (p *Partner) listen() error {
	ln, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", p.port))
	if err != nil {
		return err
	}
	p.ln, p.port = ln, ln.Addr().(*net.TCPAddr).Port
	p.web = &http.Server{Handler: p.srv, ReadHeaderTimeout: 10 * time.Second}
	go p.web.Serve(ln)
	return nil
}

// URL is the address of the pretend Pi. It changes each time the app starts.
func (p *Partner) URL() string { return fmt.Sprintf("http://127.0.0.1:%d", p.port) }

// SetupCode is what the partner's phone would show as a QR code.
func (p *Partner) SetupCode() (string, error) {
	code, err := p.srv.NewCode()
	if err != nil {
		return "", err
	}
	p.mu.Lock()
	s := core.Setup{URL: p.URL(), Code: code, Chat: p.st.Chat, Recovery: p.st.Recovery, Cards: []core.Card{p.st.Card}}
	p.mu.Unlock()
	raw, err := json.Marshal(s)
	if err != nil {
		return "", err
	}
	return core.EncodeSetup(string(raw))
}

// Accept is the partner scanning the phone's own QR code.
func (p *Partner) Accept(code string) error {
	raw, err := core.DecodeSetup(code)
	if err != nil {
		return err
	}
	var s core.Setup
	if err := json.Unmarshal([]byte(raw), &s); err != nil {
		return err
	}
	if len(s.Cards) != 1 {
		return errors.New("the code has no phone in it")
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	p.st.Peer = s.Cards[0]
	return p.save()
}

// SetOff pretends that the Pi is switched off, or turns it on again.
func (p *Partner) SetOff(off bool) error {
	p.mu.Lock()
	defer p.mu.Unlock()
	if off == p.off || p.closed {
		return nil
	}
	if off {
		p.off = true
		return p.web.Close()
	}
	if err := p.listen(); err != nil {
		return err
	}
	p.off = false
	return nil
}

// Off reports whether the pretend Pi is switched off.
func (p *Partner) Off() bool { p.mu.Lock(); defer p.mu.Unlock(); return p.off }

// Stop closes everything. What is stored stays.
func (p *Partner) Stop() {
	p.mu.Lock()
	if p.closed {
		p.mu.Unlock()
		return
	}
	p.closed = true
	close(p.stop)
	p.web.Close()
	p.mu.Unlock()
	p.wg.Wait()
	p.srv.Close()
}

// SayHello makes the partner write first. kind is "text" or "photo".
func (p *Partner) SayHello(kind string) error {
	if kind == "photo" {
		return p.sendPhoto()
	}
	return p.sendText("Hello! This is a message you didn't ask for, so you can check the notification.")
}

func (p *Partner) client() *client.Client {
	p.mu.Lock()
	defer p.mu.Unlock()
	c := &client.Client{URL: p.URL(), Identity: p.st.Identity, Card: p.st.Card, Chat: p.st.Chat, Recovery: p.st.Recovery,
		Cards: []core.Card{p.st.Card}, HTTP: &http.Client{Timeout: time.Minute}}
	if p.st.Peer.Device != "" {
		c.Cards = append(c.Cards, p.st.Peer)
	}
	return c
}

func (p *Partner) send(m core.Message, o client.Outgoing) error {
	p.sendMu.Lock()
	defer p.sendMu.Unlock()
	p.mu.Lock()
	if p.st.Peer.Device == "" {
		p.mu.Unlock()
		return errors.New("the test chat isn't set up yet")
	}
	m.Seq = p.st.Seq + 1
	p.mu.Unlock()
	m.ID, m.At = core.NewID(), time.Now().UnixMilli()
	if err := p.client().Send(m, o); err != nil {
		return err
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	p.st.Seq = m.Seq
	return p.save()
}

func (p *Partner) sendText(s string) error {
	return p.send(core.Message{Type: "text", Text: s}, client.Outgoing{})
}

func (p *Partner) receipt(state string, ids []string) error {
	return p.send(core.Message{Type: "receipt", State: state, IDs: ids}, client.Outgoing{Quiet: true})
}

func (p *Partner) react(to, emoji string) error {
	return p.send(core.Message{Type: "reaction", IDs: []string{to}, Emoji: emoji}, client.Outgoing{})
}

func (p *Partner) sendPhoto() error {
	full, thumb, w, h, err := drawPicture()
	if err != nil {
		return err
	}
	c := p.client()
	f, err := c.Upload(full)
	if err != nil {
		return err
	}
	t, err := c.Upload(thumb)
	if err != nil {
		return err
	}
	return p.send(core.Message{Type: "photo", Photo: &core.Photo{Full: f, Thumb: t, Width: w, Height: h, Mime: "image/jpeg"}},
		client.Outgoing{Blobs: []string{f.ID, t.ID}})
}

func (p *Partner) sendVoice() error {
	tune, ms := playTune()
	f, err := p.client().Upload(tune)
	if err != nil {
		return err
	}
	return p.send(core.Message{Type: "voice", Voice: &core.Voice{File: f, Ms: ms, Mime: "audio/wav"}}, client.Outgoing{Blobs: []string{f.ID}})
}

func (p *Partner) sendFile(name, mime string, data []byte) error {
	f, err := p.client().Upload(data)
	if err != nil {
		return err
	}
	return p.send(core.Message{Type: "file", Doc: &core.Doc{File: f, Name: name, Mime: mime}}, client.Outgoing{Blobs: []string{f.ID}})
}

func (p *Partner) sleep(d time.Duration) bool {
	select {
	case <-p.stop:
		return false
	case <-time.After(d):
		return true
	}
}

func (p *Partner) pace() time.Duration { return time.Duration(p.Pace) * time.Millisecond }

func (p *Partner) run() {
	defer p.wg.Done()
	for {
		p.mu.Lock()
		ready, cursor := p.st.Peer.Device != "" && !p.off, p.st.Cursor
		p.mu.Unlock()
		if !ready {
			if !p.sleep(300 * time.Millisecond) {
				return
			}
			continue
		}
		if !p.arriving() && !p.tell() {
			if !p.sleep(time.Second) {
				return
			}
			continue
		}
		c := p.client()
		if p.arriving() {
			if !p.arrive(c) && !p.sleep(time.Second) {
				return
			}
			continue
		}
		events, next, err := c.Events(cursor, 20)
		if err != nil {
			if !p.sleep(time.Second) {
				return
			}
			continue
		}
		var got []*core.Message
		for _, e := range events {
			if e.Device == c.Card.Device {
				continue
			}
			m, err := c.Open(e)
			if err == nil && m.Type == "profile" {
				p.learn(m.Card)
			}
			if err == nil && (m.Type == "text" || m.Type == "photo" || m.Type == "voice" || m.Type == "file") {
				got = append(got, m)
			}
		}
		if len(got) > 0 && !p.answer(c, got) {
			// Not all of it went out, for example because the Pi was switched
			// off. Try again from the same place.
			if !p.sleep(time.Second) {
				return
			}
			continue
		}
		p.mu.Lock()
		p.st.Cursor = next
		p.save()
		p.mu.Unlock()
	}
}

// tell sends the partner's card once, with the key for hidden text.
func (p *Partner) tell() bool {
	p.mu.Lock()
	told, card := p.st.Told, p.st.Card
	p.mu.Unlock()
	if told {
		return true
	}
	if p.send(core.Message{Type: "profile", Card: &card}, client.Outgoing{Quiet: true}) != nil {
		return false
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	p.st.Told = true
	return p.save() == nil
}

// learn takes in the phone's new key for hidden text. The phone has signed it.
func (p *Partner) learn(c *core.Card) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if c.Device == p.st.Peer.Device && c.Hidden != "" {
		p.st.Peer.Hidden = c.Hidden
		p.save()
	}
}

func (p *Partner) sendHidden(text string, parts ...string) error {
	list, err := json.Marshal(parts)
	if err != nil {
		return err
	}
	p.mu.Lock()
	cards, err := json.Marshal([]core.Card{p.st.Card, p.st.Peer})
	recovery := p.st.Recovery
	p.mu.Unlock()
	if err != nil {
		return err
	}
	hidden, err := core.SealHidden(string(cards), recovery, string(list))
	if err != nil {
		return p.sendText("I can't send hidden text yet. The phone needs a screen lock first.")
	}
	return p.send(core.Message{Type: "text", Text: text, Hidden: hidden}, client.Outgoing{})
}

func (p *Partner) answer(c *client.Client, got []*core.Message) bool {
	var ids []string
	for _, m := range got {
		ids = append(ids, m.ID)
	}
	if !p.sleep(p.pace()) || p.receipt("delivered", ids) != nil {
		return false
	}
	if !p.sleep(p.pace()) || p.receipt("read", ids) != nil {
		return false
	}
	if !p.sleep(p.pace()) {
		return false
	}
	last := got[len(got)-1]
	if last.Type == "photo" {
		if p.react(last.ID, "❤️") != nil {
			return false
		}
		return p.sendText(p.describe(c, last.Photo)) == nil
	}
	if last.Type == "voice" {
		data, err := c.Download(last.Voice.File)
		if err != nil {
			return p.sendText("Your voice message arrived, but I couldn't open it: "+err.Error()) == nil
		}
		return p.sendText(fmt.Sprintf("I got your voice message: %d seconds, %d kB. I can't listen, but you can play it back yourself.",
			(last.Voice.Ms+500)/1000, len(data)/1000)) == nil
	}
	if last.Type == "file" {
		data, err := c.Download(last.Doc.File)
		if err != nil {
			return p.sendText("Your file arrived, but I couldn't open it: "+err.Error()) == nil
		}
		return p.sendText(fmt.Sprintf("I got your file \"%s\", %d bytes.", last.Doc.Name, len(data))) == nil
	}
	if last.Hidden != "" {
		p.mu.Lock()
		key := p.st.Hidden
		p.mu.Unlock()
		raw, err := core.OpenHidden(key, last.Hidden)
		if err != nil {
			return p.sendText("Your hidden text arrived, but I couldn't open it: "+err.Error()) == nil
		}
		var parts []string
		json.Unmarshal([]byte(raw), &parts)
		n := 0
		for _, s := range parts {
			n += len([]rune(s))
		}
		return p.sendText(fmt.Sprintf("Your hidden text arrived and I could open it: %d characters. I won't repeat it here.", n)) == nil
	}
	if last.Reply != "" {
		return p.send(core.Message{Type: "text", Text: "I can see which message you replied to.", Reply: last.ID}, client.Outgoing{}) == nil
	}
	words := strings.ToLower(last.Text)
	if strings.Contains(words, "reply") {
		return p.send(core.Message{Type: "text", Text: "This is a reply to your message. Tap the quote to go to it.", Reply: last.ID}, client.Outgoing{}) == nil
	}
	if strings.Contains(words, "hidden") {
		return p.sendHidden("The made-up door code is "+core.HiddenMark+". Tap the bar to see it.", fmt.Sprintf("%04d", rand.IntN(10000))) == nil
	}
	if strings.Contains(words, "voice") {
		return p.sendVoice() == nil
	}
	if strings.Contains(words, "pdf") {
		return p.sendFile("Test document.pdf", "application/pdf", drawPDF()) == nil
	}
	if strings.Contains(words, "file") {
		return p.sendFile("Test notes.txt", "text/plain", []byte("These are made-up notes from the test partner.\n")) == nil
	}
	if strings.Contains(words, "react") {
		return p.react(last.ID, emojis[rand.IntN(len(emojis))]) == nil
	}
	if strings.Contains(words, "photo") || strings.Contains(words, "picture") {
		return p.sendPhoto() == nil
	}
	p.mu.Lock()
	n := p.st.Count
	p.st.Count++
	p.mu.Unlock()
	if n%4 == 2 {
		return p.sendPhoto() == nil
	}
	return p.sendText(replies[n%len(replies)]) == nil
}

var emojis = []string{"👍", "👎", "❤️", "😂", "😮", "😢"}

var replies = []string{
	"Got it! I'm only a test partner, so nobody else sees this. Write \"photo\" and I'll send you a made-up picture.",
	"That arrived safely. Try sending me a photo, with and without \"Original\".",
	"Here's a thought: switch on \"Pretend the Pi is off\" in the settings, send me something, then switch it off again.",
	"Press and hold this message to react to it. Write \"react\" and I'll react to yours.",
	"Swipe this message to the right to reply to it. Write \"reply\" and I'll reply to yours.",
	"Try a voice message: tap the microphone. Write \"voice\" and I'll send you a little tune.",
	"Send me any file with the paperclip. Write \"PDF\" or \"file\" and I'll send you one.",
	"Write \"hidden\" and I'll send you hidden text to open with your fingerprint.",
	"Long messages work too. This one goes on for a while, so you can see how a longer text looks in the chat, how the lines break, and whether it's still easy to read on your phone.",
}

func (p *Partner) describe(c *client.Client, ph *core.Photo) string {
	data, err := c.Download(ph.Full)
	if err != nil {
		return "Your photo's message arrived, but I couldn't open the photo itself: " + err.Error()
	}
	kind := "reduced"
	if ph.Original {
		kind = "original"
	}
	place := ""
	if ph.Mime == "image/jpeg" {
		place = " It doesn't say where it was taken."
		if hasPlace(data) {
			place = " It says where it was taken."
		}
	}
	return fmt.Sprintf("Lovely picture! I got the %s photo: %d × %d, %.1f MB.%s", kind, ph.Width, ph.Height, float64(len(data))/1e6, place)
}

// playTune makes a short melody as a WAV file, in place of a voice.
func playTune() ([]byte, int64) {
	const rate = 16000
	const each = rate * 2 / 5
	scale := []float64{262, 294, 330, 392, 440, 523}
	var pcm []byte
	for range 10 {
		f := scale[rand.IntN(len(scale))]
		for i := range each {
			t := float64(i) / rate
			v := math.Sin(2*math.Pi*f*t) * math.Exp(-5*t) * math.Min(1, t*200)
			pcm = binary.LittleEndian.AppendUint16(pcm, uint16(int16(v*12000)))
		}
	}
	h := append([]byte("RIFF"), binary.LittleEndian.AppendUint32(nil, uint32(36+len(pcm)))...)
	h = append(h, "WAVEfmt "...)
	for _, v := range []uint32{16, 1 | 1<<16, rate, rate * 2, 2 | 16<<16} { // PCM, one channel, 16 bits
		h = binary.LittleEndian.AppendUint32(h, v)
	}
	h = binary.LittleEndian.AppendUint32(append(h, "data"...), uint32(len(pcm)))
	return append(h, pcm...), 10 * each * 1000 / rate
}

// drawPDF makes a document with two pages.
func drawPDF() []byte {
	page := func(n int) string {
		s := fmt.Sprintf("BT /F 32 Tf 60 740 Td (Test document) Tj /F 16 Tf 0 -40 Td (This is page %d of 2. Everything in it is made up.) Tj", n)
		for i := range 20 {
			s += fmt.Sprintf(" 0 -26 Td (Line %d, to try zooming in on.) Tj", i+1)
		}
		return s + " ET"
	}
	objects := []string{
		"<</Type/Catalog/Pages 2 0 R>>",
		"<</Type/Pages/Kids[3 0 R 4 0 R]/Count 2/MediaBox[0 0 595 842]/Resources<</Font<</F 7 0 R>>>>>>",
		"<</Type/Page/Parent 2 0 R/Contents 5 0 R>>",
		"<</Type/Page/Parent 2 0 R/Contents 6 0 R>>",
	}
	for n := range 2 {
		s := page(n + 1)
		objects = append(objects, fmt.Sprintf("<</Length %d>>stream\n%s\nendstream", len(s), s))
	}
	objects = append(objects, "<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>")
	var b bytes.Buffer
	b.WriteString("%PDF-1.4\n")
	table := fmt.Sprintf("xref\n0 %d\n0000000000 65535 f \n", len(objects)+1)
	for i, o := range objects {
		table += fmt.Sprintf("%010d 00000 n \n", b.Len())
		fmt.Fprintf(&b, "%d 0 obj\n%s\nendobj\n", i+1, o)
	}
	at := b.Len()
	fmt.Fprintf(&b, "%strailer<</Size %d/Root 1 0 R>>\nstartxref\n%d\n%%%%EOF\n", table, len(objects)+1, at)
	return b.Bytes()
}

// drawPicture makes a simple landscape, different each time.
func drawPicture() (full, thumb []byte, w, h int, err error) {
	w, h = 1600, 1200
	if rand.IntN(3) == 0 {
		w, h = h, w
	}
	hue := rand.Float64()
	sunX, sunY := 0.2+0.6*rand.Float64(), 0.15+0.25*rand.Float64()
	phase := [3]float64{rand.Float64() * 6, rand.Float64() * 6, rand.Float64() * 6}
	draw := func(w, h int) ([]byte, error) {
		img := image.NewRGBA(image.Rect(0, 0, w, h))
		var ridges [3][]float64
		for i := range 3 {
			f := float64(i)
			for x := range w {
				fx := float64(x) / float64(w)
				ridges[i] = append(ridges[i], 0.5+0.15*f+0.06*math.Sin(fx*(4+2*f)+phase[i])+0.02*math.Sin(fx*(13+5*f)+phase[i]*2))
			}
		}
		var hills [3]color.RGBA
		for i := range 3 {
			hills[i] = shade(hue+0.5, 0.35+0.1*float64(i), 0.62-0.17*float64(i))
		}
		for y := range h {
			fy := float64(y) / float64(h)
			sky := mix(shade(hue, 0.45, 0.75), shade(hue+0.12, 0.25, 1), fy*1.6)
			for x := range w {
				fx := float64(x) / float64(w)
				c := sky
				dx, dy := (fx-sunX)*float64(w)/float64(h), fy-sunY
				if math.Hypot(dx, dy) < 0.07 {
					c = color.RGBA{255, 246, 214, 255}
				}
				for i := range 3 {
					if fy > ridges[i][x] {
						c = hills[i]
					}
				}
				img.SetRGBA(x, y, c)
			}
		}
		var b bytes.Buffer
		err := jpeg.Encode(&b, img, &jpeg.Options{Quality: 85})
		return b.Bytes(), err
	}
	if full, err = draw(w, h); err == nil {
		thumb, err = draw(w/4, h/4)
	}
	return
}

func mix(a, b color.RGBA, t float64) color.RGBA {
	t = min(max(t, 0), 1)
	m := func(x, y uint8) uint8 { return uint8(float64(x) + (float64(y)-float64(x))*t) }
	return color.RGBA{m(a.R, b.R), m(a.G, b.G), m(a.B, b.B), 255}
}

func shade(h, s, v float64) color.RGBA {
	f := func(n float64) uint8 {
		k := math.Mod(n+h*6, 6)
		return uint8(255 * (v - v*s*math.Max(0, math.Min(math.Min(k, 4-k), 1))))
	}
	return color.RGBA{f(5), f(3), f(1), 255}
}
