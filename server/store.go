package server

import (
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"time"

	bolt "go.etcd.io/bbolt"

	"messageapp/core"
)

var (
	errOffset  = errors.New("wrong offset")
	errDamaged = errors.New("hash does not match")
	errTaken   = errors.New("id already used")
	errNoBlob  = errors.New("file not uploaded")

	bDevices = []byte("devices")
	bCodes   = []byte("codes")
	bEvents  = []byte("events") // cursor -> eventRow
	bByID    = []byte("byid")   // event ID -> cursor
	bBlobs   = []byte("blobs")
)

type device struct {
	ID        string `json:"id"`
	Person    string `json:"person"`
	Sign      string `json:"sign"`
	Push      string `json:"push,omitempty"`
	JoinedAt  int64  `json:"joinedAt"`
	RemovedAt int64  `json:"removedAt,omitempty"`
	Hello     []byte `json:"hello,omitempty"`  // a new phone's card, encrypted for the phone that invited it
	Cursor    uint64 `json:"cursor,omitempty"` // the last event when it joined
}

type eventRow struct {
	ID        string   `json:"id"`
	Device    string   `json:"device"`
	Person    string   `json:"person"`
	At        int64    `json:"at"`
	SHA256    string   `json:"sha256"`
	Blobs     []string `json:"blobs,omitempty"`
	DeletedAt int64    `json:"deletedAt,omitempty"`
	SavedAt   int64    `json:"savedAt,omitempty"` // the receiver has it in the gallery: the backup may drop the full photo
}

type blobRow struct {
	Device   string `json:"device"`
	Total    int64  `json:"total"`
	SHA256   string `json:"sha256"`
	Complete bool   `json:"complete"`
}

// store keeps a small index in one database file, and each encrypted message
// and photo as a file of its own. A file is always safely on disk before the
// index mentions it.
type store struct {
	dir    string
	db     *bolt.DB
	blobMu sync.Mutex
}

func openStore(dir string) (*store, error) {
	for _, d := range []string{"events", "blobs"} {
		if err := os.MkdirAll(filepath.Join(dir, d), 0o700); err != nil {
			return nil, err
		}
	}
	db, err := bolt.Open(filepath.Join(dir, "index.db"), 0o600, &bolt.Options{Timeout: 3 * time.Second})
	if err != nil {
		return nil, fmt.Errorf("open index: %w", err)
	}
	err = db.Update(func(tx *bolt.Tx) error {
		for _, b := range [][]byte{bDevices, bCodes, bEvents, bByID, bBlobs} {
			if _, err := tx.CreateBucketIfNotExists(b); err != nil {
				return err
			}
		}
		return nil
	})
	if err != nil {
		db.Close()
		return nil, err
	}
	return &store{dir: dir, db: db}, nil
}

func (s *store) close() error { return s.db.Close() }

func (s *store) eventPath(id string) string { return filepath.Join(s.dir, "events", id+".age") }
func (s *store) blobPath(id string) string  { return filepath.Join(s.dir, "blobs", id+".age") }

func get(b *bolt.Bucket, key string, v any) (bool, error) {
	raw := b.Get([]byte(key))
	if raw == nil {
		return false, nil
	}
	return true, json.Unmarshal(raw, v)
}

func put(b *bolt.Bucket, key []byte, v any) error {
	raw, err := json.Marshal(v)
	if err != nil {
		return err
	}
	return b.Put(key, raw)
}

func (s *store) device(id string) (*device, error) {
	var d device
	var found bool
	err := s.db.View(func(tx *bolt.Tx) (err error) {
		found, err = get(tx.Bucket(bDevices), id, &d)
		return
	})
	if !found || err != nil {
		return nil, err
	}
	return &d, nil
}

func (s *store) devices() ([]device, error) {
	var out []device
	err := s.db.View(func(tx *bolt.Tx) error {
		return tx.Bucket(bDevices).ForEach(func(_, v []byte) error {
			var d device
			if err := json.Unmarshal(v, &d); err != nil {
				return err
			}
			if d.RemovedAt == 0 {
				out = append(out, d)
			}
			return nil
		})
	})
	return out, err
}

