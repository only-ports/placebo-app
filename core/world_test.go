package core

import (
	"bufio"
	"bytes"
	"cmp"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math/big"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
	xray "github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/infra/conf/serial"
	"golang.org/x/crypto/curve25519"
	"golang.org/x/net/dns/dnsmessage"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"

	"github.com/only-ports/placebo"
)

// here is the address of the servers. Another one than usual is for service/try.sh, where they are in a container.
var here = cmp.Or(os.Getenv("PLACEBO_HERE"), "127.0.0.1")

// talk plays every site: the page of the check, a page of any size, a slow answer, or an echo.
func talk(c net.Conn) {
	defer c.Close()
	first := make([]byte, 64<<10)
	n, err := c.Read(first)
	if err != nil {
		return
	}
	if bytes.HasPrefix(first[:n], []byte("GET /generate_204")) {
		_, _ = io.WriteString(c, "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n")
		return
	}
	var page int
	if _, err := fmt.Sscanf(string(first[:min(n, 40)]), "GET /give/%d ", &page); err == nil {
		fmt.Fprintf(c, "HTTP/1.1 200 OK\r\nContent-Length: %d\r\nConnection: close\r\n\r\n", page)
		chunk := bytes.Repeat([]byte("through "), 4<<10)
		for ; page > 0; page -= len(chunk) {
			if _, err := c.Write(chunk[:min(page, len(chunk))]); err != nil {
				return
			}
		}
		return
	}
	if string(first[:n]) == "think" {
		time.Sleep(2 * time.Second)
		_, _ = io.WriteString(c, "done")
		return
	}
	var size int
	var pause time.Duration
	if _, err := fmt.Sscanf(string(first[:min(n, 30)]), "give %d %d", &size, &pause); err == nil {
		for chunk := make([]byte, 20<<10); size > 0; size -= len(chunk) {
			if _, err := c.Write(chunk); err != nil {
				return
			}
			time.Sleep(pause)
		}
		return
	}
	_, _ = c.Write(first[:n])
	_, _ = io.Copy(c, c)
	if w, ok := c.(interface{ CloseWrite() error }); ok {
		_ = w.CloseWrite()
	}
}

var told atomic.Pointer[string]

// tell plays the gate of Hopium.
func tell(c net.Conn, key []byte) {
	defer c.Close()
	r, err := http.ReadRequest(bufio.NewReader(c))
	if err != nil {
		return
	}
	text, status := "", 200
	switch now := told.Load(); {
	case r.Host != "192.0.0.8" || r.Header.Get("Authorization") != "Bearer "+proof(key):
		status = 403
	case now == nil:
		status = 404
	default:
		text = strings.ReplaceAll(*now, "PHONE", r.URL.Query().Get("phone"))
	}
	fmt.Fprintf(c, "HTTP/1.1 %d x\r\nContent-Length: %d\r\nConnection: close\r\n\r\n%s", status, len(text), text)
}

func listen(t testing.TB) net.Listener {
	ln, err := net.Listen("tcp", here+":0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	return ln
}

// internet is one listener for TCP and one for UDP, whatever the address was.
func internet(t testing.TB) (sites, datagrams string) {
	ln := listen(t)
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go talk(c)
		}
	}()
	u, err := net.ListenPacket("udp", here+":0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { u.Close() })
	go func() {
		b := make([]byte, 64<<10)
		for {
			n, from, err := u.ReadFrom(b)
			if err != nil {
				return
			}
			_, _ = u.WriteTo(b[:n], from)
		}
	}()
	return ln.Addr().String(), u.LocalAddr().String()
}

func must[T any](t testing.TB) func(T, error) T {
	return func(v T, err error) T {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
		return v
	}
}

func certificate(t testing.TB, name string) (tls.Certificate, *ecdsa.PrivateKey) {
	key := must[*ecdsa.PrivateKey](t)(ecdsa.GenerateKey(elliptic.P256(), rand.Reader))
	c := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: name}, DNSNames: []string{name},
		NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour)}
	der := must[[]byte](t)(x509.CreateCertificate(rand.Reader, c, c, &key.PublicKey, key))
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}, key
}

