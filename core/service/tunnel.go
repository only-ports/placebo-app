package main

import (
	"context"
	"errors"
	"log"
	"net/netip"
	"runtime/debug"
	"slices"
	"sync"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/tun"

	"github.com/only-ports/placebo-app/core"
)

// system is the computer: what differs between Linux, macOS and Windows, and everything that changes something in it.
type system interface {
	// mayTunnel tells whether this program has the rights for a tunnel.
	mayTunnel() bool
	// routes lists the default routes.
	routes() ([]route, error)
	// servers returns the DNS servers that the network of p has, also while the system asks us.
	servers(p place) []netip.Addr
	// open makes the interface.
	open() (device tun.Device, index int, err error)
	// setUp gives it addresses and routes. The system forgets both when the interface is closed.
	setUp(p place) error
	// keep leads DNS to us and does everything else that outlives the interface. It is called again every second and
	// does nothing when all is well: other programs write there too. After a move it looks at everything.
	keep(p place, hasMoved bool) error
	// putBack undoes what keep has done, also in a life before this one.
	putBack() error
}

// wanted is how the interface has to look like.
var wanted = func() (w struct {
	mtu       int
	dns       netip.Addr
	addresses []netip.Prefix
}) {
	n := core.Interface()
	w.mtu, w.dns = n["mtu"].(int), netip.MustParseAddr(n["dns"].(string))
	w.addresses = prefixes(n["addresses"].([]string)...)
	return w
}()

// pace is how often the network is looked at, tests make it short. Every system has a way to tell about changes, but
// three of them are not worth half a second.
var pace = time.Second

const (
	asleep   = 10 * time.Second // between two looks: the computer has slept
	dnsEvery = 30               // looks, for the DNS servers of the network
)

// tunnel turns everything on and off.
type tunnel struct {
	remote *core.Remote
	system system
	may    bool

	mu   sync.Mutex // one thing at a time
	isOn bool
	quit context.CancelFunc
	done chan struct{} // nobody watches any more
}

func newTunnel(remote *core.Remote, s system, may bool) *tunnel {
	return &tunnel{remote: remote, system: s, may: may}
}

// start returns when the traffic of the computer goes into the tunnel.
func (t *tunnel) start() error {
	t.mu.Lock()
	defer t.mu.Unlock()
	if !t.may {
		return problem("no-rights")
	}
	if t.isOn {
		return nil
	}
	if err := t.open(); err != nil {
		log.Println("the tunnel does not open:", err)
		_ = t.close()
		return problem("tunnel-failed", "detail", err.Error())
	}
	log.Println("the tunnel is on")
	return nil
}

func (t *tunnel) open() error {
	t.isOn = true
	if err := t.system.putBack(); err != nil {
		return err
	}
	now, err := see(t.system, 0)
	if err != nil {
		return err
	}
	now.DNS = t.system.servers(now)
	core.SetOutside(outside(now))
	t.remote.Network(now.isOnline())
	device, index, err := t.system.open()
	if err != nil {
		return err
	}
	broken := t.remote.Start(newPackets(device))
	if err := t.system.setUp(now); err != nil {
		return err
	}
	if err := t.system.keep(now, true); err != nil {
		return err
	}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	t.quit, t.done = cancel, done
	go func() {
		defer close(done)
		t.watch(ctx, broken, index, now)
	}()
	return nil
}

// stop returns when everything is as before.
func (t *tunnel) stop() error {
	t.mu.Lock()
	defer t.mu.Unlock()
	if !t.isOn {
		return nil
	}
	err := t.close()
	log.Println("the tunnel is off")
	if err != nil {
		log.Println("putting back:", err)
		return problem("tunnel-failed", "detail", err.Error())
	}
	return nil
}

func (t *tunnel) close() error {
	if t.quit != nil {
		t.quit()
		<-t.done
		t.quit = nil
	}
	err := t.system.putBack()
	t.remote.Stop()
	core.SetOutside(nil)
	t.isOn = false
	debug.FreeOSMemory() // a service without work has to be small
	return err
}

// watch follows the computer from network to network.
func (t *tunnel) watch(ctx context.Context, broken <-chan struct{}, index int, now place) {
	tick := time.NewTicker(pace)
	defer tick.Stop()
	last, since, failed := time.Now(), 0, ""
	for {
		select {
		case <-ctx.Done():
			return
		case <-broken:
			log.Println("the interface is gone")
			go func() { _ = t.stop() }()
			return
		case <-tick.C:
		}
		at := time.Now()
		hasSlept := at.Round(0).Sub(last.Round(0)) > asleep // the other clock of Go may stand still meanwhile
		last = at
		next, err := see(t.system, index)
		if err != nil {
			continue
		}
		hasMoved := hasSlept || !next.isSame(now)
		isOther := hasMoved || next.Four != now.Four || next.Six != now.Six
		if since++; isOther {
			since = 0
		}
		next.DNS = now.DNS
		if since%dnsEvery == 0 || since == 3 || since == 10 { // right after a move they may still be the old ones
			next.DNS = t.system.servers(next)
		}
		if isOther || !slices.Equal(next.DNS, now.DNS) {
			core.SetOutside(outside(next))
		}
		now = next
		text := ""
		if err := t.system.keep(now, isOther); err != nil {
			text = err.Error()
		}
		if text != failed && text != "" {
			log.Println("keeping the system as it has to be:", text)
		}
		failed = text
		if hasMoved {
			log.Println("another network, online:", now.isOnline())
			t.remote.Network(now.isOnline())
		}
	}
}

// front is the place that a device wants before a packet for headers of its own.
const front = 16

// packets gives the core one packet at a time out of a device that reads several at once.
type packets struct {
	tun.Device
	in          [][]byte
	sizes       []int
	next, count int
	out         [1][]byte
}

func newPackets(d tun.Device) *packets {
	p := &packets{Device: d, sizes: make([]int, d.BatchSize())}
	for range d.BatchSize() {
		p.in = append(p.in, make([]byte, front+wanted.mtu))
	}
	p.out[0] = make([]byte, front+wanted.mtu)
	go func() { // nobody needs them, but the device waits
		for range d.Events() {
		}
	}()
	return p
}

func (p *packets) Read(b []byte) (int, error) {
	for p.next == p.count {
		n, err := p.Device.Read(p.in, p.sizes, front)
		if err != nil && !errors.Is(err, tun.ErrTooManySegments) {
			return 0, err
		}
		p.next, p.count = 0, n
	}
	i := p.next
	p.next++
	return copy(b, p.in[i][front:front+p.sizes[i]]), nil
}

// Write loses a packet that the system does not take, the same as a network would: its queue may be full. A device that
// is broken shows that to Read.
func (p *packets) Write(b []byte) (int, error) {
	one := p.out
	one[0] = one[0][:front+copy(one[0][front:], b)]
	_, _ = p.Device.Write(one[:], front)
	return len(b), nil
}
