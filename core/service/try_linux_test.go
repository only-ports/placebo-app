package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"syscall"
	"testing"
	"time"

	"github.com/only-ports/placebo-app/core"
)

// These tests change the network, so they are only for the container that try.sh makes.

const router, servers = "198.51.100.2", "203.0.113.50"

func inContainer(t *testing.T) string {
	t.Helper()
	folder := os.Getenv("PLACEBO_TRY")
	if folder == "" {
		t.Skip("only in the container of try.sh")
	}
	if os.Getenv("PLACEBO_SYSTEMD") != "" && !strings.Contains(t.Name(), "Install") {
		t.Skip("not in the container with systemd")
	}
	wait(t, "the servers", func() bool { _, err := os.Stat(folder + "/world/ready"); return err == nil })
	shell(t, "ip route replace default via "+router)
	shell(t, "printf 'nameserver "+servers+"\\noptions timeout:2\\n' > /etc/resolv.conf")
	return folder
}

func shell(t *testing.T, line string) string {
	t.Helper()
	out, err := exec.Command("sh", "-c", line).CombinedOutput()
	if err != nil {
		t.Fatalf("%s: %v %s", line, err, out)
	}
	return string(out)
}

// snapshot is everything about the network that the service could have changed.
func snapshot(t *testing.T) string {
	return shell(t, "ip address | grep -v valid_lft; ip route show table all | sort; ip -6 route show table all | sort; ip rule; ls -l /etc/resolv.conf | cut -c1-10; cat /etc/resolv.conf; "+
		"grep . /proc/sys/net/ipv4/conf/*/rp_filter; ls /var/lib/placebo 2>/dev/null || true")
}

// program is the service as it is on a computer.
type program struct {
	*exec.Cmd
	t *testing.T
}

func startProgram(t *testing.T, folder string) *program {
	t.Helper()
	p := &program{exec.Command(folder+"/placebo-service", "run"), t}
	p.Stderr = t.Output()
	if err := p.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = p.Process.Kill(); _, _ = p.Process.Wait() })
	wait(t, "the service", func() bool { v, err := askVersion(usualSocket()); return err == nil && v == "try" })
	return p
}

func (p *program) ask(method string, args any, out any) {
	p.t.Helper()
	data, _ := json.Marshal(map[string]any{"method": method, "args": args})
	answer := send(p.t, usualSocket(), string(data)+"\n")
	if out == nil && answer != "{}" {
		p.t.Fatal(method, answer)
	}
	if out != nil && json.Unmarshal([]byte(answer), out) != nil {
		p.t.Fatal(method, answer)
	}
}

func (p *program) status() (s core.Status) {
	p.t.Helper()
	p.ask("status", map[string]int{"seen": -1}, &s)
	return s
}

func (p *program) waitFor(phase core.Phase) {
	p.t.Helper()
	for end := time.Now().Add(40 * time.Second); p.status().Phase != phase; time.Sleep(50 * time.Millisecond) {
		if time.Now().After(end) {
			var journal any
			p.ask("journal", nil, &journal)
			p.t.Fatalf("not %s: %+v %v", phase, p.status(), journal)
		}
	}
}

func (p *program) connect(server string) {
	p.t.Helper()
	p.ask("set", map[string]any{"settings": core.Settings{Servers: []core.Server{{ID: "a", Text: server}}, Chosen: "a", Sites: []string{"direct.example.com"}}}, nil)
	p.ask("start", nil, nil)
	p.waitFor(core.Connected)
}

func (p *program) end(how os.Signal) {
	p.t.Helper()
	_ = p.Process.Signal(how)
	if _, err := p.Process.Wait(); err != nil {
		p.t.Fatal(err)
	}
}

func (p *program) memory() string {
	data, _ := os.ReadFile(fmt.Sprintf("/proc/%d/status", p.Process.Pid))
	var out []string
	for line := range strings.Lines(string(data)) {
		if name, value, _ := strings.Cut(line, ":"); slices.Contains([]string{"VmHWM", "VmRSS", "RssAnon"}, name) {
			var kb int
			_, _ = fmt.Sscan(value, &kb)
			out = append(out, fmt.Sprintf("%s %.1f MB", name, float64(kb)/1024))
		}
	}
	return strings.Join(out, ", ")
}

func get(address string) string {
	c := exec.Command("wget", "-q", "-T", "5", "-O", "-", address)
	if c.Err != nil {
		c = exec.Command("curl", "-s", "-m", "5", address)
	}
	out, err := c.Output()
	if err != nil {
		return "failed: " + err.Error()
	}
	return string(out)
}

