package main

import (
	"errors"
	"net/netip"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

func TestServersOfResolved(t *testing.T) {
	const said = "Global: 9.9.9.9#dns.example.com\nLink 2 (eth0): 192.168.1.1 fe80::1%2\nLink 3 (wlan0):\nLink 9 (placebo): 198.18.0.2\n"
	for name, want := range map[string]string{"eth0": "192.168.1.1 fe80::1%2", "wlan0": "9.9.9.9#dns.example.com", "": "9.9.9.9#dns.example.com"} {
		if got := strings.Join(serversOfResolved(said, name, name), " "); got != want {
			t.Errorf("%q: %q", name, got)
		}
	}
}

// fake is a computer whose files are in a folder and whose tools only write down what they were asked.
func fake(t *testing.T, said func(line string) (string, error)) (*computer, *[]string) {
	c, lines := newComputer(), &[]string{}
	c.root = t.TempDir()
	c.r.path, c.resolv.path = c.path("changes.json"), c.path("resolv.conf")
	old := run
	t.Cleanup(func() { run = old })
	run = func(_, name string, args ...string) (string, error) {
		line := strings.Join(append([]string{name}, args...), " ")
		*lines = append(*lines, line)
		return said(line)
	}
	return c, lines
}

func put(t *testing.T, path, text string) {
	t.Helper()
	if err := errors.Join(os.MkdirAll(filepath.Dir(path), 0o755), os.WriteFile(path, []byte(text), 0o644)); err != nil {
		t.Fatal(err)
	}
}

func TestResolved(t *testing.T) {
	var broken string
	c, lines := fake(t, func(line string) (string, error) {
		if line == "resolvectl dns" {
			return "Global:\nLink 2 (eth0): 192.168.1.1\n", nil
		}
		if broken != "" && strings.Contains(line, broken) {
			return "", errors.New(broken)
		}
		return "", nil
	})
	const stub = "nameserver 127.0.0.53\noptions edns0\n"
	put(t, c.resolv.path, stub)
	_ = os.MkdirAll(c.path("run/systemd/resolve"), 0o755)
	p := place{Four: exit{Index: 2, Name: "eth0"}}
	if got := c.servers(p); !slices.Equal(got, []netip.Addr{netip.MustParseAddr("192.168.1.1")}) {
		t.Error(got)
	}
	*lines = nil
	if err := c.keep(p, true); err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"resolvectl dns placebo 198.18.0.2", "resolvectl domain placebo ~.", "resolvectl default-route placebo yes"} {
		if !slices.Contains(*lines, want) {
			t.Error("not asked:", want)
		}
	}
	*lines = nil
	if err := c.keep(p, false); err != nil || len(*lines) != 0 {
		t.Error(*lines, err)
	}
	if text, _ := os.ReadFile(c.resolv.path); string(text) != stub {
		t.Errorf("the file was changed: %q", text)
	}
	broken = "domain" // without it names would go to the router
	if err := c.keep(p, true); err == nil {
		t.Error("the failure is hidden")
	}
	put(t, c.resolv.path, "nameserver 192.168.1.1\n") // programs do not ask resolved
	if err := c.keep(p, true); err != nil {
		t.Error(err)
	}
	if f, _ := c.resolv.now(); !f.isOurs() {
		t.Error("the file is not ours")
	}
	if err := c.putBack(); err != nil {
		t.Fatal(err)
	}
	if text, _ := os.ReadFile(c.resolv.path); string(text) != "nameserver 192.168.1.1\n" {
		t.Errorf("%q", text)
	}
}

func TestReversePath(t *testing.T) {
	c, _ := fake(t, func(string) (string, error) { return "", nil })
	put(t, c.resolv.path, "nameserver 192.168.1.1\n")
	filter := func(name string) string { return c.path("proc/sys/net/ipv4/conf/" + name + "/rp_filter") }
	for _, x := range []struct{ all, own, want string }{{"0", "0", "0"}, {"1", "0", "2"}, {"0", "1", "2"}, {"2", "1", "1"}, {"0", "2", "2"}} {
		put(t, filter("all"), x.all+"\n")
		put(t, filter("eth0"), x.own+"\n")
		read := func() string { b, _ := os.ReadFile(filter("eth0")); return strings.TrimSpace(string(b)) }
		for range 2 {
			if err := c.keep(place{Four: exit{Index: 2, Name: "eth0"}}, true); err != nil {
				t.Fatal(err)
			}
		}
		if read() != x.want {
			t.Errorf("%+v: %s", x, read())
		}
		if err := (&computer{r: record{path: c.r.path}, resolv: resolv{c.resolv.path, &record{}}, root: c.root}).putBack(); err != nil { // the next life
			t.Fatal(err)
		}
		if read() != x.own {
			t.Errorf("%+v: %s came back", x, read())
		}
		_ = c.r.load()
	}
}

func TestSitsHere(t *testing.T) {
	const here = "UID=1000\nACTIVE=1\nREMOTE=0\nSEAT=seat0\nCLASS=user\n"
	for text, want := range map[string]bool{
		here: true, strings.Replace(here, "REMOTE=0", "REMOTE=1", 1): false, strings.Replace(here, "ACTIVE=1", "ACTIVE=0", 1): false, strings.Replace(here, "SEAT=seat0\n", "", 1): false,
		strings.Replace(here, "=user", "=greeter", 1): false, strings.Replace(here, "1000", "1001", 1): false, strings.Replace(here, "=user", "=user-early", 1): true, "": false,
	} {
		folder := t.TempDir()
		put(t, filepath.Join(folder, "3"), text)
		if sitsHere(folder, 1000) != want {
			t.Errorf("%q", text)
		}
	}
	if sitsHere("/nowhere", 1000) {
		t.Error("without logind")
	}
}
