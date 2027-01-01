//go:build darwin || windows

package main

import (
	"bytes"
	"fmt"
	"io"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/only-ports/placebo-app/core"
)

// These tests change the network of the whole computer: routes, DNS, an interface that goes down. They are for a machine
// that is thrown away afterwards, see try-computer.sh. TestServeComputer of the core has to run beside
// them. Sites under example.net exist only behind the servers, the direct ones are in the real internet.

// directSites has the ones of the tests, and what the machine itself needs to go on telling GitHub how it is.
var directSites = []string{"example.com", "time.cloudflare.com", "stun.cloudflare.com", "github.com", "githubusercontent.com", "githubapp.com", "windows.net", "168.63.129.16"}

func onComputer(t *testing.T) string {
	t.Helper()
	folder := os.Getenv("PLACEBO_TRY")
	if folder == "" {
		t.Skip("only on a computer that nobody needs afterwards")
	}
	soon(t, "the servers", func() bool { _, err := os.Stat(filepath.Join(folder, "world", "ready")); return err == nil })
	t.Log("datagrams go out to", wayOut())
	t.Cleanup(func() { // what a failed test has left behind must not spoil the next one
		if t.Failed() {
			_ = newComputer().putBack()
		}
	})
	return folder
}

// soon is a wait for things that a whole system does.
func soon(t *testing.T, what string, is func() bool) { t.Helper(); within(t, 40*time.Second, what, is) }

func within(t *testing.T, limit time.Duration, what string, is func() bool) {
	t.Helper()
	for end := time.Now().Add(limit); !is(); time.Sleep(200 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("not in time: ", what)
		}
	}
}

func tool(t *testing.T, name string, args ...string) string {
	t.Helper()
	out, err := exec.Command(name, args...).CombinedOutput()
	if err != nil {
		t.Fatalf("%s %s: %v %s", name, strings.Join(args, " "), err, out)
	}
	return string(out)
}

// isBack waits until the network is as it was: a system takes an interface away a moment later.
func isBack(t *testing.T, when, before string) {
	t.Helper()
	now := ""
	for end := time.Now().Add(15 * time.Second); time.Now().Before(end); time.Sleep(500 * time.Millisecond) {
		if now = snapshot(t); now == before {
			return
		}
	}
	t.Errorf("%s:\n%s", when, difference(before, now))
}

func difference(before, now string) string {
	var out strings.Builder
	for line := range strings.Lines(before) {
		if !strings.Contains(now, line) {
			fmt.Fprint(&out, "- ", line)
		}
	}
	for line := range strings.Lines(now) {
		if !strings.Contains(before, line) {
			fmt.Fprint(&out, "+ ", line)
		}
	}
	return out.String()
}

// callOut exchanges a datagram with a server in the real internet: with one that tells the time, or with one that tells
// us our address. Some networks let only one of them through.
func callOut(way string) error {
	question := make([]byte, 48) // NTP
	question[0] = 4<<3 | 3
	isAnswer := func(b []byte) bool { return len(b) >= 48 && b[0]&7 == 4 }
	if strings.HasPrefix(way, "stun") {
		question = []byte{0, 1, 0, 0, 0x21, 0x12, 0xa4, 0x42, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12}
		isAnswer = func(b []byte) bool {
			return len(b) >= 20 && b[0] == 1 && b[1] == 1 && bytes.Equal(b[4:20], question[4:])
		}
	}
	c, err := net.Dial("udp", way)
	if err != nil {
		return err
	}
	defer c.Close()
	for range 3 {
		_ = c.SetDeadline(time.Now().Add(2 * time.Second))
		_, _ = c.Write(question)
		answer := make([]byte, 500)
		var n int
		if n, err = c.Read(answer); err == nil {
			if !isAnswer(answer[:n]) {
				return fmt.Errorf("a strange answer: %x", answer[:n])
			}
			return nil
		}
	}
	return err
}

// wayOut is what this network lets through without a tunnel.
var wayOut = sync.OnceValue(func() string {
	for _, way := range []string{"time.cloudflare.com:123", "stun.cloudflare.com:3478"} {
		if callOut(way) == nil {
			return way
		}
	}
	return ""
})