func (s *store) changeDevice(id string, f func(*device)) error {
	return s.db.Update(func(tx *bolt.Tx) error {
		b := tx.Bucket(bDevices)
		var d device
		if ok, err := get(b, id, &d); !ok || err != nil {
			return err
		}
		f(&d)
		return put(b, []byte(id), d)
	})
}

// removeDevice also cancels every setup code that hasn't been used. Whoever
// has the phone could have made one.
func (s *store) removeDevice(id string, at time.Time) error {
	return s.db.Update(func(tx *bolt.Tx) error {
		b := tx.Bucket(bDevices)
		var d device
		if ok, err := get(b, id, &d); !ok || err != nil {
			return err
		}
		if d.RemovedAt == 0 {
			d.RemovedAt = at.UnixMilli()
		}
		d.Push = ""
		if err := put(b, []byte(id), d); err != nil {
			return err
		}
		if err := tx.DeleteBucket(bCodes); err != nil {
			return err
		}
		_, err := tx.CreateBucket(bCodes)
		return err
	})
}

func (s *store) setPush(id, token string) error {
	return s.changeDevice(id, func(d *device) { d.Push = token })
}

func (s *store) clearPush(id, token string) error {
	return s.changeDevice(id, func(d *device) {
		if d.Push == token {
			d.Push = ""
		}
	})
}

func (s *store) addCode(hash string, expires time.Time) error {
	return s.db.Update(func(tx *bolt.Tx) error { return put(tx.Bucket(bCodes), []byte(hash), expires.UnixMilli()) })
}

// join uses up a code. A phone that lost the answer may safely ask again.
func (s *store) join(hash string, d *device, now time.Time) (ok bool, err error) {
	err = s.db.Update(func(tx *bolt.Tx) error {
		var have device
		found, err := get(tx.Bucket(bDevices), d.ID, &have)
		if err != nil {
			return err
		}
		if found {
			ok = have.RemovedAt == 0 && have.Person == d.Person
			*d = have
			return nil
		}
		var expires int64
		found, err = get(tx.Bucket(bCodes), hash, &expires)
		if err != nil || !found {
			return err
		}
		if err := tx.Bucket(bCodes).Delete([]byte(hash)); err != nil {
			return err
		}
		if now.UnixMilli() > expires {
			return nil
		}
		ok = true
		d.Cursor = tx.Bucket(bEvents).Sequence()
		return put(tx.Bucket(bDevices), []byte(d.ID), d)
	})
	return ok && err == nil, err
}

func (s *store) blobRow(id string) (row blobRow, found bool, err error) {
	err = s.db.View(func(tx *bolt.Tx) (err error) {
		found, err = get(tx.Bucket(bBlobs), id, &row)
		return
	})
	return
}

func (s *store) blobStatus(id string) (int64, bool, error) {
	s.blobMu.Lock()
	defer s.blobMu.Unlock()
	row, found, err := s.blobRow(id)
	if err != nil || !found {
		return 0, false, err
	}
	if row.Complete {
		return row.Total, true, nil
	}
	return partSize(s.blobPath(id) + ".part"), false, nil
}

func partSize(path string) int64 {
	if st, err := os.Stat(path); err == nil {
		return st.Size()
	}
	return 0
}

func (s *store) putChunk(id string, d *device, offset, total int64, sum string, body []byte) (int64, bool, error) {
	s.blobMu.Lock()
	defer s.blobMu.Unlock()
	row, found, err := s.blobRow(id)
	if err != nil {
		return 0, false, err
	}
	want := blobRow{Device: d.ID, Total: total, SHA256: sum}
	if found && (row.Device != want.Device || row.Total != total || row.SHA256 != sum) {
		return 0, false, errTaken
	}
	if row.Complete {
		return total, true, nil
	}
	part := s.blobPath(id) + ".part"
	have := partSize(part)
	if offset != have {
		return have, false, errOffset
	}
	if have+int64(len(body)) > total {
		return have, false, errOffset
	}
	if !found {
		if err := s.db.Update(func(tx *bolt.Tx) error { return put(tx.Bucket(bBlobs), []byte(id), want) }); err != nil {
			return 0, false, err
		}
	}
	if err := appendSync(part, have, body); err != nil {
		return have, false, err
	}
	have += int64(len(body))
	if have < total {
		return have, false, nil
	}
	data, err := os.ReadFile(part)
	if err != nil {
		return have, false, err
	}
	if core.SHA256(data) != sum {
		os.Remove(part)
		return 0, false, errDamaged
	}
	if err := os.Rename(part, s.blobPath(id)); err != nil {
		return have, false, err
	}
	if err := syncDir(filepath.Dir(part)); err != nil {
		return have, false, err
	}
	want.Complete = true
	err = s.db.Update(func(tx *bolt.Tx) error { return put(tx.Bucket(bBlobs), []byte(id), want) })
	return total, err == nil, err
}