func placeboServer(t testing.TB) string {
	sites, datagrams := internet(t)
	_, key := certificate(t, "example.org")
	access := placebo.Access{Name: "phone", Key: placebo.NewKey()}
	s := must[*placebo.Server](t)(placebo.NewServer(placebo.ServerConfig{TLS: &tls.Config{GetCertificate: placebo.SelfSigned(key, "example.org")},
		Access: []placebo.Access{access}, Dial: func(ctx context.Context, _, network, address string) (net.Conn, error) {
			if address == "192.0.0.8:80" {
				near, far := net.Pipe()
				go tell(far, access.Key[:])
				return near, nil
			}
			return (&net.Dialer{}).DialContext(ctx, network, map[string]string{"tcp": sites, "udp": datagrams}[network])
		}}))
	ln := listen(t)
	packets := must[net.PacketConn](t)(net.ListenPacket("udp", here+":0"))
	go func() { _ = s.Serve(ln) }()
	go func() { _ = s.ServeQUIC(packets) }()
	t.Cleanup(func() { s.Close() })
	return placebo.Link{Title: "Placebo", Addresses: []string{ln.Addr().String()}, QUIC: []string{packets.LocalAddr().String()}, Name: "example.org", Key: access.Key,
		Pin: must[placebo.Pin](t)(placebo.PinOfKey(key)), Browser: placebo.BrowserAuto}.String()
}

const account = "8a9f7a4e-2d5c-4b11-9a55-0d7c1f0c2f11"

// vlessServer is Xray with REALITY in front of a site of its own.
func vlessServer(t testing.TB, isXHTTP bool) string {
	sites, datagrams := internet(t)
	site, _ := certificate(t, "example.org")
	behind := must[net.Listener](t)(tls.Listen("tcp", here+":0", &tls.Config{Certificates: []tls.Certificate{site}, NextProtos: []string{"h2", "http/1.1"}, MinVersion: tls.VersionTLS13}))
	t.Cleanup(func() { behind.Close() })
	go func() {
		for {
			c, err := behind.Accept()
			if err != nil {
				return
			}
			go talk(c)
		}
	}()
	private := make([]byte, 32)
	_, _ = rand.Read(private)
	public := must[[]byte](t)(curve25519.X25519(private, curve25519.Basepoint))
	b64 := base64.RawURLEncoding.EncodeToString
	ln := listen(t)
	address := ln.Addr().(*net.TCPAddr)
	ln.Close()
	q := url.Values{"security": {"reality"}, "type": {"tcp"}, "flow": {"xtls-rprx-vision"}, "fp": {"chrome"}, "sni": {"example.org"},
		"pbk": {b64(public)}, "sid": {"0123456789abcdef"}, "encryption": {"none"}}
	stream := object{"network": "raw", "security": "reality", "realitySettings": object{"target": behind.Addr().String(),
		"serverNames": []string{"example.org"}, "privateKey": b64(private), "shortIds": []string{"0123456789abcdef"}}}
	if isXHTTP {
		stream["network"], stream["xhttpSettings"] = "xhttp", object{"path": "/"}
		q.Del("flow")
		q.Set("type", "xhttp")
		q.Set("path", "/")
		q.Set("extra", `{"xmux":{"maxConnections":2,"hMaxRequestTimes":"600-900"}}`)
	}
	config := must[[]byte](t)(json.Marshal(object{"log": object{"loglevel": "none"},
		"inbounds": []object{{"listen": here, "port": address.Port, "protocol": "vless", "streamSettings": stream,
			"settings": object{"decryption": "none", "clients": []object{{"id": account, "flow": q.Get("flow")}}}}},
		"outbounds": []object{{"tag": "sites", "protocol": "freedom", "settings": object{"redirect": sites}}, {"tag": "datagrams", "protocol": "freedom", "settings": object{"redirect": datagrams}}},
		"routing":   object{"rules": []object{{"network": "udp", "outboundTag": "datagrams"}}},
	}))
	server := must[*xray.Instance](t)(xray.New(must[*xray.Config](t)(serial.LoadJSONConfig(bytes.NewReader(config)))))
	if err := server.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { server.Close() })
	return (&url.URL{Scheme: "vless", User: url.User(account), Host: address.String(), RawQuery: q.Encode(), Fragment: "VLESS"}).String()
}