func leaks(t *testing.T, folder string) int {
	data, err := os.ReadFile(folder + "/world/leaked")
	if err != nil {
		t.Fatal(err)
	}
	return strings.Count(string(data), "\n")
}

// look checks that ordinary programs see the world as they have to.
func (p *program) look(folder string) {
	t := p.t
	t.Helper()
	if got := get("http://site.example.com/give/16"); got != "through through " {
		t.Errorf("a site: %q", got)
	}
	if got := get("http://site.example.com:443/give/16"); got != "through through " {
		t.Errorf("a site at the port of HTTPS: %q", got)
	}
	if got := get("http://direct.example.com/"); !strings.HasPrefix(got, "past 198.51.100.3:") {
		t.Errorf("a direct site: %q", got)
	}
	if !strings.Contains(t.Name(), "amneziawg") { // behind that server is a network of its own with one address
		if got := get("http://203.0.113.7/give/8"); got != "through " {
			t.Errorf("an address without a name: %q", got)
		}
	}
	if out := shell(t, "nslookup -type=a hidden.example.com"); !strings.Contains(out, "198.1") || strings.Contains(out, servers) {
		t.Error("DNS:", out)
	}
	ours := net.Resolver{PreferGo: true, Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
		return new(net.Dialer).DialContext(ctx, network, "198.18.0.2:53") // the one in Go remembers the old file for a while
	}}
	ips, err := ours.LookupHost(t.Context(), "call.example.com")
	if err != nil {
		t.Fatal(err)
	}
	c, err := net.Dial("udp", ips[0]+":7000")
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	_ = c.SetDeadline(time.Now().Add(5 * time.Second))
	_, _ = io.WriteString(c, "a call")
	b := make([]byte, 100)
	if n, err := c.Read(b); string(b[:n]) != "a call" {
		t.Errorf("UDP: %q %v", b[:n], err)
	}
	for to, want := range map[string]string{"1.1.1.1": "placebo", servers: "placebo", "2001:db8::1": "placebo", "198.51.100.200": "eth0", "192.168.50.1": "eth0", "10.1.2.3": "eth0"} {
		if out := shell(t, "ip route get "+to); !strings.Contains(out, "dev "+want) {
			t.Error("the route to", to, "is", out)
		}
	}
	for _, s := range p.status().Sites { // our own connections must not come back to us
		if s.Name == "server.example.com" || s.Name == servers {
			t.Error("a loop:", s)
		}
	}
	asked, _ := os.ReadFile(folder + "/world/asked")
	for _, name := range []string{"site.", "hidden."} {
		if strings.Contains(string(asked), name) {
			t.Error("the DNS server of the network was asked for", name)
		}
	}
}

func TestTryProtocols(t *testing.T) {
	folder := inContainer(t)
	before := snapshot(t)
	for _, kind := range []string{"placebo", "vless", "xhttp", "amneziawg"} {
		t.Run(kind, func(t *testing.T) {
			p := startProgram(t, folder)
			link, err := os.ReadFile(folder + "/world/" + kind)
			if err != nil {
				t.Fatal(err)
			}
			t.Log("idle:", p.memory())
			p.connect(string(link))
			time.Sleep(2 * time.Second)
			t.Log("connected:", p.memory())
			p.look(folder)
			const size = 200 << 20
			start := time.Now()
			if n := strings.TrimSpace(shell(t, fmt.Sprintf("wget -q -O - http://big.example.com/give/%d | wc -c", size))); n != fmt.Sprint(size) {
				t.Error("a large download:", n)
			}
			t.Logf("after 200 MB at %.0f Mbit/s: %s", size*8/time.Since(start).Seconds()/1e6, p.memory())
			time.Sleep(10 * time.Second)
			t.Log("10 seconds later:", p.memory())
			if s := p.status(); s.In < size || s.In > size*11/10 {
				t.Error("counted", s.In, "for one download")
			}
			p.ask("stop", nil, nil)
			if now := snapshot(t); now != before {
				t.Errorf("after stop:\n%s\nbefore:\n%s", now, before)
			}
			p.connect(string(link)) // again in the same service
			if got := get("http://site.example.com/give/8"); got != "through " {
				t.Errorf("the second time: %q", got)
			}
			p.end(syscall.SIGTERM)
			if now := snapshot(t); now != before {
				t.Errorf("after the end of the service:\n%s\nbefore:\n%s", now, before)
			}
		})
	}
	if n := leaks(t, folder); n != 1 {
		data, _ := os.ReadFile(folder + "/world/leaked")
		t.Errorf("%d packets went past the tunnel: %.500s", n-1, data)
	}
}

