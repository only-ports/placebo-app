package main

import (
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"slices"
	"strings"
	"syscall"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/tun"
	route_ "golang.org/x/net/route"
	"golang.org/x/sys/unix"
)

// computer runs macOS.
type computer struct {
	r    record
	name string // of the interface, the system chooses it
	// resolv is a file that the system writes for old programs. To us it tells cheaply who answers DNS now.
	resolv string
	again  time.Time // when everything was looked at
	// main and scoped are default routes, as routes has seen them the last time.
	main   []route
	scoped []scopedRoute
}

func newComputer() *computer {
	return &computer{r: record{path: "/var/db/placebo/changes.json"}, resolv: "/var/run/resolv.conf"}
}

func (c *computer) mayTunnel() bool { return os.Geteuid() == 0 }

// routes reads the table of the kernel. Besides the usual default route there may be one for each interface that is only
// for sockets tied to it, these do not count.
func (c *computer) routes() (out []route, err error) {
	data, err := route_.FetchRIB(syscall.AF_UNSPEC, route_.RIBTypeRoute, 0)
	if err != nil {
		return nil, err
	}
	messages, err := route_.ParseRIB(route_.RIBTypeRoute, data)
	if err != nil {
		return nil, err
	}
	c.scoped = nil
	for _, m := range messages {
		r, ok := m.(*route_.RouteMessage)
		if !ok || r.Flags&unix.RTF_UP == 0 || r.Flags&(unix.RTF_REJECT|unix.RTF_BLACKHOLE) != 0 || len(r.Addrs) <= unix.RTAX_NETMASK {
			continue
		}
		one := route{Index: r.Index}
		switch to := r.Addrs[unix.RTAX_DST].(type) {
		case *route_.Inet4Addr:
			mask, _ := r.Addrs[unix.RTAX_NETMASK].(*route_.Inet4Addr)
			if to.IP != [4]byte{} || mask != nil && mask.IP != [4]byte{} {
				continue
			}
		case *route_.Inet6Addr:
			mask, _ := r.Addrs[unix.RTAX_NETMASK].(*route_.Inet6Addr)
			if to.IP != [16]byte{} || mask != nil && mask.IP != [16]byte{} {
				continue
			}
			one.Is6 = true
		default:
			continue
		}
		switch gateway := r.Addrs[unix.RTAX_GATEWAY].(type) {
		case *route_.Inet4Addr:
			one.Gateway = netip.AddrFrom4(gateway.IP).String()
		case *route_.Inet6Addr:
			one.Gateway = netip.AddrFrom16(gateway.IP).String()
		}
		link, err := net.InterfaceByIndex(r.Index)
		if err != nil {
			continue
		}
		one.Name = link.Name
		if r.Flags&unix.RTF_IFSCOPE != 0 {
			c.scoped = append(c.scoped, scopedRoute{one.Name, one.Gateway, one.Is6})
			continue
		}
		out = append(out, one)
	}
	c.main = out
	return out, nil
}

// tie leads a socket to an interface, the kernel then takes the default route of that one, see lead.
func tie(fd uintptr, to exit, is6 bool) error {
	if is6 {
		return unix.SetsockoptInt(int(fd), unix.IPPROTO_IPV6, unix.IPV6_BOUND_IF, to.Index)
	}
	return unix.SetsockoptInt(int(fd), unix.IPPROTO_IP, unix.IP_BOUND_IF, to.Index)
}

func (c *computer) open() (tun.Device, int, error) {
	d, err := tun.CreateTUN("utun", wanted.mtu)
	if err != nil {
		return nil, 0, err
	}
	if c.name, err = d.Name(); err == nil {
		var i *net.Interface
		if i, err = net.InterfaceByName(c.name); err == nil {
			return d, i.Index, nil
		}
	}
	d.Close()
	return nil, 0, err
}

// lead gives a default route to sockets that are tied to the real interface. The usual one is not enough: as soon as
// there are more exact routes into the tunnel, such a socket finds no way at all. The system makes these routes itself,
// but only for the interfaces that it does not use at the moment.
func (c *computer) lead(p place) error {
	err := c.leadKind(p.Four, false)
	if err6 := c.leadKind(p.Six, true); p.Four.Index == 0 {
		err = err6
	}
	return err
}

func (c *computer) leadKind(to exit, is6 bool) error {
	want := scopedRoute{to.Name, to.Gateway, is6}
	if to.Index == 0 || slices.Contains(c.scoped, want) {
		return nil
	}
	isOld := func(r scopedRoute) bool { return r.Name == want.Name && r.Is6 == is6 }
	for _, r := range c.r.Scoped {
		if isOld(r) { // the same network card with another router
			_ = r.change("delete")
		}
	}
	c.r.Scoped = append(slices.DeleteFunc(c.r.Scoped, isOld), want)
	if err := c.r.save(); err != nil {
		return err
	}
	if err := want.change("add"); err != nil {
		return err
	}
	c.scoped = append(c.scoped, want)
	return nil
}