func amneziaServer(t testing.TB) string {
	pair := func() (private, public string) {
		k := make([]byte, 32)
		_, _ = rand.Read(k)
		k[0], k[31] = k[0]&248, k[31]&127|64
		return base64.StdEncoding.EncodeToString(k), base64.StdEncoding.EncodeToString(must[[]byte](t)(curve25519.X25519(k, curve25519.Basepoint)))
	}
	inHex := func(s string) string { return hex.EncodeToString(must[[]byte](t)(base64.StdEncoding.DecodeString(s))) }
	serverPrivate, serverPublic := pair()
	phonePrivate, phonePublic := pair()
	shared, _ := pair()
	hiding, _ := pair()
	inner := netip.MustParseAddr("10.9.0.1")
	dev, inside, err := netstack.CreateNetTUN([]netip.Addr{inner}, nil, 1280)
	if err != nil {
		t.Fatal(err)
	}
	d := device.NewDevice(dev, conn.NewDefaultBind(), device.NewLogger(device.LogLevelError, "server: "))
	t.Cleanup(d.Close)
	u := must[net.PacketConn](t)(net.ListenPacket("udp", here+":0"))
	port := u.LocalAddr().(*net.UDPAddr).Port
	u.Close()
	if err := d.IpcSet(fmt.Sprintf("private_key=%s\nlisten_port=%d\ns1=20\ns2=20\ns3=20\ns4=20\nh1=1\nh2=2\nh3=3\nh4=4\nheader_protection_key=%s\nrandom_trailers=1\npublic_key=%s\npreshared_key=%s\nallowed_ip=10.9.0.2/32\n",
		inHex(serverPrivate), port, inHex(hiding), inHex(phonePublic), inHex(shared))); err != nil {
		t.Fatal(err)
	}
	if err := d.Up(); err != nil {
		t.Fatal(err)
	}
	for _, p := range []uint16{80, 443, 7000} {
		ln := must[*gonet.TCPListener](t)(inside.ListenTCPAddrPort(netip.AddrPortFrom(inner, p)))
		go func() {
			for {
				c, err := ln.Accept()
				if err != nil {
					return
				}
				go talk(c)
			}
		}()
	}
	for _, p := range []uint16{53, 7000} {
		u := must[*gonet.UDPConn](t)(inside.ListenUDPAddrPort(netip.AddrPortFrom(inner, p)))
		go func() {
			b := make([]byte, 2000)
			for {
				n, from, err := u.ReadFrom(b)
				if err != nil {
					return
				}
				out := b[:n]
				var m dnsmessage.Message
				if p == 53 && m.Unpack(out) == nil { // every name leads here
					m.Response, m.Additionals = true, nil
					m.Answers = []dnsmessage.Resource{{Header: dnsmessage.ResourceHeader{Name: m.Questions[0].Name, Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET, TTL: 60},
						Body: &dnsmessage.AResource{A: inner.As4()}}}
					out, _ = m.Pack()
				}
				_, _ = u.WriteTo(out, from)
			}
		}()
	}
	return fmt.Sprintf(`[Interface]
PrivateKey = %s
Address = 10.9.0.2/32
DNS = 10.9.0.1
MTU = 1280
Jc = 4
Jmin = 64
Jmax = 600
S1 = 20
S2 = 20
S3 = 20
S4 = 20
H1 = 1
H2 = 2
H3 = 3
H4 = 4
HeaderProtectionKey = %s
RandomTrailers = on
ContentPaddingAddition = 0-64
RekeyAfterTime = 100-140

[Peer]
PublicKey = %s
PresharedKey = %s
Endpoint = %s:%d
AllowedIPs = 0.0.0.0/0, ::/0
PersistentKeepalive = 20-30
`, phonePrivate, hiding, serverPublic, shared, here, port)
}

// phone is a device whose whole traffic goes into the tunnel.
type phone struct {
	*stack.Stack
	t    testing.TB
	link *channel.Endpoint
	ctx  context.Context
	stop context.CancelFunc
}