// look checks that ordinary programs see the world as they have to.
func look(t *testing.T, when string, hasManyAddresses bool) {
	t.Helper()
	if got := get("http://site.example.net/give/16"); got != "through through " {
		t.Errorf("%s: a site: %q", when, got)
	}
	if got := get("http://site.example.net:443/give/16"); got != "through through " {
		t.Errorf("%s: a site at the port of HTTPS: %q", when, got)
	}
	if hasManyAddresses {
		if got := get("http://203.0.113.7/give/8"); got != "through " {
			t.Errorf("%s: an address without a name: %q", when, got)
		}
	}
	if got := get("http://example.com/"); !strings.Contains(got, "Example Domain") {
		t.Errorf("%s: a direct site: %.200q", when, got)
	}
	if wayOut() == "" {
		t.Errorf("%s: this network lets no datagrams out even without a tunnel", when)
	} else if err := callOut(wayOut()); err != nil {
		t.Errorf("%s: direct UDP: %v", when, err)
	}
	if said := find(t, "hidden.example.net"); !strings.Contains(said, "198.1") {
		t.Errorf("%s: DNS: %s", when, said)
	}
	c, err := net.Dial("udp", "call.example.net:7000")
	if err != nil {
		t.Errorf("%s: UDP: %v", when, err)
		return
	}
	defer c.Close()
	_ = c.SetDeadline(time.Now().Add(5 * time.Second))
	_, _ = io.WriteString(c, "a call")
	b := make([]byte, 100)
	if n, err := c.Read(b); string(b[:n]) != "a call" {
		t.Errorf("%s: UDP: %q %v", when, b[:n], err)
	}
	for to, isInside := range map[string]bool{"1.1.1.1": true, "203.0.113.7": true, "192.168.250.1": false, "10.250.2.3": false} {
		if out := wayTo(t, to); isOurs(out) != isInside {
			t.Errorf("%s: the way to %s: %s", when, to, out)
		}
	}
}

func TestTryProtocols(t *testing.T) {
	folder := onComputer(t)
	before := snapshot(t)
	t.Log("before:\n" + before)
	end := capture(t)
	for _, kind := range []string{"placebo", "vless", "xhttp", "amneziawg"} {
		t.Run(kind, func(t *testing.T) {
			p := startProgram(t, folder)
			link, err := os.ReadFile(filepath.Join(folder, "world", kind))
			if err != nil {
				t.Fatal(err)
			}
			p.connect(string(link))
			if kind == "placebo" {
				t.Log("what has changed:\n" + difference(before, snapshot(t)))
			}
			look(t, kind, kind != "amneziawg") // behind that server is a network of its own with one address
			const size = 50 << 20
			start := time.Now()
			out, err := exec.Command("curl", "-s", "-m", "60", fmt.Sprintf("http://big.example.net/give/%d", size)).Output()
			if err != nil || len(out) != size {
				t.Error("a large download:", len(out), err)
			}
			t.Logf("50 MB at %.0f Mbit/s", size*8/time.Since(start).Seconds()/1e6)
			if s := p.status(); s.In < size {
				t.Error("counted", s.In, "for one download")
			}
			p.ask("stop", nil, nil)
			isBack(t, "after stop", before)
			if got := get("http://example.com/"); !strings.Contains(got, "Example Domain") {
				t.Errorf("after stop: %.200q", got)
			}
			p.connect(string(link)) // again in the same service
			if got := get("http://site.example.net/give/8"); got != "through " {
				t.Errorf("the second time: %q", got)
			}
			p.ask("stop", nil, nil)
			isBack(t, "after the second time", before)
		})
	}
	seen := end()
	isSeen := false
	for line := range strings.Lines(seen) {
		isSeen = isSeen || strings.Contains(line, " > ") && strings.Contains(line, "example.com")
	}
	if !isSeen {
		t.Errorf("the capture has not even our own question: %.2000s", seen)
	}
	for line := range strings.Lines(seen) { // the questions to us are seen at our own interface
		if strings.Contains(line, " > ") && (strings.Contains(line, "example.net") || strings.Contains(line, "203.0.113.7")) && !strings.Contains(line, "198.18.0.") {
			t.Error("past the tunnel: ", line)
		}
	}
}

