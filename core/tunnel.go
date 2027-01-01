package core

import (
	"cmp"
	"context"
	"errors"
	"io"
	"maps"
	"net"
	"net/netip"
	"slices"
	"strconv"
	"sync"
	"sync/atomic"
	"time"

	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
	"gvisor.dev/gvisor/pkg/waiter"

	"github.com/only-ports/placebo"
)

const (
	nic = 1
	// Packets of this size never leave the device, they only go between applications and the app. Large ones cost less.
	tunnelMTU = 9000

	maxFlows    = 128 // over UDP
	flowIdle    = 2 * time.Minute
	openTimeout = 15 * time.Second
	refused     = 5 * time.Second // applications repeat packets, a refusal must not cost a flow each time
	unlucky     = 300 * time.Millisecond
	httpsPort   = 443
	recentSites = 40
)

var (
	errStale   = errors.New("an address of a site that is not known any more")
	errForeign = errors.New("the application is kept out of the tunnel")
)

// tunnel ends the TCP and UDP of a whole device and sends them through a server or past it.
type tunnel struct {
	names *nameTable
	// server returns the way to use now. It waits while there is none.
	server func(ctx context.Context) (way, error)
	near   func(ctx context.Context, network, address string) (net.Conn, error) // past the tunnel

	in, out         atomic.Int64 // bytes through servers
	lastIn, lastOut atomic.Int64 // unix nanoseconds

	guard atomic.Pointer[func(Conversation) bool]

	mu     sync.Mutex
	chosen siteSet
	isOnly bool // the chosen sites go through servers and the others do not
	recent []Site
	place  context.Context // ends when the device moves to another network
	leave  context.CancelFunc
	flows  map[*flow]bool
}

// Site is a line of the list "what went where".
type Site struct {
	Name   string `json:"name"`
	Direct bool   `json:"direct"`
}

// Interface tells how the system has to set up the tunnel of the device.
func Interface() map[string]any {
	return map[string]any{"mtu": tunnelMTU, "dns": dnsServer.String(), "addresses": []string{ownFour.String(), ownSix.String()}}
}

func newTunnel(server func(context.Context) (way, error)) *tunnel {
	t := &tunnel{names: newNameTable(), server: server, near: dialOutside, flows: map[*flow]bool{}}
	t.place, t.leave = context.WithCancel(context.Background())
	return t
}

func (t *tunnel) choose(set siteSet, isOnly bool) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.chosen, t.isOnly = set, isOnly
}

// Conversation is a connection of an application, or what stands for one over UDP.
type Conversation struct {
	Protocol int // number of IP: 6 is TCP, 17 is UDP
	From, To netip.AddrPort
}

// mayEnter asks the guard, which may take a moment.
func (t *tunnel) mayEnter(protocol tcpip.TransportProtocolNumber, id stack.TransportEndpointID) bool {
	guard := t.guard.Load()
	if guard == nil || *guard == nil {
		return true
	}
	from, _ := netip.AddrFromSlice(id.RemoteAddress.AsSlice())
	return (*guard)(Conversation{int(protocol), netip.AddrPortFrom(from.Unmap(), id.RemotePort), endpoint(id)})
}

// moved cuts everything that goes past the tunnel from the old network. An application behind the tunnel does not see
// the change and would go on talking into the void.
func (t *tunnel) moved() {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.leave()
	t.place, t.leave = context.WithCancel(context.Background())
}