// appendSync cuts off anything after have first, in case an earlier write
// failed half way.
func appendSync(path string, have int64, body []byte) error {
	f, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY, 0o600)
	if err != nil {
		return err
	}
	defer f.Close()
	if _, err := f.WriteAt(body, have); err != nil {
		f.Truncate(have)
		return err
	}
	return f.Sync()
}

func writeSync(path string, data []byte) error {
	tmp := path + ".tmp"
	f, err := os.OpenFile(tmp, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o600)
	if err != nil {
		return err
	}
	_, err = f.Write(data)
	if err == nil {
		err = f.Sync()
	}
	if cerr := f.Close(); err == nil {
		err = cerr
	}
	if err == nil {
		err = os.Rename(tmp, path)
	}
	if err != nil {
		os.Remove(tmp)
		return err
	}
	return syncDir(filepath.Dir(path))
}

func (s *store) openBlob(id string) (*os.File, error) {
	row, found, err := s.blobRow(id)
	if err != nil || !found || !row.Complete {
		return nil, err
	}
	f, err := os.Open(s.blobPath(id))
	if errors.Is(err, os.ErrNotExist) {
		return nil, nil
	}
	return f, err
}

func cursorKey(c uint64) []byte { return binary.BigEndian.AppendUint64(nil, c) }

func (s *store) addEvent(in *eventIn, d *device, at time.Time) (isNew bool, err error) {
	sum := core.SHA256(in.Data)
	// An event that is already here is confirmed again, not stored twice.
	known := func(tx *bolt.Tx) (bool, error) {
		cur := tx.Bucket(bByID).Get([]byte(in.ID))
		if cur == nil {
			return false, nil
		}
		var row eventRow
		if _, err := get(tx.Bucket(bEvents), string(cur), &row); err != nil {
			return true, err
		}
		if row.Device != d.ID || row.SHA256 != sum {
			return true, errTaken
		}
		return true, nil
	}
	var have bool
	if err := s.db.View(func(tx *bolt.Tx) (err error) { have, err = known(tx); return }); have || err != nil {
		return false, err
	}
	if err := writeSync(s.eventPath(in.ID), in.Data); err != nil {
		return false, err
	}
	var remove []string
	err = s.db.Update(func(tx *bolt.Tx) error {
		isNew, remove = false, nil
		if have, err := known(tx); have || err != nil {
			return err
		}
		for _, id := range in.Blobs {
			var b blobRow
			if ok, err := get(tx.Bucket(bBlobs), id, &b); err != nil {
				return err
			} else if !ok || !b.Complete || b.Device != d.ID {
				return errNoBlob
			}
		}
		for _, id := range in.Deletes {
			files, err := markEvent(tx, id, func(row *eventRow) bool {
				if row.Person != d.Person || row.DeletedAt != 0 {
					return false
				}
				row.DeletedAt = at.UnixMilli()
				return true
			})
			if err != nil {
				return err
			}
			if files != nil {
				remove = append(remove, s.eventPath(id))
				for _, b := range files.Blobs {
					remove = append(remove, s.blobPath(b))
					if err := tx.Bucket(bBlobs).Delete([]byte(b)); err != nil {
						return err
					}
				}
			}
		}
		for _, id := range in.Saved {
			if _, err := markEvent(tx, id, func(row *eventRow) bool {
				if row.Person == d.Person || row.SavedAt != 0 {
					return false
				}
				row.SavedAt = at.UnixMilli()
				return true
			}); err != nil {
				return err
			}
		}
		b := tx.Bucket(bEvents)
		cur, err := b.NextSequence()
		if err != nil {
			return err
		}
		isNew = true
		if err := tx.Bucket(bByID).Put([]byte(in.ID), cursorKey(cur)); err != nil {
			return err
		}
		return put(b, cursorKey(cur), eventRow{ID: in.ID, Device: d.ID, Person: d.Person, At: at.UnixMilli(), SHA256: sum, Blobs: in.Blobs})
	})
	if err != nil {
		return false, err
	}
	for _, p := range remove {
		os.Remove(p)
	}
	return isNew, nil
}

