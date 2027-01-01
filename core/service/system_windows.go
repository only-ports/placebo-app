package main

import (
	"encoding/binary"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/tun"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
	"golang.org/x/sys/windows/svc"
	"golang.zx2c4.com/wireguard/windows/tunnel/winipcfg"
)

// computer runs Windows. Its tunnel needs wintun.dll next to the program.
type computer struct {
	r    record
	luid winipcfg.LUID
}

func newComputer() *computer {
	return &computer{r: record{path: filepath.Join(dataFolder(), "changes.json")}}
}

// dataFolder comes from the system and not from the environment, which a user can change.
func dataFolder() string {
	path, err := windows.KnownFolderPath(windows.FOLDERID_ProgramData, windows.KF_FLAG_DEFAULT)
	if err != nil {
		path = `C:\ProgramData`
	}
	return filepath.Join(path, "Placebo")
}

func usualSocket() string { return filepath.Join(dataFolder(), "service.sock") }

func (c *computer) mayTunnel() bool { return windows.GetCurrentProcessToken().IsElevated() }

func (c *computer) routes() (out []route, err error) {
	for _, family := range []winipcfg.AddressFamily{windows.AF_INET, windows.AF_INET6} {
		list, err := winipcfg.GetIPForwardTable2(family)
		if err != nil {
			return nil, err
		}
		for _, r := range list {
			if r.DestinationPrefix.PrefixLength != 0 || r.InterfaceLUID == c.luid {
				continue
			}
			link, err := r.InterfaceLUID.Interface()
			if err != nil || link.OperStatus != winipcfg.IfOperStatusUp {
				continue
			}
			settings, err := r.InterfaceLUID.IPInterface(family)
			if err != nil {
				continue
			}
			out = append(out, route{Index: int(r.InterfaceIndex), Name: link.Alias(), Gateway: r.NextHop.Addr().String(),
				Is6: family == windows.AF_INET6, Metric: int(r.Metric) + int(settings.Metric)})
		}
	}
	return out, nil
}

// tie leads a socket to an interface. For IPv4 the number goes like an address, the first byte first.
func tie(fd uintptr, to exit, is6 bool) error {
	const unicastInterface = 31 // IP_UNICAST_IF and IPV6_UNICAST_IF
	if is6 {
		return windows.SetsockoptInt(windows.Handle(fd), windows.IPPROTO_IPV6, unicastInterface, to.Index)
	}
	index := binary.NativeEndian.Uint32(binary.BigEndian.AppendUint32(nil, uint32(to.Index)))
	return windows.SetsockoptInt(windows.Handle(fd), windows.IPPROTO_IP, unicastInterface, int(index))
}

// interfaceID is always the same, so that Windows does not count a new network after every start.
var interfaceID = windows.GUID{Data1: 0x6e1c9b52, Data2: 0x3f0d, Data3: 0x4c8a, Data4: [8]byte{0x9a, 0x41, 0x5d, 0x07, 0xe2, 0xb8, 0x16, 0xc3}}

func (c *computer) open() (tun.Device, int, error) {
	tun.WintunTunnelType = "Placebo"
	d, err := tun.CreateTUNWithRequestedGUID("Placebo", &interfaceID, wanted.mtu)
	if err != nil {
		return nil, 0, err
	}
	c.luid = winipcfg.LUID(d.(*tun.NativeTun).LUID())
	link, err := c.luid.Interface()
	if err != nil {
		d.Close()
		return nil, 0, err
	}
	return d, int(link.InterfaceIndex), nil
}

func (c *computer) setUp(place) error {
	for _, kind := range []struct {
		family winipcfg.AddressFamily
		is6    bool
		next   netip.Addr
	}{{windows.AF_INET, false, netip.IPv4Unspecified()}, {windows.AF_INET6, true, netip.IPv6Unspecified()}} {
		err := c.setUpFamily(kind.family, kind.is6, kind.next)
		if kind.is6 && errors.Is(err, windows.ERROR_NOT_FOUND) {
			continue // IPv6 is switched off in this system, so nothing can go past us by it
		}
		if err != nil {
			return err
		}
	}
	return nil
}

func (c *computer) setUpFamily(family winipcfg.AddressFamily, is6 bool, next netip.Addr) error {
	settings, err := c.luid.IPInterface(family)
	for range 50 { // it appears a moment after the interface
		if !errors.Is(err, windows.ERROR_NOT_FOUND) {
			break
		}
		time.Sleep(100 * time.Millisecond)
		settings, err = c.luid.IPInterface(family)
	}
	if err != nil {
		return fmt.Errorf("interface: %w", err)
	}
	settings.RouterDiscoveryBehavior = winipcfg.RouterDiscoveryDisabled
	settings.DadTransmits = 0
	settings.ManagedAddressConfigurationSupported, settings.OtherStatefulConfigurationSupported = false, false
	settings.NLMTU = uint32(wanted.mtu)
	settings.UseAutomaticMetric, settings.Metric = false, 0 // programs ask the DNS of the interface with the lowest first
	if err := settings.Set(); err != nil {
		return fmt.Errorf("interface: %w", err)
	}
	// The interface is new, so there is nothing of others to remove first. Windows makes routes of its own for every
	// address a moment later, and removing them at that time fails.
	for _, a := range wanted.addresses {
		if a.Addr().Is6() != is6 {
			continue
		}
		if err := c.luid.AddIPAddress(a); err != nil {
			return fmt.Errorf("address %s: %w", a, err)
		}
	}
	for _, p := range without(everything, local) {
		if p.Addr().Is6() != is6 {
			continue
		}
		if err := c.luid.AddRoute(p, next, 0); err != nil && !errors.Is(err, windows.ERROR_OBJECT_ALREADY_EXISTS) {
			return fmt.Errorf("route %s: %w", p, err)
		}
	}
	return nil
}