// serve works until dev is closed.
func (t *tunnel) serve(ctx context.Context, dev io.ReadWriteCloser) error {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	s := stack.New(stack.Options{NetworkProtocols: []stack.NetworkProtocolFactory{ipv4.NewProtocol, ipv6.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol}})
	defer s.Close()
	sack := tcpip.TCPSACKEnabled(true)
	link := channel.New(1024, tunnelMTU, "")
	defer link.Close()
	for _, err := range []tcpip.Error{s.SetTransportProtocolOption(tcp.ProtocolNumber, &sack), s.CreateNIC(nic, link),
		s.SetPromiscuousMode(nic, true), s.SetSpoofing(nic, true)} { // it answers for every address
		if err != nil {
			return errors.New(err.String())
		}
	}
	s.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: nic}, {Destination: header.IPv6EmptySubnet, NIC: nic}})
	s.SetTransportProtocolHandler(tcp.ProtocolNumber, tcp.NewForwarder(s, usualWindow, 1024, func(r *tcp.ForwarderRequest) { t.tcp(ctx, r) }).HandlePacket)
	s.SetTransportProtocolHandler(udp.ProtocolNumber, udp.NewForwarder(s, func(r *udp.ForwarderRequest) bool { return t.udp(ctx, r) }).HandlePacket)

	go func() {
		for {
			p := link.ReadContext(ctx)
			if p == nil {
				return
			}
			_, err := dev.Write(p.ToView().AsSlice())
			p.DecRef()
			if err != nil && ctx.Err() == nil {
				dev.Close()
				return
			}
		}
	}()
	buf := make([]byte, tunnelMTU+64)
	for {
		n, err := dev.Read(buf)
		if err != nil {
			return err
		}
		inject(link, buf[:n])
	}
}

func (t *tunnel) note(s Site) {
	t.recent = slices.DeleteFunc(t.recent, func(old Site) bool { return old.Name == s.Name })
	t.recent = append([]Site{s}, t.recent[:min(len(t.recent), recentSites-1)]...)
}

func (t *tunnel) sites() []Site {
	t.mu.Lock()
	defer t.mu.Unlock()
	return append([]Site{}, t.recent...)
}