func markEvent(tx *bolt.Tx, id string, change func(*eventRow) bool) (*eventRow, error) {
	cur := tx.Bucket(bByID).Get([]byte(id))
	if cur == nil {
		return nil, nil
	}
	var row eventRow
	if _, err := get(tx.Bucket(bEvents), string(cur), &row); err != nil {
		return nil, err
	}
	if !change(&row) {
		return nil, nil
	}
	return &row, put(tx.Bucket(bEvents), append([]byte{}, cur...), row)
}

func (s *store) events(after uint64, limit, maxBytes int) (out []eventOut, next uint64, more bool, err error) {
	next = after
	out = []eventOut{}
	size := 0
	err = s.db.View(func(tx *bolt.Tx) error {
		c := tx.Bucket(bEvents).Cursor()
		for k, v := c.Seek(cursorKey(after + 1)); k != nil; k, v = c.Next() {
			if len(out) >= limit || size >= maxBytes {
				more = true
				return nil
			}
			var row eventRow
			if err := json.Unmarshal(v, &row); err != nil {
				return err
			}
			cur := binary.BigEndian.Uint64(k)
			if row.DeletedAt == 0 {
				data, err := os.ReadFile(s.eventPath(row.ID))
				if err != nil && !errors.Is(err, os.ErrNotExist) {
					return err
				}
				if err == nil {
					out = append(out, eventOut{Cursor: cur, ID: row.ID, Device: row.Device, At: row.At, Data: data})
					size += len(data)
				}
			}
			next = cur
		}
		return nil
	})
	return
}

// headers returns the locks of events after a cursor, and of their files.
func (s *store) headers(after uint64, limit int) (out []core.Header, next uint64, more bool, err error) {
	next = after
	var rows []eventRow
	err = s.db.View(func(tx *bolt.Tx) error {
		c := tx.Bucket(bEvents).Cursor()
		for k, v := c.Seek(cursorKey(after + 1)); k != nil; k, v = c.Next() {
			if len(rows) >= limit {
				more = true
				return nil
			}
			var row eventRow
			if err := json.Unmarshal(v, &row); err != nil {
				return err
			}
			next = binary.BigEndian.Uint64(k)
			if row.DeletedAt == 0 {
				rows = append(rows, row)
			}
		}
		return nil
	})
	if err == nil {
		out, err = s.locks(rows)
	}
	return
}

func (s *store) headersOf(ids []string) ([]core.Header, error) {
	var rows []eventRow
	err := s.db.View(func(tx *bolt.Tx) error {
		for _, id := range ids {
			cur := tx.Bucket(bByID).Get([]byte(id))
			if cur == nil {
				continue
			}
			var row eventRow
			if _, err := get(tx.Bucket(bEvents), string(cur), &row); err != nil {
				return err
			}
			if row.DeletedAt == 0 {
				rows = append(rows, row)
			}
		}
		return nil
	})
	if err != nil {
		return nil, err
	}
	return s.locks(rows)
}

func (s *store) locks(rows []eventRow) ([]core.Header, error) {
	out := []core.Header{}
	add := func(id, path string) error {
		f, err := os.Open(path)
		if errors.Is(err, os.ErrNotExist) {
			return nil // deleted in the meantime
		} else if err != nil {
			return err
		}
		defer f.Close()
		h, err := core.ReadHeader(f)
		if err != nil {
			return nil // not something the app has made, so there is nothing to open
		}
		out = append(out, core.Header{ID: id, H: h})
		return nil
	}
	for _, row := range rows {
		if err := add(row.ID, s.eventPath(row.ID)); err != nil {
			return nil, err
		}
		for _, b := range row.Blobs {
			if err := add(b, s.blobPath(b)); err != nil {
				return nil, err
			}
		}
	}
	return out, nil
}
