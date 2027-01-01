package main

import (
	"errors"
	"net/netip"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"
)

// This only reads the table of the real computer.
func TestRoutesOfThisComputer(t *testing.T) {
	routes, err := newComputer().routes()
	if err != nil {
		t.Fatal(err)
	}
	for _, r := range routes {
		if r.Index == 0 || r.Name == "" {
			t.Errorf("%+v", r)
		}
	}
	// Another tunnel may be in front of the default route with more exact ones, we go past it.
	said, err := run("show State:/Network/Global/IPv4\n", scutil)
	if err != nil {
		t.Fatal(err)
	}
	if want := valuesOf(said, "PrimaryInterface"); len(want) > 0 && !strings.HasPrefix(want[0], "utun") && choose(routes, 0).Four.Name != want[0] {
		t.Errorf("the system uses %s and we %s", want[0], choose(routes, 0).Four.Name)
	}
}

const global = "<dictionary> {\n  SearchDomains : <array> {\n    0 : example.com\n  }\n  ServerAddresses : <array> {\n    0 : 192.168.1.1\n    1 : fe80::1%en0\n  }\n  __FLAGS__ : 6\n}\n"

func TestValuesOf(t *testing.T) {
	if got := valuesOf(global, "ServerAddresses"); !slices.Equal(got, []string{"192.168.1.1", "fe80::1%en0"}) {
		t.Error(got)
	}
	if got := valuesOf(global, "__FLAGS__"); !slices.Equal(got, []string{"6"}) {
		t.Error(got)
	}
	if got := valuesOf("  No such key\n", "ServerAddresses"); got != nil {
		t.Error(got)
	}
}

// settings plays the tools of macOS.
type settings struct {
	services map[string][]string // set by hand
	primary  string
	other    string // a VPN with DNS of its own
}

func (s *settings) run(input, name string, args ...string) (string, error) {
	switch {
	case name == networkSetup && args[0] == "-listallnetworkservices":
		out := "An asterisk (*) denotes that a network service is disabled.\n*Old Modem\n"
		for name := range s.services {
			out += name + "\n"
		}
		return out, nil
	case name == networkSetup && args[0] == "-getdnsservers":
		if list := s.services[args[1]]; len(list) > 0 {
			return strings.Join(list, "\n") + "\n", nil
		}
		return "There aren't any DNS Servers set on " + args[1] + ".\n", nil
	case name == networkSetup && args[0] == "-setdnsservers":
		if _, ok := s.services[args[1]]; !ok {
			return "", errors.New("no such service")
		}
		s.services[args[1]] = args[2:]
		if args[2] == "Empty" {
			s.services[args[1]] = nil
		}
	case name == scutil && strings.Contains(input, "Global/IPv4"):
		return "<dictionary> {\n  PrimaryInterface : en0\n  PrimaryService : 77\n}\n", nil
	case name == scutil && strings.Contains(input, "Global/DNS"):
		if s.other != "" {
			return "  ServerAddresses : <array> {\n    0 : " + s.other + "\n  }\n", nil
		}
		return "  ServerAddresses : <array> {\n    0 : " + strings.Join(s.services[s.primary], "\n    0 : ") + "\n  }\n", nil
	case name == scutil && strings.Contains(input, "State:/Network/Service/77/DNS"):
		return global, nil
	case name == scutil && input == "show Setup:/Network/Service/77\n":
		return "<dictionary> {\n  UserDefinedName : " + s.primary + "\n}\n", nil
	case name == scutil && strings.Contains(input, "Setup:/Network/Service/77/DNS") && len(s.services[s.primary]) > 0:
		return "  ServerAddresses : <array> {\n    0 : " + strings.Join(s.services[s.primary], "\n    0 : ") + "\n  }\n", nil
	}
	return "", nil
}