// where finds out what an application has asked for and whether it goes past the server.
func (t *tunnel) where(to netip.AddrPort) (address string, isDirect bool, err error) {
	host := to.Addr().String()
	isDirect = to.Addr().IsPrivate() || to.Addr().IsLinkLocalUnicast()
	if fakeNet.Contains(to.Addr()) {
		var ok bool
		if host, ok = t.names.name(to.Addr()); !ok {
			return "", false, errStale
		}
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	isDirect = isDirect || t.chosen.has(host) != t.isOnly
	t.note(Site{host, isDirect})
	return net.JoinHostPort(host, strconv.Itoa(int(to.Port()))), isDirect, nil
}

// accept completes the handshake with an application. The second result cuts the connection, so that the application
// sees an error.
func accept(ctx context.Context, r *tcp.ForwarderRequest) (net.Conn, func()) {
	var q waiter.Queue
	ep, err := r.CreateEndpoint(&q)
	r.Complete(err != nil)
	if err != nil {
		return nil, nil
	}
	ep.SocketOptions().SetKeepAlive(true)
	return closing{gonet.NewTCPConn(&q, ep), context.AfterFunc(ctx, ep.Abort)}, ep.Abort
}

type closing struct {
	*gonet.TCPConn
	stop func() bool
}

func (c closing) Close() error {
	c.stop()
	return c.TCPConn.Close()
}

// counted notes what an application says to a server and hears from it.
type counted struct {
	net.Conn
	t *tunnel
	f *flow // of UDP
}

func (c counted) Read(b []byte) (int, error) {
	n, err := c.Conn.Read(b)
	if n > 0 {
		now := time.Now().UnixNano()
		c.t.out.Add(int64(n))
		c.t.lastOut.Store(now)
		c.f.touch(now)
	}
	return n, err
}

func (c counted) Write(b []byte) (int, error) {
	n, err := c.Conn.Write(b)
	if n > 0 {
		now := time.Now().UnixNano()
		c.t.in.Add(int64(n))
		c.t.lastIn.Store(now)
		c.f.touch(now)
	}
	return n, err
}

func (c counted) CloseWrite() error { return c.Conn.(interface{ CloseWrite() error }).CloseWrite() }

func endpoint(id stack.TransportEndpointID) netip.AddrPort {
	ip, _ := netip.AddrFromSlice(id.LocalAddress.AsSlice())
	return netip.AddrPortFrom(ip.Unmap(), id.LocalPort)
}

func (t *tunnel) tcp(ctx context.Context, r *tcp.ForwarderRequest) {
	to := endpoint(r.ID())
	if to.Addr() == listServer { // only the app itself asks for lists
		r.Complete(true)
		return
	}
	if to.Addr() == dnsServer {
		if to.Port() != 53 { // DNS inside of TLS would hide the names
			r.Complete(true)
		} else if c, _ := accept(ctx, r); c != nil {
			t.serveDNS(ctx, c)
		}
		return
	}
	if !t.mayEnter(tcp.ProtocolNumber, r.ID()) {
		r.Complete(true)
		return
	}
	address, isDirect, err := t.where(to)
	if err != nil {
		r.Complete(true)
		return
	}
	if isDirect {
		t.pass(ctx, r, func(ctx context.Context) (net.Conn, error) { return t.past(ctx, "tcp", address) }, false)
		return
	}
	if to.Port() == httpsPort { // the handshake of the application leaves together with the request
		w, err := t.wait(ctx)
		if s, ok := w.(splicer); ok && err == nil {
			c, abort := accept(ctx, r)
			if c == nil {
				return
			}
			defer c.Close()
			if s.Splice(ctx, counted{c, t, nil}, "tcp", address) != nil {
				abort()
			}
			return
		}
	}
	t.pass(ctx, r, func(ctx context.Context) (net.Conn, error) { return t.far(ctx, "tcp", address) }, true)
}

// pass connects an application with what it has asked for.
func (t *tunnel) pass(ctx context.Context, r *tcp.ForwarderRequest, open func(context.Context) (net.Conn, error), isCounted bool) {
	remote, err := func() (net.Conn, error) {
		ctx, cancel := context.WithTimeout(ctx, openTimeout)
		defer cancel()
		return open(ctx)
	}()
	if err != nil {
		r.Complete(true)
		return
	}
	defer remote.Close()
	c, abort := accept(ctx, r)
	if c == nil {
		return
	}
	defer c.Close()
	if isCounted {
		c = counted{c, t, nil}
	}
	defer context.AfterFunc(ctx, func() { remote.Close() })()
	go func() {
		if _, err := io.Copy(remote, c); err != nil {
			remote.Close()
			return
		}
		_ = remote.(interface{ CloseWrite() error }).CloseWrite()
	}()
	if _, err := io.Copy(c, remote); err != nil {
		abort()
	}
}

// wait returns the server to use.
func (t *tunnel) wait(ctx context.Context) (way, error) {
	ctx, cancel := context.WithTimeout(ctx, openTimeout)
	defer cancel()
	return t.server(ctx)
}

func (t *tunnel) far(ctx context.Context, network, address string) (net.Conn, error) {
	w, err := t.wait(ctx)
	if err != nil {
		return nil, err
	}
	return w.DialContext(ctx, network, address)
}

// past connects past the servers until the device moves to another network.
func (t *tunnel) past(ctx context.Context, network, address string) (net.Conn, error) {
	t.mu.Lock()
	place := t.place
	t.mu.Unlock()
	c, err := t.near(ctx, network, address)
	if err != nil {
		return nil, err
	}
	return local{c, context.AfterFunc(place, func() { c.Close() })}, nil
}

type local struct {
	net.Conn
	stop func() bool
}

func (c local) Close() error {
	c.stop()
	return c.Conn.Close()
}

func (c local) CloseWrite() error { return c.Conn.(*net.TCPConn).CloseWrite() }

// flow is one conversation over UDP.
type flow struct {
	last atomic.Int64 // unix nanoseconds of the last datagram
	end  context.CancelFunc
}

func (f *flow) touch(now int64) {
	if f != nil {
		f.last.Store(now)
	}
}

// admit adds a flow. When there are too many, it takes the place of the one that has been silent longest: an
// application with many peers must not take a call away.
func (t *tunnel) admit(f *flow) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if len(t.flows) >= maxFlows {
		quiet := slices.MinFunc(slices.Collect(maps.Keys(t.flows)), func(a, b *flow) int { return cmp.Compare(a.last.Load(), b.last.Load()) })
		quiet.end()
		delete(t.flows, quiet)
	}
	t.flows[f] = true
}

func (t *tunnel) forget(f *flow) {
	t.mu.Lock()
	defer t.mu.Unlock()
	delete(t.flows, f)
}

// udp returns false for "port unreachable". QUIC is refused this way, so that browsers take TCP at once: a
// server carries that with one round trip less, and by most protocols QUIC inside of TCP would only be slower.
func (t *tunnel) udp(ctx context.Context, r *udp.ForwarderRequest) bool {
	to := endpoint(r.ID())
	if to.Port() != 53 && (to.Port() == httpsPort || to.Addr() == dnsServer || !to.Addr().IsGlobalUnicast()) {
		return false
	}
	var q waiter.Queue
	ep, err := r.CreateEndpoint(&q)
	if err != nil {
		return true
	}
	c := gonet.NewUDPConn(&q, ep)
	if to.Port() == 53 {
		go t.datagramDNS(ctx, c)
	} else {
		go t.relay(ctx, c, to, r.ID())
	}
	return true
}

