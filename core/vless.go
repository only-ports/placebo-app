package core

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/xtls/xray-core/app/dispatcher"
	"github.com/xtls/xray-core/app/policy"
	"github.com/xtls/xray-core/app/proxyman"
	_ "github.com/xtls/xray-core/app/proxyman/inbound" // Xray finds its parts by themselves
	_ "github.com/xtls/xray-core/app/proxyman/outbound"
	"github.com/xtls/xray-core/common"
	"github.com/xtls/xray-core/common/buf"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/serial"
	xray "github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/routing"
	"github.com/xtls/xray-core/infra/conf"
	"github.com/xtls/xray-core/transport"
)

type object = map[string]any

type vlessConfig struct {
	title, address, text string
	by                   Path
	outbound             *xray.OutboundHandlerConfig
}

var uuid = regexp.MustCompile(`^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$`)

func parseVLESS(text string) (config, error) {
	damaged := func(detail string) (config, error) { return nil, problem("link-damaged", "detail", detail) }
	u, err := url.Parse(text)
	if err != nil {
		return damaged("not an address") // the error would repeat the link, and it holds a secret
	}
	q, err := url.ParseQuery(u.RawQuery)
	if err != nil {
		return damaged("parameters")
	}
	port, err := strconv.ParseUint(u.Port(), 10, 16)
	switch {
	case u.Hostname() == "" || err != nil || port == 0:
		return damaged("address")
	case !uuid.MatchString(u.User.Username()):
		return damaged("id")
	}
	or := func(name, other string) string {
		if v := q.Get(name); v != "" {
			return v
		}
		return other
	}
	name := or("sni", or("host", u.Hostname()))
	var alpn []string
	if q.Get("alpn") != "" {
		alpn = strings.Split(q.Get("alpn"), ",")
	}

	stream := object{}
	switch security := or("security", "none"); security {
	case "none":
	case "tls":
		stream["tlsSettings"] = object{"serverName": name, "fingerprint": or("fp", "chrome"), "alpn": alpn,
			"echConfigList": q.Get("ech"), "pinnedPeerCertSha256": q.Get("pcs"), "verifyPeerCertByName": q.Get("vcn")}
	case "reality":
		stream["realitySettings"] = object{"serverName": name, "fingerprint": or("fp", "chrome"), "publicKey": q.Get("pbk"),
			"shortId": q.Get("sid"), "spiderX": q.Get("spx"), "mldsa65Verify": q.Get("pqv")}
	default:
		return nil, problem("link-unsupported", "name", security)
	}
	stream["security"] = or("security", "none")

	network := or("type", "tcp")
	stream["network"] = network
	switch network {
	case "tcp", "raw":
		if kind := or("headerType", "none"); kind != "none" {
			stream["rawSettings"] = object{"header": object{"type": kind, "request": object{"path": strings.Split(or("path", "/"), ","),
				"headers": object{"Host": strings.Split(q.Get("host"), ",")}}}}
		}
	case "xhttp", "splithttp":
		settings := object{"host": q.Get("host"), "path": or("path", "/"), "mode": or("mode", "auto")}
		if extra := q.Get("extra"); extra != "" {
			if !json.Valid([]byte(extra)) {
				return damaged("extra")
			}
			settings["extra"] = json.RawMessage(extra)
		}
		stream["xhttpSettings"] = settings
	case "ws":
		stream["wsSettings"] = object{"host": q.Get("host"), "path": or("path", "/")}
	case "httpupgrade":
		stream["httpupgradeSettings"] = object{"host": q.Get("host"), "path": or("path", "/")}
	case "grpc":
		stream["grpcSettings"] = object{"serviceName": q.Get("serviceName"), "authority": q.Get("authority"), "multiMode": q.Get("mode") == "multi"}
	default:
		return nil, problem("link-unsupported", "name", network)
	}

	settings, err := json.Marshal(object{"protocol": "vless", "streamSettings": stream,
		"settings": object{"address": u.Hostname(), "port": port, "id": u.User.Username(), "flow": q.Get("flow"), "encryption": or("encryption", "none")}})
	if err != nil {
		return nil, err
	}
	var detour conf.OutboundDetourConfig
	if err := json.Unmarshal(settings, &detour); err != nil {
		return damaged("settings")
	}
	c := vlessConfig{title: u.Fragment, address: net.JoinHostPort(u.Hostname(), u.Port()), text: text, by: Path{Name: transports[network], Over: "TCP"}}
	if c.by.Name == "" {
		c.by.Name = "VLESS"
	}
	if c.by.Name == "XHTTP" && len(alpn) == 1 && alpn[0] == "h3" {
		c.by.Over = "UDP"
	}
	if c.outbound, err = detour.Build(); err != nil {
		return damaged("settings")
	}
	return c, nil
}

