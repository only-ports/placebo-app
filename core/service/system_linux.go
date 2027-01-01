package main

import (
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"os/user"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/tun"
	"github.com/vishvananda/netlink"
	"golang.org/x/sys/unix"
)

const interfaceName = "placebo"

// computer runs Linux.
type computer struct {
	r      record
	resolv resolv
	root   string // of the files in /proc/sys and /run, tests have one of their own
}

func newComputer() *computer {
	c := &computer{r: record{path: "/var/lib/placebo/changes.json"}, root: "/"}
	c.resolv = resolv{"/etc/resolv.conf", &c.r}
	return c
}

func (c *computer) mayTunnel() bool {
	h := unix.CapUserHeader{Version: unix.LINUX_CAPABILITY_VERSION_3}
	var data [2]unix.CapUserData
	if unix.Capget(&h, &data[0]) != nil || data[0].Effective&(1<<unix.CAP_NET_ADMIN) == 0 {
		return false
	}
	_, err := os.Stat("/dev/net/tun")
	return err == nil
}

func (c *computer) routes() (out []route, err error) {
	for _, family := range []int{netlink.FAMILY_V4, netlink.FAMILY_V6} {
		list, err := netlink.RouteList(nil, family)
		if err != nil && !errors.Is(err, netlink.ErrDumpInterrupted) {
			return nil, err
		}
		for _, r := range list {
			if size := 0; r.Dst != nil {
				if size, _ = r.Dst.Mask.Size(); size > 0 {
					continue
				}
			}
			if r.Type != unix.RTN_UNICAST || r.Flags&(unix.RTNH_F_DEAD|unix.RTNH_F_LINKDOWN) != 0 {
				continue
			}
			if len(r.MultiPath) > 0 {
				r.LinkIndex, r.Gw = r.MultiPath[0].LinkIndex, r.MultiPath[0].Gw
			}
			link, err := net.InterfaceByIndex(r.LinkIndex)
			if err != nil {
				continue // it has just gone
			}
			out = append(out, route{Index: r.LinkIndex, Name: link.Name, Gateway: r.Gw.String(), Is6: family == netlink.FAMILY_V6, Metric: r.Priority})
		}
	}
	return out, nil
}

// tie leads a socket to an interface. The routes of the others do not count for it any more.
func tie(fd uintptr, to exit, _ bool) error { return unix.BindToDevice(int(fd), to.Name) }

