package testpartner

import (
	"bytes"
	"encoding/binary"
)

// hasPlace reports whether a JPEG photo says where it was taken: it looks for
// a GPS block with content in the photo's EXIF data.
func hasPlace(jpg []byte) bool {
	i := bytes.Index(jpg[:min(len(jpg), 1<<18)], []byte("Exif\x00\x00"))
	if i < 0 {
		return false
	}
	t := jpg[i+6:]
	if len(t) < 8 {
		return false
	}
	var o binary.ByteOrder = binary.LittleEndian
	if t[0] == 'M' {
		o = binary.BigEndian
	}
	// find returns the value of a tag in the directory at off.
	find := func(off uint32, tag uint16) (uint32, bool) {
		if uint64(off)+2 > uint64(len(t)) {
			return 0, false
		}
		n := int(o.Uint16(t[off:]))
		for k := range n {
			e := int(off) + 2 + 12*k
			if e+12 > len(t) {
				break
			}
			if o.Uint16(t[e:]) == tag {
				return o.Uint32(t[e+8:]), true
			}
		}
		return 0, false
	}
	gps, ok := find(o.Uint32(t[4:]), 0x8825)
	if !ok {
		return false
	}
	lat, ok := find(gps, 2) // latitude: three fractions
	if !ok || uint64(lat)+24 > uint64(len(t)) {
		return false
	}
	return len(bytes.Trim(t[lat:lat+24], "\x00")) > 3 // redacted places are zeros
}