func (t *tunnel) datagramDNS(ctx context.Context, c net.Conn) {
	defer c.Close()
	defer context.AfterFunc(ctx, func() { c.Close() })()
	for {
		q := make([]byte, 4<<10)
		_ = c.SetReadDeadline(time.Now().Add(2 * dnsTimeout))
		n, err := c.Read(q)
		if err != nil {
			return
		}
		go func() {
			if a := t.answer(ctx, q[:n]); a != nil {
				_, _ = c.Write(a)
			}
		}()
	}
}

// relay serves one flow. While it lasts, the packets of the application come here and do not start another one.
func (t *tunnel) relay(ctx context.Context, c net.Conn, to netip.AddrPort, id stack.TransportEndpointID) {
	defer c.Close()
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	f := &flow{end: cancel}
	f.touch(time.Now().UnixNano())
	t.admit(f)
	defer t.forget(f)

	var address string
	var isDirect bool
	err := errForeign
	if t.mayEnter(udp.ProtocolNumber, id) {
		address, isDirect, err = t.where(to)
	}
	pause := refused
	switch {
	case err != nil:
	case isDirect:
		err = t.datagrams(ctx, plain{c, f}, f, func(ctx context.Context) (net.Conn, error) { return t.past(ctx, "udp", address) })
	default:
		var w way
		if w, err = t.wait(ctx); err != nil {
			break
		}
		if s, ok := w.(splicer); ok {
			err = s.Splice(ctx, counted{c, t, f}, "udp", address)
			if !isAboutAddress(err) {
				pause = unlucky // the network may be back in a moment
			}
			break
		}
		err = t.datagrams(ctx, counted{c, t, f}, f, func(ctx context.Context) (net.Conn, error) { return w.DialContext(ctx, "udp", address) })
	}
	if err != nil {
		select {
		case <-ctx.Done():
		case <-time.After(pause):
		}
	}
}

// plain is counted for what goes past the servers.
type plain struct {
	net.Conn
	f *flow
}

func (c plain) Read(b []byte) (int, error) {
	n, err := c.Conn.Read(b)
	c.f.touch(time.Now().UnixNano())
	return n, err
}

func (c plain) Write(b []byte) (int, error) {
	c.f.touch(time.Now().UnixNano())
	return c.Conn.Write(b)
}

// isAboutAddress tells that an error is about what the application has asked for and not about the server.
func isAboutAddress(err error) bool {
	switch placebo.ReasonOf(err) {
	case placebo.ReasonForbidden, placebo.ReasonUnreachable, placebo.ReasonRefused, placebo.ReasonNoName, placebo.ReasonTimeout:
		return true
	}
	return false
}

func (t *tunnel) datagrams(ctx context.Context, c net.Conn, f *flow, open func(context.Context) (net.Conn, error)) error {
	opening, cancel := context.WithTimeout(ctx, openTimeout)
	remote, err := open(opening)
	cancel()
	if err != nil {
		return err
	}
	ctx, end := context.WithCancel(ctx)
	defer end()
	defer remote.Close()
	defer context.AfterFunc(ctx, func() { remote.Close(); c.Close() })()
	go func() { // whole datagrams only, so without io.Copy
		defer end()
		buf := make([]byte, 64<<10)
		for {
			n, err := c.Read(buf)
			if err != nil {
				return
			}
			if _, err := remote.Write(buf[:n]); err != nil {
				return
			}
		}
	}()
	go func() {
		for tick := time.NewTicker(flowIdle / 4); ; {
			select {
			case <-ctx.Done():
				tick.Stop()
				return
			case <-tick.C:
				if time.Since(time.Unix(0, f.last.Load())) > flowIdle {
					end()
				}
			}
		}
	}()
	buf := make([]byte, 64<<10)
	for {
		n, err := remote.Read(buf)
		if err != nil {
			return nil
		}
		if _, err := c.Write(buf[:n]); err != nil {
			return nil
		}
	}
}
