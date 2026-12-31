package core

import (
	"bufio"
	"cmp"
	"context"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun"
	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
)

// amneziaConfig is a file of AmneziaWG or of WireGuard, the difference is only in extra parameters.
type amneziaConfig struct {
	text, endpoint string
	device         string // settings in the language of the device, without the endpoint
	addresses, dns []netip.Addr
	mtu            int
	shared         []byte // the key that both sides know, a file may have none
}

const usualTunnelMTU = 1280 // fits every network

var (
	wordStart = regexp.MustCompile(`([a-z])([A-Z])`)
	// Parameters of [Interface] that the device takes as they are, see its own documentation.
	amneziaParameters = []string{"jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5",
		"content_padding_addition", "rekey_after_time", "rekey_timeout", "reject_after_time", "keepalive_timeout",
		"max_handshake_attempts", "random_trailers", "disable_cookies"}
	// These are about the machine and not about the tunnel.
	ignoredParameters = []string{"listen_port", "table", "pre_up", "post_up", "pre_down", "post_down", "save_config", "fw_mark"}
)

func parseAmneziaWG(text string) (config, error) {
	c := amneziaConfig{text: text, mtu: usualTunnelMTU}
	var own, public, peer strings.Builder
	section := ""
	for lines, number := bufio.NewScanner(strings.NewReader(text)), 1; lines.Scan(); number++ {
		line, _, _ := strings.Cut(lines.Text(), "#")
		line = strings.TrimSpace(line)
		damaged := problem("file-damaged", "line", number)
		if line == "" {
			continue
		}
		if strings.HasPrefix(line, "[") {
			if section = line; section == "[Peer]" && public.Len() > 0 {
				return nil, problem("file-peers")
			}
			continue
		}
		name, value, ok := strings.Cut(line, "=")
		value = strings.TrimSpace(value)
		if !ok || value == "" {
			return nil, damaged
		}
		name = strings.ToLower(wordStart.ReplaceAllString(strings.TrimSpace(name), "${1}_$2"))
		var err error
		switch section + name {
		case "[Interface]private_key", "[Interface]header_protection_key":
			err = putKey(&own, name, value)
		case "[Interface]address":
			c.addresses, err = addresses(value)
		case "[Interface]dns":
			c.dns, _ = addresses(value) // domains to search in may stand there too
		case "[Interface]mtu":
			if c.mtu, err = strconv.Atoi(value); err == nil && (c.mtu < 576 || c.mtu > 1500) {
				err = errors.New("MTU")
			}
		case "[Peer]public_key":
			err = putKey(&public, name, value)
		case "[Peer]preshared_key":
			err = putKey(&peer, name, value)
			c.shared, _ = base64.StdEncoding.DecodeString(value)
		case "[Peer]endpoint":
			var host, port string
			if host, port, err = net.SplitHostPort(value); err == nil && (host == "" || port == "") {
				err = errors.New("endpoint")
			}
			c.endpoint = value
		case "[Peer]persistent_keepalive":
			fmt.Fprintf(&peer, "persistent_keepalive_interval=%s\n", value)
		case "[Peer]allowed_ips": // everything goes through the tunnel, the app decides what stays outside
		default:
			switch {
			case section == "[Interface]" && slices.Contains(amneziaParameters, name):
				if value == "on" || value == "off" {
					value = map[string]string{"on": "1", "off": "0"}[value]
				}
				fmt.Fprintf(&own, "%s=%s\n", name, value)
			case section != "[Interface]" || !slices.Contains(ignoredParameters, name):
				return nil, problem("file-unsupported", "name", name, "line", number)
			}
		}
		if err != nil {
			return nil, damaged
		}
	}
	for _, need := range []struct {
		name string
		is   bool
	}{{"PrivateKey", strings.Contains(own.String(), "private_key=")}, {"Address", len(c.addresses) > 0}, {"PublicKey", public.Len() > 0}, {"Endpoint", c.endpoint != ""}} {
		if !need.is {
			return nil, problem("file-incomplete", "name", need.name)
		}
	}
	c.device = own.String() + public.String() + peer.String() + "replace_allowed_ips=true\nallowed_ip=0.0.0.0/0\nallowed_ip=::/0\n"
	if len(c.dns) == 0 {
		c.dns = []netip.Addr{netip.MustParseAddr("1.1.1.1")}
	}
	return c, nil
}

