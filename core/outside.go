package core

import (
	"cmp"
	"context"
	"errors"
	"net"
	"net/netip"
	"slices"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	xnet "github.com/xtls/xray-core/common/net"
	xinternet "github.com/xtls/xray-core/transport/internet"
)

// Outside is the network past the tunnel. Android keeps the app out of its own tunnel, so nobody sets it there. On a
// computer the routes of the system lead every socket into the tunnel, and our own ones would go around in a circle:
// each of them has to be tied to the real interface, and names have to be asked of the DNS servers of that network,
// because the system asks us.
type Outside struct {
	// Lead ties a new socket to the real interface. When it returns an error, the socket is not used.
	Lead func(network, address string, c syscall.RawConn) error
	// DNS has the servers of the network, the first ones are asked first.
	DNS []netip.Addr
	// Has4 and Has6 tell which addresses the network can reach.
	Has4, Has6 bool
}

var errOutside = errors.New("there is no network")

type exit struct {
	Outside
	names []*lookup
}

var (
	outside  atomic.Pointer[exit]
	xrayOnce sync.Once
)

// SetOutside changes the way of all new connections, nil leaves it to the system. The first call has to come before
// the first connection, because Xray has one dialer for the whole program and looks at it without a lock.
func SetOutside(o *Outside) {
	xrayOnce.Do(func() { xinternet.UseAlternativeSystemDialer(xrayDialer{new(xinternet.DefaultSystemDialer)}) })
	if o == nil {
		outside.Store(nil)
		return
	}
	x := &exit{Outside: *o}
	for _, kind := range []struct {
		name string
		has  bool
	}{{"ip4", o.Has4}, {"ip6", o.Has6}} {
		if kind.has {
			l := newLookup(kind.name, o.DNS, func(ctx context.Context, network string, to netip.AddrPort) (net.Conn, error) {
				return x.dialer().DialContext(ctx, network, to.String())
			})
			l.isOutside = true
			x.names = append(x.names, l)
		}
	}
	outside.Store(x)
}

func (x *exit) dialer() *net.Dialer { return &net.Dialer{Control: x.Lead} }

// find prefers IPv4, like everything here.
func (x *exit) find(ctx context.Context, host string) (ip netip.Addr, err error) {
	if ip, err = netip.ParseAddr(host); err == nil {
		return ip, nil
	}
	err = errOutside
	for _, l := range x.names {
		if ip, err = l.find(ctx, host); err == nil {
			return ip, nil
		}
	}
	return ip, err
}

func (x *exit) dial(ctx context.Context, d *net.Dialer, network, address string) (net.Conn, error) {
	host, port, err := net.SplitHostPort(address)
	if err != nil {
		return nil, err
	}
	ip, err := x.find(ctx, host)
	if err != nil {
		return nil, err
	}
	return d.DialContext(ctx, network, net.JoinHostPort(ip.String(), port))
}

// dialOutside connects past the tunnel.
func dialOutside(ctx context.Context, network, address string) (net.Conn, error) {
	x := outside.Load()
	if x == nil {
		return new(net.Dialer).DialContext(ctx, network, address)
	}
	return x.dial(ctx, x.dialer(), network, address)
}

// findOutside returns the address of a server.
func findOutside(ctx context.Context, host string) (netip.Addr, error) {
	if x := outside.Load(); x != nil {
		return x.find(ctx, host)
	}
	ips, err := net.DefaultResolver.LookupNetIP(ctx, "ip", host)
	if err != nil {
		return netip.Addr{}, err
	}
	return slices.MinFunc(ips, func(a, b netip.Addr) int { return cmp.Compare(b2i(a.Unmap().Is6()), b2i(b.Unmap().Is6())) }).Unmap(), nil
}

// xrayDialer opens all sockets of Xray. Its own hook for sockets is not enough: it only writes down that the hook has
// failed and goes on, and it asks the system for names.
type xrayDialer struct{ usual xinternet.SystemDialer }

func (d xrayDialer) DestIpAddress() net.IP { return d.usual.DestIpAddress() }

func (d xrayDialer) Dial(ctx context.Context, from xnet.Address, to xnet.Destination, options *xinternet.SocketConfig) (net.Conn, error) {
	x := outside.Load()
	if x == nil {
		return d.usual.Dial(ctx, from, to, options)
	}
	if to.Network != xnet.Network_UDP {
		out := x.dialer()
		// The same numbers that Xray takes from Chrome.
		out.Timeout, out.KeepAliveConfig = 16*time.Second, net.KeepAliveConfig{Enable: true, Idle: 45 * time.Second, Interval: 45 * time.Second, Count: -1}
		return x.dial(ctx, out, "tcp", to.NetAddr())
	}
	host := to.Address.String()
	if to.Address.Family().IsIP() {
		host = to.Address.IP().String() // without the brackets
	}
	ip, err := x.find(ctx, host)
	if err != nil {
		return nil, err
	}
	network := "udp4"
	if ip.Is6() {
		network = "udp6"
	}
	c, err := (&net.ListenConfig{Control: x.Lead}).ListenPacket(ctx, network, ":0")
	if err != nil {
		return nil, err
	}
	return &xinternet.PacketConnWrapper{PacketConn: c, Dest: net.UDPAddrFromAddrPort(netip.AddrPortFrom(ip, uint16(to.Port)))}, nil
}

// newBind returns the sockets of AmneziaWG.
func newBind() conn.Bind {
	if outside.Load() == nil {
		return conn.NewDefaultBind()
	}
	return &ledBind{Bind: conn.NewDefaultBind()}
}

// ledBind ties the sockets every time they are opened, that is also after every move.
type ledBind struct {
	conn.Bind
	goes4, goes6 atomic.Bool
}

func (b *ledBind) Open(port uint16) ([]conn.ReceiveFunc, uint16, error) {
	receive, port, err := b.Bind.Open(port)
	if err != nil {
		return nil, 0, err
	}
	x, sockets := outside.Load(), b.Bind.(conn.PeekLookAtSocketFd)
	b.goes4.Store(x == nil)
	b.goes6.Store(x == nil)
	if x == nil {
		return receive, port, nil
	}
	if fd, err := sockets.PeekLookAtSocketFd4(); err == nil {
		b.goes4.Store(x.Lead("udp4", "0.0.0.0:0", socket(fd)) == nil)
	}
	if fd, err := sockets.PeekLookAtSocketFd6(); err == nil {
		b.goes6.Store(x.Lead("udp6", "[::]:0", socket(fd)) == nil)
	}
	return receive, port, nil
}

func (b *ledBind) Send(packets [][]byte, to conn.Endpoint) error {
	if is4 := to.DstIP().Unmap().Is4(); is4 && !b.goes4.Load() || !is4 && !b.goes6.Load() {
		return errOutside
	}
	return b.Bind.Send(packets, to)
}

// socket is a descriptor for Lead.
type socket uintptr

func (s socket) Control(f func(uintptr)) error  { f(uintptr(s)); return nil }
func (s socket) Read(func(uintptr) bool) error  { return errors.ErrUnsupported }
func (s socket) Write(func(uintptr) bool) error { return errors.ErrUnsupported }