func TestServices(t *testing.T) {
	old := run
	defer func() { run = old }()
	s := &settings{services: map[string][]string{"Wi-Fi": nil, "USB 10/100 LAN": {"9.9.9.9", "2620:fe::fe"}}, primary: "Wi-Fi"}
	run = s.run
	path := filepath.Join(t.TempDir(), "changes.json")
	c := &computer{r: record{path: path}, resolv: filepath.Join(t.TempDir(), "resolv.conf")}
	online := place{Four: exit{Index: 1}}
	given := []netip.Addr{netip.MustParseAddr("192.168.1.1"), netip.MustParseAddr("fe80::1%en0")}
	if got := c.servers(online); !slices.Equal(got, given) {
		t.Error("before:", got)
	}
	for range 2 {
		if err := c.keep(online, true); err != nil {
			t.Fatal(err)
		}
	}
	for name, list := range s.services {
		if !slices.Equal(list, []string{"198.18.0.2"}) {
			t.Error(name, list)
		}
	}
	if got := c.servers(online); !slices.Equal(got, given) {
		t.Error("while it is on:", got)
	}
	s.primary = "USB 10/100 LAN"
	if got := c.servers(online); len(got) != 2 || got[0].String() != "9.9.9.9" {
		t.Error("set by hand:", got)
	}

	// A person has changed one while the tunnel was on, and an adapter is new. The file of the system shows it.
	s.services["USB 10/100 LAN"], s.services["Phone"] = []string{"8.8.4.4"}, nil
	_ = os.WriteFile(c.resolv, []byte("nameserver 8.8.4.4\n"), 0o644)
	c.again = time.Time{}
	if err := c.keep(online, false); err != nil {
		t.Fatal(err)
	}
	if !slices.Equal(s.services["Phone"], []string{"198.18.0.2"}) {
		t.Error("the new adapter was forgotten")
	}

	delete(s.services, "Phone") // unplugged
	after := &computer{r: record{path: path}}
	if err := after.putBack(); err != nil { // the next life
		t.Fatal(err)
	}
	if s.services["Wi-Fi"] != nil || !slices.Equal(s.services["USB 10/100 LAN"], []string{"8.8.4.4"}) {
		t.Error(s.services)
	}
	if _, err := os.Stat(path); err == nil {
		t.Error("the file with the changes is left")
	}
	s.other = "10.8.0.1"
	if err := c.keep(online, true); err == nil {
		t.Error("another VPN holds the DNS, and nobody says so")
	}
}

func TestLeadsPastTheTunnel(t *testing.T) {
	old := run
	defer func() { run = old }()
	var said []string
	run = func(_, name string, args ...string) (string, error) {
		said = append(said, strings.Join(args, " "))
		return "", nil
	}
	c := &computer{r: record{path: filepath.Join(t.TempDir(), "changes.json")}}
	has := func(what string, want ...string) {
		t.Helper()
		if !slices.Equal(said, want) {
			t.Errorf("%s: %q", what, said)
		}
		said = nil
	}
	p := place{Four: exit{Index: 5, Name: "en7", Gateway: "192.168.1.1"}, Six: exit{Index: 5, Name: "en7", Gateway: "fe80::1"}}
	for range 2 {
		if err := c.lead(p); err != nil {
			t.Fatal(err)
		}
	}
	has("new", "-n add -inet default 192.168.1.1 -ifscope en7", "-n add -inet6 default fe80::1%en7 -ifscope en7")
	p.Four.Gateway = "192.168.1.254"
	_ = c.lead(p)
	has("another router", "-n delete -inet default 192.168.1.1 -ifscope en7", "-n add -inet default 192.168.1.254 -ifscope en7")
	_ = c.lead(place{Four: exit{Index: 9, Name: "ppp0"}})
	has("no router", "-n add -inet default -interface ppp0 -ifscope ppp0")
	c.scoped = []scopedRoute{{"en8", "10.0.0.1", false}}
	_ = c.lead(place{Four: exit{Index: 8, Name: "en8", Gateway: "10.0.0.1"}})
	has("the system has one")
	if got := c.r.Scoped; len(got) != 3 || slices.ContainsFunc(got, func(r scopedRoute) bool { return r.Name == "en8" }) {
		t.Error(got)
	}
	if err := (&computer{r: record{path: c.r.path}}).putBack(); err != nil { // none of them is the main one of this computer
		t.Fatal(err)
	}
	has("after a move")
	if _, err := os.Stat(c.r.path); err == nil {
		t.Error("the file with the changes is left")
	}
}