func (r scopedRoute) change(how string) error {
	args := []string{"-n", how, "-inet", "default"}
	if r.Is6 {
		args[2] = "-inet6"
	}
	switch ip, err := netip.ParseAddr(r.Gateway); {
	case err != nil:
		args = append(args, "-interface", r.Name)
	case ip.IsLinkLocalUnicast() && ip.Is6():
		args = append(args, ip.WithZone(r.Name).String())
	default:
		args = append(args, r.Gateway)
	}
	said, err := run("", "/sbin/route", append(args, "-ifscope", r.Name)...)
	if err != nil && !strings.Contains(said, "File exists") && !strings.Contains(said, "not in table") {
		return fmt.Errorf("default route of %s: %w", r.Name, err)
	}
	return nil
}

func (c *computer) setUp(p place) error {
	if err := c.lead(p); err != nil { // before the routes, so that no connection of ours is lost between them
		return err
	}
	for _, a := range wanted.addresses {
		args := []string{c.name, "inet6", a.String(), "alias"}
		if a.Addr().Is4() { // an interface between two: the other one is our DNS
			args = []string{c.name, "inet", a.String(), wanted.dns.String(), "alias"}
		}
		if _, err := run("", "/sbin/ifconfig", args...); err != nil {
			return err
		}
	}
	if _, err := run("", "/sbin/ifconfig", c.name, "up"); err != nil {
		return err
	}
	for _, p := range without(everything, local) {
		kind := "-inet"
		if p.Addr().Is6() {
			kind = "-inet6"
		}
		said, err := run("", "/sbin/route", "-n", "add", kind, p.String(), "-interface", c.name)
		if err == nil && strings.Contains(said, "File exists") { // the tool may end well all the same
			err = errors.New("another one is there already")
		}
		if err != nil {
			return fmt.Errorf("route %s: %w", p, err)
		}
	}
	return nil
}

// DNS of macOS belongs to network services like "Wi-Fi", each has servers from the network and maybe some that were set
// by hand, and the latter win. So ours are set by hand for every service, with the tool of the system, and what was
// there comes back. Our own interface is not a service and could not have any. The setting would stay even after a
// restart of the computer, the service starts with it and puts the old one back.

const networkSetup, scutil = "/usr/sbin/networksetup", "/usr/sbin/scutil"

func (c *computer) keep(p place, hasMoved bool) error {
	if err := c.lead(p); err != nil {
		return err
	}
	if !hasMoved {
		text, err := os.ReadFile(c.resolv)
		isFine := err != nil || slices.Contains(oldFile{Text: string(text)}.servers(), wanted.dns.String())
		if isFine || !p.isOnline() || time.Since(c.again) < 30*time.Second {
			return nil
		}
	}
	c.again = time.Now()
	names, err := services()
	if err != nil {
		return err
	}
	for _, name := range names {
		old, err := serversOfService(name)
		if err != nil {
			return err
		}
		if slices.Equal(old, []string{wanted.dns.String()}) {
			continue
		}
		if c.r.Services == nil {
			c.r.Services = map[string][]string{}
		}
		c.r.Services[name] = old // also when a person has changed it since
		if err := c.r.save(); err != nil {
			return err
		}
		if err := setServers(name, []string{wanted.dns.String()}); err != nil {
			return err
		}
	}
	forgetNames()
	if !p.isOnline() {
		return nil
	}
	// Another tunnel that is on may have a service that only it can change.
	var list []string
	for range 30 {
		said, err := run("show State:/Network/Global/DNS\n", scutil)
		if err != nil {
			return err
		}
		if list = valuesOf(said, "ServerAddresses"); len(list) == 0 || list[0] == wanted.dns.String() {
			return nil
		}
		time.Sleep(100 * time.Millisecond)
	}
	return errors.New("another program holds the DNS of the system, maybe another VPN")
}

// services lists the names of the network services. The first line is a note about the star, which is before those that
// are switched off.
func services() ([]string, error) {
	said, err := run("", networkSetup, "-listallnetworkservices")
	if err != nil {
		return nil, err
	}
	var out []string
	for i, line := range strings.Split(said, "\n") {
		if i > 0 && line != "" && !strings.HasPrefix(line, "*") {
			out = append(out, line)
		}
	}
	return out, nil
}

// serversOfService returns what was set by hand. Instead of an empty list the tool says a sentence.
func serversOfService(name string) ([]string, error) {
	said, err := run("", networkSetup, "-getdnsservers", name)
	if err != nil {
		return nil, err
	}
	out := []string{}
	for _, line := range strings.Split(said, "\n") {
		if _, err := netip.ParseAddr(strings.TrimSpace(line)); err == nil {
			out = append(out, strings.TrimSpace(line))
		}
	}
	return out, nil
}