func (c *computer) open() (tun.Device, int, error) {
	var d tun.Device
	var err error
	for range 10 { // the one before may be still on its way out
		if d, err = tun.CreateTUN(interfaceName, wanted.mtu); !errors.Is(err, unix.EBUSY) {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	if err != nil {
		return nil, 0, err
	}
	i, err := net.InterfaceByName(interfaceName)
	if err != nil {
		d.Close()
		return nil, 0, err
	}
	return d, i.Index, nil
}

func (c *computer) setUp(place) error {
	link, err := netlink.LinkByName(interfaceName)
	if err != nil {
		return err
	}
	// Many switch IPv6 off for new interfaces. When it is off everywhere, nothing can go past us by it.
	_ = os.WriteFile(c.path("proc/sys/net/ipv6/conf/"+interfaceName+"/disable_ipv6"), []byte("0"), 0o644)
	off, err := os.ReadFile(c.path("proc/sys/net/ipv6/conf/" + interfaceName + "/disable_ipv6"))
	has6 := err == nil && strings.TrimSpace(string(off)) == "0"
	for _, a := range wanted.addresses {
		if a.Addr().Is6() && !has6 {
			continue
		}
		address := &netlink.Addr{IPNet: network(a)}
		if a.Addr().Is6() {
			address.Flags = unix.IFA_F_NODAD
		}
		if err := netlink.AddrAdd(link, address); err != nil {
			return fmt.Errorf("address %s: %w", a, err)
		}
	}
	if err := netlink.LinkSetUp(link); err != nil {
		return err
	}
	for _, p := range without(everything, local) {
		if p.Addr().Is6() && !has6 {
			continue
		}
		if err := netlink.RouteAdd(&netlink.Route{LinkIndex: link.Attrs().Index, Dst: network(p), Scope: netlink.SCOPE_LINK}); err != nil {
			return fmt.Errorf("route %s: %w", p, err)
		}
	}
	return nil
}

func network(p netip.Prefix) *net.IPNet {
	return &net.IPNet{IP: p.Addr().AsSlice(), Mask: net.CIDRMask(p.Bits(), p.Addr().BitLen())}
}

func (c *computer) path(name string) string { return filepath.Join(c.root, name) }

// Most computers have systemd-resolved: programs ask it at an address of its own, and it knows which interface has
// which servers. Ours gets every name. It forgets that together with the interface, so there is nothing to repair.
// Without it, or when programs do not ask it, /etc/resolv.conf says where to ask.

var resolvedStubs = []string{"127.0.0.53", "127.0.0.54"}

func isBehindResolved(f oldFile) bool {
	list := f.servers()
	return len(list) > 0 && !slices.ContainsFunc(list, func(s string) bool { return !slices.Contains(resolvedStubs, s) })
}

func (c *computer) hasResolved() bool {
	_, err := os.Stat(c.path("run/systemd/resolve"))
	return err == nil
}

func (c *computer) servers(p place) []netip.Addr {
	f, _ := c.resolv.before()
	list := f.servers()
	if !isBehindResolved(f) {
		return usable(list)
	}
	said, _ := run("", "resolvectl", "dns")
	return usable(serversOfResolved(said, p.Four.Name, p.Six.Name))
}

// serversOfResolved reads lines like "Link 2 (eth0): 192.168.1.1 fe80::1". The first one is "Global:" and counts when
// the interfaces have none.
func serversOfResolved(said string, names ...string) (out []string) {
	var global []string
	for line := range strings.Lines(said) {
		who, list, _ := strings.Cut(line, ": ")
		if who == "Global" {
			global = strings.Fields(list)
		}
		for _, name := range slices.Compact(names) {
			if name != "" && strings.HasSuffix(who, "("+name+")") {
				out = append(out, strings.Fields(list)...)
			}
		}
	}
	if len(out) == 0 {
		return global
	}
	return out
}

func (c *computer) keep(p place, hasMoved bool) error {
	f, err := c.resolv.before()
	if err != nil {
		return err
	}
	isBehind := isBehindResolved(f)
	if hasMoved {
		if err := c.loosen(p.Four.Name); err != nil {
			return err
		}
		if c.hasResolved() {
			if err := c.tellResolved(); err != nil && isBehind {
				return err
			}
		}
	}
	if isBehind {
		return nil
	}
	return c.resolv.take(wanted.dns.String())
}

func (c *computer) tellResolved() error {
	for _, args := range [][]string{{"dns", interfaceName, wanted.dns.String()}, {"domain", interfaceName, "~."}} {
		if _, err := run("", "resolvectl", args...); err != nil {
			return err
		}
	}
	// Our answers have no signatures and our server knows no TLS. Old versions do not know all of these words.
	for _, args := range [][]string{{"default-route", interfaceName, "yes"}, {"dnssec", interfaceName, "no"}, {"dnsovertls", interfaceName, "no"}, {"llmnr", interfaceName, "no"}, {"mdns", interfaceName, "no"}, {"flush-caches"}} {
		_, _ = run("", "resolvectl", args...)
	}
	return nil
}

// loosen switches the strict filter of the real interface to the usual one. The strict one drops packets that come
// from another side than the routes say, and these are the answers of our server.
func (c *computer) loosen(name string) error {
	const strict, loose = "1", "2"
	mode := func(name string) string {
		b, _ := os.ReadFile(c.path("proc/sys/net/ipv4/conf/" + name + "/rp_filter"))
		return strings.TrimSpace(string(b))
	}
	if name == "" || max(mode("all"), mode(name)) != strict { // the larger one counts
		return nil
	}
	if c.r.ReversePath == nil {
		c.r.ReversePath = map[string]string{}
	}
	c.r.ReversePath[name] = mode(name)
	if err := c.r.save(); err != nil {
		return err
	}
	return os.WriteFile(c.path("proc/sys/net/ipv4/conf/"+name+"/rp_filter"), []byte(loose), 0o644)
}

func (c *computer) putBack() error {
	if err := c.r.load(); err != nil {
		return err
	}
	for name, old := range c.r.ReversePath {
		if err := os.WriteFile(c.path("proc/sys/net/ipv4/conf/"+name+"/rp_filter"), []byte(old), 0o644); err != nil && !errors.Is(err, os.ErrNotExist) {
			return err
		}
	}
	c.r.ReversePath = nil
	if err := c.r.save(); err != nil {
		return err
	}
	if c.hasResolved() {
		if _, err := net.InterfaceByName(interfaceName); err == nil {
			_, _ = run("", "resolvectl", "revert", interfaceName)
			_, _ = run("", "resolvectl", "flush-caches")
		}
	}
	return c.resolv.putBack()
}

// mayAsk decides who may talk to the service of the whole system: the one who sits at the computer. The socket is open
// for everybody, because a group would need a new login after the installation, and the kernel tells who has come.
// systemd-logind knows who has a session at a screen of this computer that is in front now, polkit asks it too.
// Somebody who has come over the network has none, and neither has a service. Where there is no logind, or for remote
// administration, root makes a group "placebo".
func mayAsk(c *net.UnixConn) bool {
	uid, err := peer(c)
	return err == nil && (uid == 0 || sitsHere("/run/systemd/sessions", uid) || isInGroup(uid, "placebo"))
}

func peer(c *net.UnixConn) (uid int, err error) {
	raw, err := c.SyscallConn()
	if err != nil {
		return 0, err
	}
	var cred *unix.Ucred
	var failed error
	err = raw.Control(func(fd uintptr) { cred, failed = unix.GetsockoptUcred(int(fd), unix.SOL_SOCKET, unix.SO_PEERCRED) })
	if err = errors.Join(err, failed); err != nil {
		return 0, err
	}
	return int(cred.Uid), nil
}

func sitsHere(folder string, uid int) bool {
	files, _ := os.ReadDir(folder)
	for _, f := range files {
		if !f.Type().IsRegular() { // there are pipes too, and reading one would wait forever
			continue
		}
		text, err := os.ReadFile(filepath.Join(folder, f.Name()))
		if err != nil {
			continue
		}
		has := map[string]string{}
		for line := range strings.Lines(string(text)) {
			name, value, _ := strings.Cut(strings.TrimSpace(line), "=")
			has[name] = value
		}
		if has["UID"] == strconv.Itoa(uid) && has["ACTIVE"] == "1" && has["REMOTE"] == "0" && has["SEAT"] != "" && strings.HasPrefix(has["CLASS"], "user") {
			return true
		}
	}
	return false
}

func isInGroup(uid int, name string) bool {
	g, err := user.LookupGroup(name)
	if err != nil {
		return false
	}
	u, err := user.LookupId(strconv.Itoa(uid))
	if err != nil {
		return false
	}
	list, err := u.GroupIds()
	return err == nil && slices.Contains(list, g.Gid)
}

func usualSocket() string { return "/run/placebo/service.sock" }
