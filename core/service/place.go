package main

import (
	"cmp"
	"errors"
	"net"
	"net/netip"
	"slices"
	"strings"
	"syscall"

	"github.com/only-ports/placebo-app/core"
)

// route is a default route of the system.
type route struct {
	Index   int // of the interface
	Name    string
	Gateway string
	Is6     bool
	Metric  int
}

// exit is the interface that the system uses for one kind of addresses. Without one the index is 0.
type exit struct {
	Index     int
	Name      string
	Gateway   string
	Addresses string
}

// place is the network where the computer is.
type place struct {
	Four, Six exit
	DNS       []netip.Addr
}

// choose takes the best route of each kind, but not our own.
func choose(routes []route, ours int) place {
	best := func(is6 bool) exit {
		good := slices.DeleteFunc(slices.Clone(routes), func(r route) bool { return r.Is6 != is6 || r.Index == ours || r.Index == 0 })
		if len(good) == 0 {
			return exit{}
		}
		r := slices.MinFunc(good, func(a, b route) int { return cmp.Compare(a.Metric, b.Metric) })
		return exit{Index: r.Index, Name: r.Name, Gateway: r.Gateway}
	}
	return place{Four: best(false), Six: best(true)}
}

func (p place) isOnline() bool { return p.Four.Index != 0 || p.Six.Index != 0 }

// isSame tells that open connections are still good. IPv6 comes a moment later than IPv4 and its addresses change by
// themselves, so it counts only when there is nothing else.
func (p place) isSame(other place) bool {
	if p.Four.Index != 0 || other.Four.Index != 0 {
		return p.Four == other.Four
	}
	return p.Six == other.Six
}

// addressesOf lists the addresses of an interface. Of IPv6 only the network counts.
func addressesOf(index int, is6 bool) string {
	if index == 0 {
		return ""
	}
	i, err := net.InterfaceByIndex(index)
	if err != nil {
		return ""
	}
	list, err := i.Addrs()
	if err != nil {
		return ""
	}
	var out []string
	for _, a := range list {
		p, err := netip.ParsePrefix(a.String())
		if err != nil || p.Addr().Is6() != is6 || p.Addr().IsLinkLocalUnicast() {
			continue
		}
		if is6 {
			p = p.Masked()
		}
		out = append(out, p.String())
	}
	slices.Sort(out)
	return strings.Join(slices.Compact(out), " ")
}

// see finds out where the computer is now.
func see(s system, ours int) (place, error) {
	routes, err := s.routes()
	if err != nil {
		return place{}, err
	}
	p := choose(routes, ours)
	p.Four.Addresses = addressesOf(p.Four.Index, false)
	p.Six.Addresses = addressesOf(p.Six.Index, true)
	return p, nil
}

// local are networks around the computer: a printer or a router has to stay in reach while the tunnel is on.
var local = prefixes("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "127.0.0.0/8", "224.0.0.0/3",
	"fc00::/7", "fe80::/10", "ff00::/8")

// everything is two halves of each kind and not a default route: that one stays for our own connections.
var everything = prefixes("0.0.0.0/1", "128.0.0.0/1", "::/1", "8000::/1")

func prefixes(list ...string) (out []netip.Prefix) {
	for _, s := range list {
		out = append(out, netip.MustParsePrefix(s))
	}
	return out
}

func isLocal(ip netip.Addr) bool {
	ip = ip.Unmap().WithZone("")
	return ip.IsLoopback() || slices.ContainsFunc(local, func(p netip.Prefix) bool { return p.Contains(ip) })
}

// without returns what is left of the networks after the holes are cut out. Routes past the tunnel would need a gateway,
// would be wrong after every move, and somebody would have to remove them after a crash. Routes into the tunnel are
// gone together with it.
func without(all, holes []netip.Prefix) (out []netip.Prefix) {
	for _, p := range all {
		switch {
		case slices.ContainsFunc(holes, func(h netip.Prefix) bool { return h.Bits() <= p.Bits() && h.Contains(p.Addr()) }):
		case slices.ContainsFunc(holes, p.Overlaps):
			low, high := halves(p)
			out = append(out, without([]netip.Prefix{low, high}, holes)...)
		default:
			out = append(out, p)
		}
	}
	return out
}

func halves(p netip.Prefix) (low, high netip.Prefix) {
	bits := p.Bits()
	b := p.Addr().AsSlice()
	b[bits/8] |= 0x80 >> (bits % 8)
	middle, _ := netip.AddrFromSlice(b)
	return netip.PrefixFrom(p.Addr(), bits+1), netip.PrefixFrom(middle, bits+1)
}

var errNoNetwork = errors.New("there is no network")

// outside tells the core how to get past the tunnel. Connections to local networks do not come into it, the system
// finds the right interface for them.
func outside(p place) *core.Outside {
	return &core.Outside{DNS: p.DNS, Has4: p.Four.Index != 0, Has6: p.Six.Index != 0, Lead: func(network, address string, c syscall.RawConn) error {
		host, _, _ := net.SplitHostPort(address)
		if ip, err := netip.ParseAddr(host); err == nil && !ip.IsUnspecified() && isLocal(ip) {
			return nil
		}
		is6 := strings.HasSuffix(network, "6")
		to := p.Four
		if is6 {
			to = p.Six
		}
		if to.Index == 0 {
			return errNoNetwork
		}
		var failed error
		if err := c.Control(func(fd uintptr) { failed = tie(fd, to, is6) }); err != nil {
			return err
		}
		return failed
	}}
}

// publicDNS is asked too when the system has only a server on this computer: that one may ask us in its turn.
var publicDNS = []string{"1.1.1.1", "8.8.8.8"}

// usable makes a list of DNS servers for the core out of texts. What is not an address is skipped.
func usable(list []string) (out []netip.Addr) {
	add := func(s string) (isFar bool) {
		s, _, _ = strings.Cut(s, "#") // the name for TLS
		ip, err := netip.ParseAddr(s)
		if port, err2 := netip.ParseAddrPort(s); err != nil && err2 == nil {
			ip, err = port.Addr(), nil
		}
		ip = ip.Unmap()
		if err != nil || ip == wanted.dns {
			return false
		}
		if !slices.Contains(out, ip) {
			out = append(out, ip)
		}
		return !ip.IsLoopback()
	}
	hasFar := false
	for _, s := range list {
		hasFar = add(s) || hasFar
	}
	if !hasFar {
		for _, s := range publicDNS {
			add(s)
		}
	}
	return out
}