// Windows asks the DNS servers of all interfaces at the same time, so it is not enough to give ours to the tunnel: the
// router at home would hear every name too. A rule of the name resolution policy leads every name to us. It is in the
// registry and stays there after a crash, always under the same key.

const (
	rules   = `SYSTEM\CurrentControlSet\Services\Dnscache\Parameters\DnsPolicyConfig`
	ourRule = rules + `\{b7a1f0c4-52d9-4f0e-8a63-1c9e7d2f4b58}`
)

func (c *computer) keep(_ place, hasMoved bool) error {
	if !hasMoved {
		return nil
	}
	if err := c.luid.SetDNS(windows.AF_INET, []netip.Addr{wanted.dns}, nil); err != nil {
		return fmt.Errorf("DNS: %w", err)
	}
	c.r.Rule = true
	if err := c.r.save(); err != nil {
		return err
	}
	key, _, err := registry.CreateKey(registry.LOCAL_MACHINE, ourRule, registry.SET_VALUE)
	if err != nil {
		return fmt.Errorf("rule for DNS: %w", err)
	}
	defer key.Close()
	const byServers = 8 // the rule has nothing but servers
	if err := errors.Join(key.SetDWordValue("Version", 1), key.SetStringsValue("Name", []string{"."}), key.SetStringValue("GenericDNSServers", wanted.dns.String()),
		key.SetDWordValue("ConfigOptions", byServers)); err != nil {
		return fmt.Errorf("rule for DNS: %w", err)
	}
	forgetNames()
	return nil
}

// forgetNames makes the DNS client read its rules again and forget the old answers.
func forgetNames() {
	if s, err := openService("Dnscache", windows.SERVICE_PAUSE_CONTINUE); err == nil {
		_, _ = s.Control(svc.ParamChange)
		s.Close()
	}
	_, _, _ = windows.NewLazySystemDLL("dnsapi.dll").NewProc("DnsFlushResolverCache").Call()
}

func (c *computer) putBack() error {
	if err := registry.DeleteKey(registry.LOCAL_MACHINE, ourRule); err != nil && !errors.Is(err, registry.ErrNotExist) {
		return fmt.Errorf("rule for DNS: %w", err)
	}
	if err := c.r.load(); err != nil || !c.r.Rule {
		return err
	}
	forgetNames()
	c.r.Rule = false
	return c.r.save()
}

func (c *computer) servers(p place) []netip.Addr {
	var list []string
	adapters, _ := winipcfg.GetAdaptersAddresses(windows.AF_UNSPEC, winipcfg.GAAFlagDefault)
	for _, a := range adapters {
		if index := int(a.IfIndex); index == 0 || index != p.Four.Index && index != p.Six.Index {
			continue
		}
		for s := a.FirstDNSServerAddress; s != nil; s = s.Next {
			if ip, ok := netip.AddrFromSlice(s.Address.IP()); ok {
				list = append(list, ip.String())
			}
		}
	}
	return usable(list)
}

// Who may talk to the service of the whole system is decided by Windows itself: a socket is a file, and connecting
// needs the right to write into it. Only administrators, the system, and people with a session at this computer have it.
// A session over the network has no mark INTERACTIVE, a service neither, and a remote desktop has one more mark and is
// refused by it. Nobody else may write in the folder, so the socket can not be replaced.
const (
	folderRights = `O:BAD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;;0x1200a9;;;IU)`
	socketRights = `D:P(D;;FA;;;S-1-5-14)(A;;FA;;;SY)(A;;FA;;;BA)(A;;0x12019f;;;IU)`
	ownRights    = `D:P(A;;FA;;;SY)(A;;FA;;;BA)(A;;FA;;;OW)`
)

func setRights(path, rights string) error {
	d, err := windows.SecurityDescriptorFromString(rights)
	if err != nil {
		return err
	}
	what := windows.SECURITY_INFORMATION(windows.DACL_SECURITY_INFORMATION | windows.PROTECTED_DACL_SECURITY_INFORMATION)
	owner, _, err := d.Owner()
	if err != nil {
		return err
	}
	if owner != nil {
		what |= windows.OWNER_SECURITY_INFORMATION
	}
	list, _, err := d.DACL()
	if err != nil {
		return err
	}
	return windows.SetNamedSecurityInfo(path, windows.SE_FILE_OBJECT, what, owner, nil, list, nil)
}

const longestPath = 107 // of a socket

func listen(path string, isShared bool) (net.Listener, error) {
	if len(path) > longestPath {
		return nil, fmt.Errorf("the path of the socket is longer than %d bytes", longestPath)
	}
	folder := filepath.Dir(path)
	if err := os.MkdirAll(folder, 0o700); err != nil {
		return nil, err
	}
	if isShared {
		// Everybody may make folders in ProgramData, so it may be there already and lead somewhere else.
		if info, err := os.Lstat(folder); err != nil || info.Mode().Type() != os.ModeDir {
			return nil, fmt.Errorf("%s is not a folder", folder)
		}
		if err := setRights(folder, folderRights); err != nil {
			return nil, err
		}
	}
	if c, err := net.DialTimeout("unix", path, time.Second); err == nil {
		c.Close()
		return nil, errors.New("another one already waits at " + path)
	}
	_ = os.Remove(path) // of one that was killed
	ln, err := net.Listen("unix", path)
	if err != nil {
		return nil, err
	}
	rights := ownRights
	if isShared {
		rights = socketRights
	}
	if err := setRights(path, rights); err != nil {
		ln.Close()
		return nil, err
	}
	return ln, nil
}
