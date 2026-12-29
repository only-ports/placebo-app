package core

import (
	"encoding/binary"
	"net/netip"
	"sync"
)

// Applications ask DNS for a name and then connect to a bare address. To know the name again, every site gets an
// address of its own from a range reserved for tests, and the connection to it is opened by name.
var (
	fakeNet   = netip.MustParsePrefix("198.18.0.0/15")
	ownFour   = netip.MustParsePrefix("198.18.0.1/30")
	ownSix    = netip.MustParsePrefix("fd19::1/126")
	dnsServer = netip.MustParseAddr("198.18.0.2")
)

const (
	fakeFirst = 256 // the first addresses belong to the tunnel itself
	fakeCount = 1<<17 - 1
)

type nameTable struct {
	mu     sync.Mutex
	byName map[string]uint32
	names  map[uint32]string
	next   uint32
}

func newNameTable() *nameTable {
	return &nameTable{byName: map[string]uint32{}, names: map[uint32]string{}, next: fakeFirst}
}

func (t *nameTable) addr(name string) netip.Addr {
	t.mu.Lock()
	defer t.mu.Unlock()
	i, ok := t.byName[name]
	if !ok {
		i = t.next
		if t.next++; t.next >= fakeCount {
			t.next = fakeFirst
		}
		if old, used := t.names[i]; used {
			delete(t.byName, old)
		}
		t.names[i], t.byName[name] = name, i
	}
	base := fakeNet.Addr().As4()
	return netip.AddrFrom4([4]byte(binary.BigEndian.AppendUint32(nil, binary.BigEndian.Uint32(base[:])+i)))
}

func (t *nameTable) name(ip netip.Addr) (string, bool) {
	base, b := fakeNet.Addr().As4(), ip.As4()
	t.mu.Lock()
	defer t.mu.Unlock()
	name, ok := t.names[binary.BigEndian.Uint32(b[:])-binary.BigEndian.Uint32(base[:])]
	return name, ok
}