func putKey(b *strings.Builder, name, value string) error {
	key, err := base64.StdEncoding.DecodeString(value)
	if err != nil || len(key) != 32 {
		return errors.New("key")
	}
	fmt.Fprintf(b, "%s=%s\n", name, hex.EncodeToString(key))
	return nil
}

func addresses(list string) (out []netip.Addr, last error) {
	for _, s := range strings.Split(list, ",") {
		s, _, _ = strings.Cut(strings.TrimSpace(s), "/")
		ip, err := netip.ParseAddr(s)
		if err != nil {
			last = err
			continue
		}
		out = append(out, ip)
	}
	return out, last
}

func (c amneziaConfig) found() Found {
	return Found{Protocol: AmneziaWG, Address: c.endpoint, Text: c.text}
}

func (c amneziaConfig) path() Path { return Path{Name: "AmneziaWG", Over: "UDP"} }

func (c amneziaConfig) secret() []byte { return c.shared }

func (c amneziaConfig) open() (way, error) {
	host, port, _ := net.SplitHostPort(c.endpoint)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	ips, err := net.DefaultResolver.LookupNetIP(ctx, "ip", host)
	if err != nil {
		return nil, err
	}
	best := slices.MinFunc(ips, func(a, b netip.Addr) int { return cmp.Compare(b2i(a.Unmap().Is6()), b2i(b.Unmap().Is6())) }).Unmap()
	n, err := newInnerNet(c)
	if err != nil {
		return nil, err
	}
	n.device = device.NewDevice(n, conn.NewDefaultBind(), device.NewLogger(device.LogLevelSilent, ""))
	err = n.device.IpcSet(c.device + "endpoint=" + net.JoinHostPort(best.String(), port) + "\n")
	if err == nil {
		err = n.device.Up()
	}
	if err != nil {
		n.Close()
		return nil, problem("file-refused", "detail", err)
	}
	return n, nil
}

func b2i(b bool) int {
	if b {
		return 1
	}
	return 0
}

// innerNet is the network inside of the tunnel. To the device it is an interface with packets, to the app a way.
type innerNet struct {
	device *device.Device
	stack  *stack.Stack
	link   *channel.Endpoint
	events chan tun.Event
	mtu    int
	has4   bool
	has6   bool
	names  *lookup

	ctx  context.Context
	stop context.CancelFunc
	once sync.Once
}

const (
	usualWindow  = 1 << 20  // of a new connection
	widestWindow = 16 << 20 // 100 MB/s over 150 ms
)

// spareDNS is asked through the tunnel too, when the servers from the file are silent.
var spareDNS = netip.MustParseAddr("8.8.8.8")

func newInnerNet(c amneziaConfig) (*innerNet, error) {
	n := &innerNet{mtu: c.mtu, events: make(chan tun.Event), link: channel.New(1024, uint32(c.mtu), "")}
	n.ctx, n.stop = context.WithCancel(context.Background())
	n.stack = stack.New(stack.Options{NetworkProtocols: []stack.NetworkProtocolFactory{ipv4.NewProtocol, ipv6.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol}})
	errs := append(tuneTCP(n.stack), n.stack.CreateNIC(nic, n.link))
	for _, ip := range c.addresses {
		kind := ipv4.ProtocolNumber
		if ip.Is6() {
			kind, n.has6 = ipv6.ProtocolNumber, true
		} else {
			n.has4 = true
		}
		errs = append(errs, n.stack.AddProtocolAddress(nic, tcpip.ProtocolAddress{Protocol: kind,
			AddressWithPrefix: tcpip.AddrFromSlice(ip.AsSlice()).WithPrefix()}, stack.AddressProperties{}))
	}
	for _, err := range errs {
		if err != nil {
			n.stop()
			n.stack.Close()
			return nil, errors.New(err.String())
		}
	}
	n.stack.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: nic}, {Destination: header.IPv6EmptySubnet, NIC: nic}})
	kind := "ip4"
	if !n.has4 {
		kind = "ip6"
	}
	n.names = newLookup(kind, append(slices.Clone(c.dns), spareDNS), n.connect)
	return n, nil
}