func setServers(name string, list []string) error {
	if len(list) == 0 {
		list = []string{"Empty"}
	}
	_, err := run("", networkSetup, append([]string{"-setdnsservers", name}, list...)...)
	return err
}

func forgetNames() {
	_, _ = run("", "/usr/bin/dscacheutil", "-flushcache")
	_, _ = run("", "/usr/bin/killall", "-HUP", "mDNSResponder")
}

func (c *computer) putBack() error {
	if err := c.r.load(); err != nil {
		return err
	}
	return errors.Join(c.putBackRoutes(), c.putBackServers())
}

func (c *computer) putBackRoutes() error {
	if len(c.r.Scoped) == 0 {
		return nil
	}
	if _, err := c.routes(); err != nil {
		return err
	}
	for _, r := range c.r.Scoped {
		// An interface that is not the main one any more keeps it, the system wants to have one there.
		if slices.ContainsFunc(c.main, func(m route) bool { return m.Name == r.Name && m.Is6 == r.Is6 }) {
			if err := r.change("delete"); err != nil {
				return err
			}
		}
	}
	c.r.Scoped = nil
	return c.r.save()
}

func (c *computer) putBackServers() error {
	if len(c.r.Services) == 0 {
		return nil
	}
	names, err := services()
	if err != nil {
		return err
	}
	var failed error
	for name, old := range c.r.Services {
		if slices.Contains(names, name) {
			now, err := serversOfService(name)
			if err == nil && slices.Equal(now, []string{wanted.dns.String()}) { // else somebody has changed it since
				err = setServers(name, old)
			}
			if err != nil {
				failed = errors.Join(failed, err)
				continue
			}
		}
		delete(c.r.Services, name)
	}
	forgetNames()
	return errors.Join(failed, c.r.save())
}

// servers asks the system what the network has given to the service that is used now. What was set by hand before us
// is better.
func (c *computer) servers(place) []netip.Addr {
	said, _ := run("show State:/Network/Global/IPv4\nshow State:/Network/Global/IPv6\n", scutil)
	ids := valuesOf(said, "PrimaryService")
	if len(ids) == 0 {
		return usable(nil)
	}
	said, _ = run("show Setup:/Network/Service/"+ids[0]+"\n", scutil)
	if name := valuesOf(said, "UserDefinedName"); len(name) > 0 && len(c.r.Services[name[0]]) > 0 {
		return usable(c.r.Services[name[0]])
	}
	byHand, _ := run("show Setup:/Network/Service/"+ids[0]+"/DNS\n", scutil)
	given, _ := run("show State:/Network/Service/"+ids[0]+"/DNS\n", scutil)
	list := slices.DeleteFunc(valuesOf(byHand, "ServerAddresses"), func(s string) bool { return s == wanted.dns.String() })
	if len(list) == 0 {
		list = valuesOf(given, "ServerAddresses")
	}
	return usable(list)
}

// valuesOf reads a value or a list out of what scutil says:
//
//	PrimaryService : 1234
//	ServerAddresses : <array> {
//	  0 : 192.168.1.1
//	}
func valuesOf(said, key string) (out []string) {
	isInside := false
	for line := range strings.Lines(said) {
		name, value, _ := strings.Cut(strings.TrimSpace(line), " : ")
		switch {
		case name == "}":
			isInside = false
		case isInside:
			out = append(out, value)
		case name == key && strings.HasPrefix(value, "<array>"):
			isInside = true
		case name == key:
			out = append(out, value)
		}
	}
	return out
}

// mayAsk decides who may talk to the service of the whole system: the one who sits at the computer, that is the owner
// of the console. The socket is open for everybody and the kernel tells who has come. Somebody who has come by SSH or
// whose session is in the background does not own the console, and neither does a service.
func mayAsk(c *net.UnixConn) bool {
	uid, err := peer(c)
	if err != nil {
		return false
	}
	var console unix.Stat_t
	return uid == 0 || unix.Stat("/dev/console", &console) == nil && int(console.Uid) == uid
}

func peer(c *net.UnixConn) (uid int, err error) {
	raw, err := c.SyscallConn()
	if err != nil {
		return 0, err
	}
	var cred *unix.Xucred
	var failed error
	err = raw.Control(func(fd uintptr) { cred, failed = unix.GetsockoptXucred(int(fd), unix.SOL_LOCAL, unix.LOCAL_PEERCRED) })
	if err = errors.Join(err, failed); err != nil {
		return 0, err
	}
	return int(cred.Uid), nil
}

func usualSocket() string { return "/var/run/placebo/service.sock" }
