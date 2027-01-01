package core

import (
	"context"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"os"
	"os/exec"
	"runtime/pprof"
	"slices"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"

	"golang.org/x/net/dns/dnsmessage"
	"golang.org/x/sys/unix"
)

// What a real interface costs the processor. It needs root in a container and two processes, so that the server is not
// counted: PLACEBO_DEVICE=1 with TestServeDevice first, then with TestDevice. KIND is vless or amneziawg for another
// protocol.
func TestDevice(t *testing.T) {
	if os.Getenv("PLACEBO_DEVICE") == "" {
		t.Skip("needs root and a tun device")
	}
	fd := must[int](t)(unix.Open("/dev/net/tun", unix.O_RDWR|unix.O_NONBLOCK, 0))
	r := must[*unix.Ifreq](t)(unix.NewIfreq("app0"))
	r.SetUint16(unix.IFF_TUN | unix.IFF_NO_PI)
	if err := unix.IoctlIfreq(fd, unix.TUNSETIFF, r); err != nil {
		t.Fatal(err)
	}
	for _, c := range []string{"addr add 198.18.0.1/30 dev app0", "link set app0 mtu " + strconv.Itoa(tunnelMTU) + " up", "route add 198.18.0.0/15 dev app0"} {
		if out, err := exec.Command("ip", strings.Fields(c)...).CombinedOutput(); err != nil {
			t.Fatal(string(out))
		}
	}
	e := quick(t, Settings{Servers: []Server{{"a", string(must[[]byte](t)(os.ReadFile("/tmp/link")))}}, Chosen: "a"})
	ctx, cancel := context.WithCancel(t.Context())
	done := make(chan error)
	go func() { done <- e.Serve(ctx, os.NewFile(uintptr(fd), "app0")) }()
	e.waitFor(t, "connected", on("a"))

	open := func(port string) net.Conn {
		q := dnsmessage.Message{Header: dnsmessage.Header{ID: 1}, Questions: []dnsmessage.Question{{Name: dnsmessage.MustNewName("a.example."), Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET}}}
		u := must[net.Conn](t)(net.Dial("udp", "198.18.0.2:53"))
		must[int](t)(u.Write(must[[]byte](t)(q.Pack())))
		b := make([]byte, 500)
		n := must[int](t)(u.Read(b))
		_ = q.Unpack(b[:n])
		ip := netip.AddrFrom4(q.Answers[0].Body.(*dnsmessage.AResource).A)
		return must[net.Conn](t)(net.Dial("tcp", ip.String()+":"+port))
	}
	if p := os.Getenv("PROFILE"); p != "" {
		f := must[*os.File](t)(os.Create(p))
		_ = pprof.StartCPUProfile(f)
		defer pprof.StopCPUProfile()
	}
	for name, load := range map[string]struct {
		size  int
		pause time.Duration
	}{"a usual line": {25 << 20, 4 * time.Millisecond}, "as fast as it goes": {100 << 20, 0}} {
		c := open("7000")
		var before, after unix.Rusage
		_ = unix.Getrusage(0, &before)
		start := time.Now()
		fmt.Fprintf(c, "give %d %d", load.size, load.pause)
		n, err := io.Copy(io.Discard, c)
		took := time.Since(start)
		_ = unix.Getrusage(0, &after)
		cpu := time.Duration(after.Utime.Nano() + after.Stime.Nano() - before.Utime.Nano() - before.Stime.Nano())
		c.Close()
		if err != nil {
			t.Fatal(n, err)
		}
		t.Logf("%s: %.0f Mbit/s, %.0f ms of the processor for 20 MB", name, float64(n)*8/took.Seconds()/1e6, cpu.Seconds()*1000*20/float64(n>>20))
	}
	cancel()
	<-done
}

func TestServeDevice(t *testing.T) {
	if os.Getenv("PLACEBO_DEVICE") == "" {
		t.Skip()
	}
	_ = os.WriteFile("/tmp/link", []byte(map[string]func(testing.TB) string{"": placeboServer, "amneziawg": amneziaServer, "vless": func(t testing.TB) string { return vlessServer(t, false) }}[os.Getenv("KIND")](t)), 0o600)
	time.Sleep(time.Minute)
}

// The other side of service/try.sh: servers of every protocol, the DNS server and a site of the network where the
// computer is, and its router, which counts every packet that should have gone into the tunnel.
func TestServeWorld(t *testing.T) {
	folder := os.Getenv("PLACEBO_WORLD")
	if folder == "" {
		t.Skip("only for service/try.sh")
	}
	for name, server := range map[string]func(testing.TB) string{"placebo": placeboServer, "amneziawg": amneziaServer,
		"vless": func(t testing.TB) string { return vlessServer(t, false) }, "xhttp": func(t testing.TB) string { return vlessServer(t, true) }} {
		link := strings.ReplaceAll(server(t), here, "server.example.com")
		if err := os.WriteFile(folder+"/"+name, []byte(link), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	site := must[net.Listener](t)(net.Listen("tcp", here+":80"))
	go func() {
		_ = http.Serve(site, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { fmt.Fprint(w, "past ", r.RemoteAddr) }))
	}()
	names := must[net.PacketConn](t)(net.ListenPacket("udp", here+":53"))
	var asked, leaked strings.Builder
	var mu sync.Mutex
	tell := func(b *strings.Builder, file string, what ...any) {
		mu.Lock()
		defer mu.Unlock()
		fmt.Fprintln(b, what...)
		_ = os.WriteFile(folder+"/"+file, []byte(b.String()), 0o644)
	}
	go func() {
		b := make([]byte, 2000)
		for {
			n, from, err := names.ReadFrom(b)
			if err != nil {
				return
			}
			var m dnsmessage.Message
			if m.Unpack(b[:n]) != nil {
				continue
			}
			q := m.Questions[0]
			tell(&asked, "asked", q.Name)
			m.Response, m.Additionals = true, nil
			if q.Type == dnsmessage.TypeA {
				m.Answers = []dnsmessage.Resource{{Header: dnsmessage.ResourceHeader{Name: q.Name, Type: q.Type, Class: q.Class, TTL: 60},
					Body: &dnsmessage.AResource{A: netip.MustParseAddr(here).As4()}}}
			}
			out, _ := m.Pack()
			_, _ = names.WriteTo(out, from)
		}
	}()
	const everyKind = unix.ETH_P_ALL<<8 | unix.ETH_P_ALL>>8
	fd := must[int](t)(unix.Socket(unix.AF_PACKET, unix.SOCK_DGRAM, everyKind))
	go func() {
		b := make([]byte, 2000)
		for {
			n, from, err := unix.Recvfrom(fd, b, 0)
			if err != nil {
				return
			}
			if link, ok := from.(*unix.SockaddrLinklayer); !ok || link.Pkttype != unix.PACKET_HOST || n < 40 || link.Ifindex == 1 {
				continue
			}
			to, _ := netip.AddrFromSlice(b[16:20])
			if b[0]>>4 == 6 {
				to, _ = netip.AddrFromSlice(b[24:40])
			} else if b[0]>>4 != 4 {
				continue
			}
			if own, _ := net.InterfaceAddrs(); !slices.ContainsFunc(own, func(a net.Addr) bool { return strings.HasPrefix(a.String(), to.String()+"/") }) {
				tell(&leaked, "leaked", to, b[9])
			}
		}
	}()
	tell(&leaked, "leaked", "nothing else may follow")
	_ = os.WriteFile(folder+"/ready", nil, 0o644)
	select {}
}
