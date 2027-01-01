package core

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"sync/atomic"
	"syscall"
	"testing"
	"time"
)

// On a computer a socket that nobody has tied to the real interface goes around in a circle. So every protocol has to
// bring all of its sockets to Lead, and to live without the one that Lead refuses.
func TestOutside(t *testing.T) {
	if isRace {
		t.Skip("not under the race detector")
	}
	defer SetOutside(nil)
	for name, server := range map[string]func(testing.TB) string{
		"placebo": placeboServer, "vless": func(t testing.TB) string { return vlessServer(t, false) },
		"xhttp": func(t testing.TB) string { return vlessServer(t, true) }, "amneziawg": amneziaServer,
	} {
		t.Run(name, func(t *testing.T) {
			text := server(t)
			var sockets atomic.Int32
			var isClosed atomic.Bool
			SetOutside(&Outside{Has4: true, Lead: func(network, address string, c syscall.RawConn) error {
				sockets.Add(1)
				if isClosed.Load() {
					return errors.New("no way out")
				}
				return c.Control(func(fd uintptr) {
					if fd == 0 {
						t.Error(network, address, "has no socket")
					}
				})
			}})
			ctx, cancel := context.WithTimeout(t.Context(), 10*time.Second)
			defer cancel()
			if _, err := Check(ctx, text); err != nil || sockets.Load() == 0 {
				t.Errorf("%v, %d sockets", err, sockets.Load())
			}
			isClosed.Store(true)
			ctx, cancel = context.WithTimeout(t.Context(), 2*time.Second)
			defer cancel()
			if _, err := Check(ctx, text); err == nil {
				t.Error("there is a socket that nobody has led")
			}
		})
	}
}

// A DNS server on this computer may ask us, and then it tells our own addresses instead of real ones.
func TestOutsideNames(t *testing.T) {
	defer SetOutside(nil)
	var asked atomic.Int32
	SetOutside(&Outside{Has4: true, DNS: []netip.Addr{netip.MustParseAddr("203.0.113.1")}, Lead: func(_, address string, _ syscall.RawConn) error {
		if address == "203.0.113.1:53" {
			asked.Add(1)
		}
		return errors.New("no way out")
	}})
	if _, err := findOutside(t.Context(), "server.example.com"); err == nil || asked.Load() == 0 {
		t.Error(err, asked.Load())
	}
	if ip, err := findOutside(t.Context(), "203.0.113.5"); err != nil || ip.String() != "203.0.113.5" {
		t.Error(ip, err)
	}
	SetOutside(&Outside{Lead: func(string, string, syscall.RawConn) error { return nil }})
	if _, err := dialOutside(t.Context(), "tcp", "server.example.com:443"); !errors.Is(err, errOutside) {
		t.Error("without a network:", err)
	}
	// The server of a test answers with an address that the tunnel gives to sites.
	u := must[net.PacketConn](t)(net.ListenPacket("udp", "127.0.0.1:0"))
	defer u.Close()
	tn := newTunnel(nil)
	go func() {
		b := make([]byte, 2000)
		for {
			n, from, err := u.ReadFrom(b)
			if err != nil {
				return
			}
			_, _ = u.WriteTo(tn.answer(t.Context(), b[:n]), from)
		}
	}()
	for _, isOutside := range []bool{false, true} {
		l := newLookup("ip4", []netip.Addr{netip.MustParseAddr("127.0.0.1")}, func(ctx context.Context, network string, _ netip.AddrPort) (net.Conn, error) {
			return new(net.Dialer).DialContext(ctx, network, u.LocalAddr().String())
		})
		l.isOutside = isOutside
		if ip, err := l.find(t.Context(), "server.example.com"); (err != nil) != isOutside {
			t.Error(isOutside, ip, err)
		}
	}
}