func (c vlessConfig) found() Found {
	return Found{Title: c.title, Protocol: VLESS, Address: c.address, Text: c.text}
}

// transports have names of their own.
var transports = map[string]string{"xhttp": "XHTTP", "splithttp": "XHTTP", "ws": "WebSocket", "httpupgrade": "HTTPUpgrade", "grpc": "gRPC"}

func (c vlessConfig) path() Path { return c.by }

func (c vlessConfig) secret() []byte { return nil }

func (c vlessConfig) open() (way, error) {
	// VLESS can not tell the other side that one direction has ended, so Xray breaks the connection a second later. An
	// application may still be waiting for the answer.
	patience := &policy.Policy{Timeout: &policy.Policy_Timeout{DownlinkOnly: &policy.Second{Value: 10}}}
	x := &xrayWay{config: &xray.Config{
		App: []*serial.TypedMessage{serial.ToTypedMessage(&dispatcher.Config{}), serial.ToTypedMessage(&proxyman.InboundConfig{}),
			serial.ToTypedMessage(&proxyman.OutboundConfig{}), serial.ToTypedMessage(&policy.Config{Level: map[uint32]*policy.Policy{0: patience}})},
		Outbound: []*xray.OutboundHandlerConfig{c.outbound},
	}}
	return x, x.start()
}

// xrayWay is an Xray inside this program. It listens nowhere.
type xrayWay struct {
	config *xray.Config

	mu     sync.Mutex
	now    *xray.Instance
	isOver bool
}

func (x *xrayWay) start() error {
	fresh, err := xray.New(x.config)
	if err != nil {
		return err
	}
	if err := fresh.Start(); err != nil {
		return err
	}
	x.mu.Lock()
	old := x.now
	x.now = fresh
	if x.isOver {
		old, x.now = fresh, nil
	}
	x.mu.Unlock()
	if old != nil {
		return old.Close()
	}
	return nil
}

// Moved starts anew: connections of the old network would wait for an answer until a timeout.
func (x *xrayWay) Moved() { _ = x.start() }

func (x *xrayWay) Close() error {
	x.mu.Lock()
	old := x.now
	x.now, x.isOver = nil, true
	x.mu.Unlock()
	if old != nil {
		return old.Close()
	}
	return nil
}

func (x *xrayWay) DialContext(ctx context.Context, network, address string) (net.Conn, error) {
	x.mu.Lock()
	now := x.now
	x.mu.Unlock()
	if now == nil {
		return nil, net.ErrClosed
	}
	to, err := xnet.ParseDestination(network + ":" + address)
	if err != nil {
		return nil, err
	}
	// The connection outlives ctx, which is about dialing. The value is what core.Dial puts there, but its connections
	// can not end one direction and leave the other open.
	ctx, stop := context.WithCancel(context.WithValue(context.WithoutCancel(ctx), xray.XrayKey(1), now))
	link, err := now.GetFeature(routing.DispatcherType()).(routing.Dispatcher).Dispatch(ctx, to)
	if err != nil {
		stop()
		return nil, err
	}
	reader := &buf.BufferedReader{Reader: link.Reader}
	if network == "udp" {
		reader.Splitter = buf.SplitFirstBytes
	}
	return &xrayConn{link: link, reader: reader, stop: stop}, nil
}

// xrayConn is one connection through Xray. For UDP every Read and Write is a datagram.
type xrayConn struct {
	link   *transport.Link
	reader *buf.BufferedReader
	stop   context.CancelFunc
}

func (c *xrayConn) Read(b []byte) (int, error) {
	n, err := c.reader.Read(b)
	if err != nil && !errors.Is(err, io.EOF) {
		err = net.ErrClosed
	}
	return n, err
}

func (c *xrayConn) Write(b []byte) (int, error) {
	if err := c.link.Writer.WriteMultiBuffer(buf.MergeBytes(nil, b)); err != nil {
		return 0, err
	}
	return len(b), nil
}

func (c *xrayConn) CloseWrite() error { return common.Close(c.link.Writer) }

func (c *xrayConn) Close() error {
	common.Interrupt(c.link.Reader)
	common.Interrupt(c.link.Writer)
	c.stop()
	return nil
}

func (c *xrayConn) LocalAddr() net.Addr              { return &net.TCPAddr{} }
func (c *xrayConn) RemoteAddr() net.Addr             { return &net.TCPAddr{} }
func (c *xrayConn) SetDeadline(time.Time) error      { return nil }
func (c *xrayConn) SetReadDeadline(time.Time) error  { return nil }
func (c *xrayConn) SetWriteDeadline(time.Time) error { return nil }