func (p *phone) Read(b []byte) (int, error) {
	packet := p.link.ReadContext(p.ctx)
	if packet == nil {
		return 0, io.EOF
	}
	defer packet.DecRef()
	return copy(b, packet.ToView().AsSlice()), nil
}

func (p *phone) Write(b []byte) (int, error) { inject(p.link, b); return len(b), nil }
func (p *phone) Close() error                { p.stop(); return nil }

func newPhone(t testing.TB, e *Engine) *phone {
	t.Helper()
	p := &phone{t: t, link: channel.New(1024, tunnelMTU, ""), Stack: stack.New(stack.Options{NetworkProtocols: []stack.NetworkProtocolFactory{ipv4.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol}})}
	p.ctx, p.stop = context.WithCancel(context.Background())
	for _, err := range append(tuneTCP(p.Stack), p.CreateNIC(nic, p.link), p.AddProtocolAddress(nic, tcpip.ProtocolAddress{Protocol: ipv4.ProtocolNumber,
		AddressWithPrefix: tcpip.AddrFromSlice(ownFour.Addr().AsSlice()).WithPrefix()}, stack.AddressProperties{})) {
		if err != nil {
			t.Fatal(err)
		}
	}
	p.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: nic}})
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- e.Serve(ctx, p) }()
	t.Cleanup(func() {
		cancel()
		if err := <-done; err != nil {
			t.Error(err)
		}
	})
	return p
}

func (p *phone) dial(network, address string) (net.Conn, error) {
	to := netip.MustParseAddrPort(address)
	full := tcpip.FullAddress{NIC: nic, Addr: tcpip.AddrFromSlice(to.Addr().AsSlice()), Port: to.Port()}
	var c net.Conn
	var err error
	if network == "udp" {
		c, err = gonet.DialUDP(p.Stack, nil, &full, ipv4.ProtocolNumber)
	} else {
		ctx, cancel := context.WithTimeout(p.ctx, 20*time.Second)
		defer cancel()
		c, err = gonet.DialContextTCP(ctx, p.Stack, full, ipv4.ProtocolNumber)
	}
	if err == nil {
		_ = c.SetDeadline(time.Now().Add(20 * time.Second))
	}
	return c, err
}

// find asks the DNS of the tunnel.
func (p *phone) find(name string, kind dnsmessage.Type) dnsmessage.Message {
	p.t.Helper()
	q := dnsmessage.Message{Header: dnsmessage.Header{ID: 77, RecursionDesired: true},
		Questions: []dnsmessage.Question{{Name: dnsmessage.MustNewName(name + "."), Type: kind, Class: dnsmessage.ClassINET}}}
	c := must[net.Conn](p.t)(p.dial("udp", dnsServer.String()+":53"))
	defer c.Close()
	must[int](p.t)(c.Write(must[[]byte](p.t)(q.Pack())))
	b := make([]byte, 4<<10)
	n := must[int](p.t)(c.Read(b))
	var m dnsmessage.Message
	if err := m.Unpack(b[:n]); err != nil || m.ID != 77 || !m.Response {
		p.t.Fatal(name, err, m)
	}
	return m
}

func (p *phone) open(network, name string, port int) (net.Conn, error) {
	p.t.Helper()
	m := p.find(name, dnsmessage.TypeA)
	if len(m.Answers) != 1 {
		p.t.Fatal(name, m)
	}
	return p.dial(network, netip.AddrPortFrom(netip.AddrFrom4(m.Answers[0].Body.(*dnsmessage.AResource).A), uint16(port)).String())
}

// echo sends data and waits for all of it to come back.
func (p *phone) echo(name string, port, size int) error {
	p.t.Helper()
	c, err := p.open("tcp", name, port)
	if err != nil {
		return err
	}
	defer c.Close()
	data := make([]byte, size)
	for i := range data {
		data[i] = byte(i * i >> 7)
	}
	go func() { _, _ = c.Write(data) }()
	got := make([]byte, size)
	if n, err := io.ReadFull(c, got); err != nil {
		return fmt.Errorf("%d bytes of %d: %w", n, size, err)
	}
	if !bytes.Equal(got, data) {
		return errors.New("other bytes came back")
	}
	return nil
}