// tuneTCP makes a network stack fast on long ways with losses.
func tuneTCP(s *stack.Stack) (errs []tcpip.Error) {
	sack, moderate, reno := tcpip.TCPSACKEnabled(true), tcpip.TCPModerateReceiveBufferOption(true), tcpip.CongestionControlOption("reno")
	recovery := tcpip.TCPRecovery(0) // without RACK: in gVisor one lost packet can stop a connection for seconds with it
	receive := tcpip.TCPReceiveBufferSizeRangeOption{Min: tcp.MinBufferSize, Default: usualWindow, Max: widestWindow}
	send := tcpip.TCPSendBufferSizeRangeOption{Min: tcp.MinBufferSize, Default: usualWindow, Max: widestWindow}
	for _, o := range []tcpip.SettableTransportProtocolOption{&sack, &moderate, &reno, &recovery, &receive, &send} {
		errs = append(errs, s.SetTransportProtocolOption(tcp.ProtocolNumber, o))
	}
	return errs
}

func (n *innerNet) DialContext(ctx context.Context, network, address string) (net.Conn, error) {
	host, port, err := net.SplitHostPort(address)
	if err != nil {
		return nil, err
	}
	number, err := strconv.ParseUint(port, 10, 16)
	if err != nil {
		return nil, err
	}
	ip, err := netip.ParseAddr(host)
	if err != nil {
		if ip, err = n.names.find(ctx, host); err != nil {
			return nil, err
		}
	}
	return n.connect(ctx, network, netip.AddrPortFrom(ip, uint16(number)))
}

func (n *innerNet) connect(ctx context.Context, network string, to netip.AddrPort) (net.Conn, error) {
	kind := ipv4.ProtocolNumber
	if to.Addr().Is6() {
		kind = ipv6.ProtocolNumber
	}
	if to.Addr().Is6() && !n.has6 || to.Addr().Is4() && !n.has4 {
		return nil, errors.New("the tunnel has no address of this kind")
	}
	full := tcpip.FullAddress{NIC: nic, Addr: tcpip.AddrFromSlice(to.Addr().AsSlice()), Port: to.Port()}
	if strings.HasPrefix(network, "udp") {
		return gonet.DialUDP(n.stack, nil, &full, kind)
	}
	return gonet.DialContextTCP(ctx, n.stack, full, kind)
}

// Moved opens another port, connections inside live on.
func (n *innerNet) Moved() {
	_ = n.device.BindUpdate()
	n.device.SendKeepalivesToPeersWithCurrentKeypair()
}

// The side of the device.

func (n *innerNet) File() *os.File           { return nil }
func (n *innerNet) MTU() (int, error)        { return n.mtu, nil }
func (n *innerNet) Name() (string, error)    { return "placebo", nil }
func (n *innerNet) Events() <-chan tun.Event { return n.events }
func (n *innerNet) BatchSize() int           { return conn.IdealBatchSize }

// Close closes the device too, which in turn closes this.
func (n *innerNet) Close() error {
	n.once.Do(func() {
		n.stop()
		close(n.events)
		if n.device != nil {
			go n.device.Close()
		}
		n.stack.Close()
	})
	return nil
}

// Read waits for a packet and takes the others that are ready.
func (n *innerNet) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	p := n.link.ReadContext(n.ctx)
	if p == nil {
		return 0, os.ErrClosed
	}
	for i := 0; ; {
		sizes[i] = 0
		for _, part := range p.AsSlices() {
			sizes[i] += copy(bufs[i][offset+sizes[i]:], part)
		}
		p.DecRef()
		if i++; i == len(bufs) {
			return i, nil
		}
		if p = n.link.Read(); p == nil {
			return i, nil
		}
	}
}

func (n *innerNet) Write(bufs [][]byte, offset int) (int, error) {
	for _, b := range bufs {
		inject(n.link, b[offset:])
	}
	return len(bufs), nil
}

// inject gives a packet to a network stack.
func inject(link *channel.Endpoint, packet []byte) {
	if len(packet) == 0 {
		return
	}
	kind := header.IPv4ProtocolNumber
	if packet[0]>>4 == 6 {
		kind = header.IPv6ProtocolNumber
	}
	p := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(append([]byte(nil), packet...))})
	link.InjectInbound(kind, p)
	p.DecRef()
}