func TestTryCrash(t *testing.T) {
	folder := onComputer(t)
	before := snapshot(t)
	p := startProgram(t, folder)
	p.connect(placeboLink(t, folder))
	_ = p.Process.Kill()
	_, _ = p.Process.Wait()
	time.Sleep(3 * time.Second)
	now := snapshot(t)
	t.Log("after the crash:\n" + difference(before, now))
	if now == before || !strings.Contains(now, "changes.json") {
		t.Error("there is nothing to repair")
	}
	p = startProgram(t, folder)
	isBack(t, "after the next start", before)
	if got := get("http://example.com/"); !strings.Contains(got, "Example Domain") {
		t.Errorf("after the next start: %.200q", got)
	}
	p.connect(placeboLink(t, folder))
	look(t, "after a crash", true)
	p.ask("stop", nil, nil)
	isBack(t, "after stop", before)
}

// No server works: nothing may go past the tunnel.
func TestTryWithoutServer(t *testing.T) {
	folder := onComputer(t)
	p := startProgram(t, folder)
	p.connect(placeboLink(t, folder))
	p.ask("set", map[string]any{"settings": core.Settings{Servers: []core.Server{{ID: "b", Text: "vless://8a9f7a4e-2d5c-4b11-9a55-0d7c1f0c2f11@127.0.0.1:9?security=tls&type=tcp&sni=example.org"}},
		Chosen: "b", Sites: directSites[3:]}}, nil)
	p.waitFor(core.Waiting)
	if got := get("http://example.com/"); !strings.HasPrefix(got, "failed") {
		t.Errorf("a site that is not direct any more: %.200q", got)
	}
	if got := get("http://1.1.1.1/"); !strings.HasPrefix(got, "failed") {
		t.Errorf("an address: %.200q", got)
	}
	p.ask("stop", nil, nil)
}

func TestTryInstall(t *testing.T) {
	folder := onComputer(t)
	before := snapshot(t)
	file := filepath.Join(folder, programFile)
	tool(t, file, "install")
	defer func() { _ = exec.Command(file, "uninstall").Run() }()
	p := &program{t: t}
	p.connect(placeboLink(t, folder))
	look(t, "after the installation", true)
	killService(t)
	soon(t, "the system starts it again", func() bool { v, err := askVersion(usualSocket()); return err == nil && v == "try" })
	if s := p.status(); s.Phase != core.Off {
		t.Errorf("after a crash: %+v", s)
	}
	if got := get("http://example.com/"); !strings.Contains(got, "Example Domain") {
		t.Errorf("after a crash: %.200q", got)
	}
	p.connect(placeboLink(t, folder))
	tool(t, file, "install") // over the one that runs
	if s := p.status(); s.Phase != core.Off {
		t.Errorf("the old one still runs: %+v", s)
	}
	p.connect(placeboLink(t, folder))
	look(t, "after an update", true)
	tool(t, file, "uninstall")
	isBack(t, "after uninstall", before)
	if left := leftovers(); left != "" {
		t.Error("after uninstall there is still", left)
	}
	if got := get("http://example.com/"); !strings.Contains(got, "Example Domain") {
		t.Errorf("after uninstall: %.200q", got)
	}
	tool(t, file, "uninstall") // there is nothing any more
}

// The last one, because nobody knows how the machine takes it.
func TestTryZMoves(t *testing.T) {
	folder := onComputer(t)
	p := startProgram(t, folder)
	p.connect(placeboLink(t, folder))
	up := unplug(t)
	p.waitFor(core.NoNetwork)
	up()
	// macOS goes on with the old address at first, and after some seconds it loses the network once more to ask for a new
	// one. The tunnel has to get over that too.
	calm := time.Now()
	within(t, 2*time.Minute, "direct sites work and go on working", func() bool {
		if p.status().Phase != core.Connected || !strings.Contains(get("http://example.com/"), "Example Domain") {
			calm = time.Now()
		}
		return time.Since(calm) > 15*time.Second
	})
	look(t, "after the network came back", true)
	p.ask("stop", nil, nil)
}