// slow ends its direction long before the answer comes.
func (p *phone) slow(name string) error {
	p.t.Helper()
	c, err := p.open("tcp", name, 7000)
	if err != nil {
		return err
	}
	defer c.Close()
	must[int](p.t)(c.Write([]byte("think")))
	if err := c.(*gonet.TCPConn).CloseWrite(); err != nil {
		return err
	}
	got, err := io.ReadAll(c)
	if err == nil && string(got) != "done" {
		err = fmt.Errorf("%q", got)
	}
	return err
}

// gap is a network between the phone and a server. When it is blocked, connections stay open and nothing passes.
type gap struct {
	net.Listener
	isBlocked atomic.Bool
}

func blockable(t testing.TB, link string) (string, *gap) {
	u := must[*url.URL](t)(url.Parse(link))
	g := &gap{Listener: listen(t)}
	to := u.Host
	go func() {
		for {
			a, err := g.Accept()
			if err != nil {
				return
			}
			b, err := net.Dial("tcp", to)
			if err != nil {
				a.Close()
				continue
			}
			pipe := func(to, from net.Conn) {
				defer to.Close()
				defer from.Close()
				buf := make([]byte, 32<<10)
				for {
					n, err := from.Read(buf)
					if err != nil {
						return
					}
					if g.isBlocked.Load() {
						continue
					}
					if _, err := to.Write(buf[:n]); err != nil {
						return
					}
				}
			}
			go pipe(a, b)
			go pipe(b, a)
		}
	}()
	link = strings.Replace(link, to, g.Addr().String(), 1)
	if fast := u.Query().Get("h3"); fast != "" {
		q := u.Query()
		q.Set("h3", g.datagrams(t, fast))
		link = strings.Replace(link, u.RawQuery, q.Encode(), 1)
	}
	return link, g
}

// datagrams does the same with UDP and returns the address to come in.
func (g *gap) datagrams(t testing.TB, to string) string {
	in := must[net.PacketConn](t)(net.ListenPacket("udp", "127.0.0.1:0"))
	t.Cleanup(func() { in.Close() })
	go func() {
		ways := map[string]net.Conn{} // to the server, one for each connection of the phone
		defer func() {
			for _, c := range ways {
				c.Close()
			}
		}()
		buf := make([]byte, 2000)
		for {
			n, from, err := in.ReadFrom(buf)
			if err != nil {
				return
			}
			out := ways[from.String()]
			if out == nil {
				if out, err = net.Dial("udp", to); err != nil {
					return
				}
				ways[from.String()] = out
				go func() {
					buf := make([]byte, 2000)
					for {
						n, err := out.Read(buf)
						if err != nil {
							return
						}
						if !g.isBlocked.Load() {
							_, _ = in.WriteTo(buf[:n], from)
						}
					}
				}()
			}
			if !g.isBlocked.Load() {
				_, _ = out.Write(buf[:n])
			}
		}
	}()
	return in.LocalAddr().String()
}

// serveAll starts a server of every protocol and writes the links into the folder.
func serveAll(t testing.TB, folder, name string) {
	for kind, server := range map[string]func(testing.TB) string{"placebo": placeboServer, "amneziawg": amneziaServer,
		"vless": func(t testing.TB) string { return vlessServer(t, false) }, "xhttp": func(t testing.TB) string { return vlessServer(t, true) }} {
		if err := os.WriteFile(filepath.Join(folder, kind), []byte(strings.ReplaceAll(server(t), here, name)), 0o644); err != nil {
			t.Fatal(err)
		}
	}
}

// TestServeComputer is the other side of service/try_computer_test.go: servers of every protocol at the same computer.
// They have their sites themselves, so nothing of theirs comes back into the tunnel.
func TestServeComputer(t *testing.T) {
	folder := os.Getenv("PLACEBO_SERVE")
	if folder == "" {
		t.Skip("only for service/try_computer_test.go")
	}
	serveAll(t, folder, here)
	_ = os.WriteFile(filepath.Join(folder, "ready"), nil, 0o644)
	select {}
}