func placeboLink(t *testing.T, folder string) string {
	link, err := os.ReadFile(folder + "/world/placebo")
	if err != nil {
		t.Fatal(err)
	}
	return string(link)
}

func TestTryCrash(t *testing.T) {
	folder := inContainer(t)
	shell(t, "echo 1 > /proc/sys/net/ipv4/conf/all/rp_filter; echo 1 > /proc/sys/net/ipv4/conf/eth0/rp_filter") // the strict filter, as some systems have it
	defer shell(t, "echo 0 > /proc/sys/net/ipv4/conf/all/rp_filter; echo 0 > /proc/sys/net/ipv4/conf/eth0/rp_filter")
	before := snapshot(t)
	p := startProgram(t, folder)
	p.connect(placeboLink(t, folder))
	p.look(folder)
	p.end(syscall.SIGKILL)
	if now := snapshot(t); now == before || !strings.Contains(now, "changes.json") {
		t.Error("there is nothing to repair:", now)
	} else if strings.Contains(now, "placebo:") || strings.Contains(now, "dev placebo") {
		t.Error("the interface is left:", now)
	} else {
		t.Logf("after kill -9:\n%s", now)
	}
	p = startProgram(t, folder)
	if now := snapshot(t); now != before {
		t.Errorf("after the next start:\n%s\nbefore:\n%s", now, before)
	}
	p.connect(placeboLink(t, folder))
	p.look(folder)
	p.ask("stop", nil, nil)
	if now := snapshot(t); now != before {
		t.Errorf("after stop:\n%s\nbefore:\n%s", now, before)
	}
}

func TestTryMoves(t *testing.T) {
	folder := inContainer(t)
	p := startProgram(t, folder)
	p.connect(placeboLink(t, folder))
	p.look(folder)
	was := leaks(t, folder)

	shell(t, "ip link set eth0 down")
	p.waitFor(core.NoNetwork)
	if got := get("http://site.example.com/give/8"); !strings.HasPrefix(got, "failed") {
		t.Errorf("without a network: %q", got)
	}
	shell(t, "ip link set eth0 up; ip route add default via "+router)
	p.waitFor(core.Connected)
	p.look(folder)

	shell(t, "ip address del 198.51.100.3/24 dev eth0; ip address add 198.51.100.77/24 dev eth0; ip route replace default via "+router) // another lease
	defer shell(t, "ip address del 198.51.100.77/24 dev eth0; ip address add 198.51.100.3/24 dev eth0; ip route replace default via "+router)
	shell(t, "printf 'nameserver "+servers+"\\n# a new lease\\n' > /etc/resolv.conf") // and the DHCP client writes its file
	wait(t, "DNS comes back to us", func() bool { return strings.Contains(shell(t, "cat /etc/resolv.conf"), "198.18.0.2") })
	wait(t, "a direct site from the new address", func() bool { return strings.HasPrefix(get("http://direct.example.com/"), "past 198.51.100.77:") })
	if got := get("http://site.example.com/give/8"); got != "through " {
		t.Errorf("a site from the new address: %q", got)
	}

	// No server works: nothing may go past the tunnel, and nothing may ask the DNS of the network.
	p.ask("set", map[string]any{"settings": core.Settings{Servers: []core.Server{{ID: "b", Text: strings.Replace(placeboLink(t, folder), "server.example.com:", "server.example.com:1", 1)}}, Chosen: "b"}}, nil)
	p.waitFor(core.Waiting)
	if got := get("http://site.example.com/give/8"); !strings.HasPrefix(got, "failed") {
		t.Errorf("without a server: %q", got)
	}
	if now := leaks(t, folder); now != was {
		t.Error("packets went past the tunnel:", now-was)
	}
	p.ask("stop", nil, nil)
	if text := shell(t, "cat /etc/resolv.conf"); !strings.Contains(text, "a new lease") {
		t.Errorf("the newest file of the others has to come back: %q", text)
	}
}

// A computer with systemd: the program installs itself, and systemd-resolved keeps the DNS.
func TestTryInstall(t *testing.T) {
	folder := os.Getenv("PLACEBO_TRY")
	if folder == "" || os.Getenv("PLACEBO_SYSTEMD") == "" {
		t.Skip("only in the container of try.sh with systemd")
	}
	wait(t, "systemd", func() bool {
		out, _ := run("", "systemctl", "is-system-running")
		return strings.Contains(out, "running") || strings.Contains(out, "degraded")
	})
	shell(t, "systemctl start systemd-resolved; echo nameserver 127.0.0.53 > /etc/resolv.conf; resolvectl dns eth0 "+servers)
	before := func() string {
		return shell(t, "cat /etc/resolv.conf /proc/net/route; resolvectl dns; ls /etc/systemd/system /usr/local/libexec /var/lib/placebo /run/placebo 2>&1 || true")
	}
	clean := before()
	shell(t, folder+"/placebo-service install")
	p := &program{t: t}
	works := func(when string) {
		t.Helper()
		if got := get("http://site.example.com/give/8"); got != "through " {
			t.Errorf("%s: a site: %q", when, got)
		}
		if got := get("http://direct.example.com/"); !strings.HasPrefix(got, "past ") {
			t.Errorf("%s: a direct site: %q", when, got)
		}
		if out := shell(t, "resolvectl dns; resolvectl domain; cat /etc/resolv.conf"); !strings.Contains(out, "(placebo): 198.18.0.2") || !strings.Contains(out, "(placebo): ~.") || !strings.Contains(out, "127.0.0.53") {
			t.Errorf("%s: %s", when, out)
		}
	}
	p.connect(placeboLink(t, folder))
	works("after the installation")
	shell(t, "systemctl restart systemd-resolved; resolvectl dns eth0 "+servers)
	works("after a restart of resolved")
	shell(t, "systemctl kill -s KILL placebo")
	wait(t, "systemd starts it again", func() bool { _, err := askVersion(usualSocket()); return err == nil })
	if got := get("http://site.example.com/"); !strings.HasPrefix(got, "past ") {
		t.Errorf("after a crash: %q", got)
	}
	p.connect(placeboLink(t, folder))
	works("after a crash")
	shell(t, folder+"/placebo-service install") // over the one that runs
	if s := p.status(); s.Phase != core.Off {
		t.Errorf("the old one still runs: %+v", s)
	}
	p.connect(placeboLink(t, folder))
	works("after an update")
	shell(t, folder+"/placebo-service uninstall")
	if now := before(); now != clean {
		t.Errorf("after uninstall:\n%s\nbefore:\n%s", now, clean)
	}
	if got := get("http://site.example.com/"); !strings.HasPrefix(got, "past ") {
		t.Errorf("after uninstall: %q", got)
	}
	shell(t, folder+"/placebo-service uninstall") // there is nothing any more
}

// A user who is not at the computer gets nothing out of the service.
func TestTryOthers(t *testing.T) {
	folder := inContainer(t)
	startProgram(t, folder)
	ask := func() string {
		c := exec.Command("/proc/self/exe", "-test.run", "TestAskAsAnother$", "-test.v")
		c.Env = append(os.Environ(), "PLACEBO_ASK=1")
		c.SysProcAttr = &syscall.SysProcAttr{Credential: &syscall.Credential{Uid: 1234, Gid: 1234}}
		out, err := c.CombinedOutput()
		if err != nil {
			t.Fatal(err, string(out))
		}
		return string(out)
	}
	if out := ask(); !strings.Contains(out, "no-rights") {
		t.Error("a stranger:", out)
	}
	sessions := "/run/systemd/sessions"
	defer os.RemoveAll("/run/systemd")
	if err := errors.Join(os.MkdirAll(sessions, 0o755), syscall.Mkfifo(sessions+"/4.ref", 0o600), os.WriteFile(filepath.Join(sessions, "4"), []byte("UID=1234\nACTIVE=1\nREMOTE=1\nCLASS=user\n"), 0o644)); err != nil {
		t.Fatal(err)
	}
	if out := ask(); !strings.Contains(out, "no-rights") {
		t.Error("somebody over SSH:", out)
	}
	_ = os.WriteFile(filepath.Join(sessions, "5"), []byte("UID=1234\nACTIVE=1\nREMOTE=0\nSEAT=seat0\nCLASS=user\n"), 0o644)
	if out := ask(); !strings.Contains(out, `"canTunnel":true`) {
		t.Error("the one at the computer:", out)
	}
}

func TestAskAsAnother(t *testing.T) {
	if os.Getenv("PLACEBO_ASK") == "" {
		t.Skip("a part of TestTryOthers")
	}
	t.Log(send(t, usualSocket(), `{"method":"about"}`+"\n"))
}
