package main

import (
	"encoding/json"
	"errors"
	"io"
	"io/fs"
	"log"
	"net"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"slices"
	"strings"
	"sync"
	"syscall"
	"testing"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/tun"

	"github.com/only-ports/placebo-app/core"
)

func TestMain(m *testing.M) {
	if args := os.Getenv("PLACEBO_COMMAND"); args != "" { // the program itself, see TestHelper
		if err := command(strings.Split(args, "\n")); err != nil {
			io.WriteString(os.Stderr, err.Error())
			os.Exit(1)
		}
		return
	}
	log.SetOutput(io.Discard)
	patience, pace = 300*time.Millisecond, 10*time.Millisecond
	os.Exit(m.Run())
}

// hasModes tells that the system has the rights of Unix for files. Windows has lists, see setRights.
const hasModes = runtime.GOOS != "windows"

// toy is a computer without a network card.
type toy struct {
	mu     sync.Mutex
	list   []route
	dns    []netip.Addr
	fails  string // the step that goes wrong
	steps  []string
	isOurs bool // DNS
	device *toyDevice
}

func (c *toy) do(step string) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.steps = append(c.steps, step)
	if step == c.fails {
		return errors.New(step + " is broken")
	}
	return nil
}

func (c *toy) mayTunnel() bool { return true }
func (c *toy) routes() ([]route, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	return slices.Clone(c.list), nil
}
func (c *toy) servers(place) []netip.Addr {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.dns
}
func (c *toy) open() (tun.Device, int, error) {
	if err := c.do("open"); err != nil {
		return nil, 0, err
	}
	d := &toyDevice{closed: make(chan struct{}), events: make(chan tun.Event)}
	c.mu.Lock()
	c.device = d
	c.mu.Unlock()
	return d, 9, nil
}
func (c *toy) setUp(place) error { return c.do("setUp") }
func (c *toy) keep(_ place, hasMoved bool) error {
	if !hasMoved {
		return nil
	}
	err := c.do("keep")
	c.mu.Lock()
	c.isOurs = true
	c.mu.Unlock()
	return err
}
func (c *toy) putBack() error {
	c.mu.Lock()
	c.isOurs = false
	c.mu.Unlock()
	return c.do("putBack")
}

type toyDevice struct {
	once   sync.Once
	closed chan struct{}
	events chan tun.Event
}

func (d *toyDevice) File() *os.File                       { return nil }
func (d *toyDevice) MTU() (int, error)                    { return wanted.mtu, nil }
func (d *toyDevice) Name() (string, error)                { return "toy", nil }
func (d *toyDevice) Events() <-chan tun.Event             { return d.events }
func (d *toyDevice) BatchSize() int                       { return 1 }
func (d *toyDevice) Write(b [][]byte, _ int) (int, error) { return len(b), nil }
func (d *toyDevice) Close() error                         { d.once.Do(func() { close(d.closed); close(d.events) }); return nil }
func (d *toyDevice) Read([][]byte, []int, int) (int, error) {
	<-d.closed
	return 0, os.ErrClosed
}

// serveAt starts a service and returns its socket. The folder is a short one: a path of a socket has a limit.
func serveAt(t *testing.T, tn *tunnel) string {
	t.Helper()
	folder, err := os.MkdirTemp("", "p")
	if err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(folder, "s")
	ln, err := listen(path, false)
	if err != nil {
		t.Fatal(err)
	}
	go (&channel{tunnel: tn}).serve(ln)
	t.Cleanup(func() {
		ln.Close()
		_ = tn.stop()
		os.RemoveAll(folder)
	})
	return path
}

func send(t *testing.T, socket, line string) string {
	t.Helper()
	c, err := net.Dial("unix", socket)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	_ = c.SetDeadline(time.Now().Add(20 * time.Second))
	if _, err := io.WriteString(c, line); err != nil {
		t.Fatal(err)
	}
	var out json.RawMessage // not until the end of the connection, see channel.go
	if err := json.NewDecoder(c).Decode(&out); err != nil {
		t.Fatal(err)
	}
	return string(out)
}

func home4(index int) route { return route{Index: index, Name: "wlan0", Gateway: "203.0.113.1"} }

const file = "[Interface]\\nPrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAEA=\\nAddress = 10.9.0.2\\n[Peer]\\nPublicKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAEA=\\nEndpoint = 203.0.113.5:51820"

func TestChannel(t *testing.T) {
	socket := serveAt(t, newTunnel(core.NewRemote(), &toy{}, true))
	for _, c := range []struct{ question, want string }{
		{`{"method":"about"}`, `{"version":"dev","canTunnel":true}`},
		{`{"method":"about","args":{}}`, `{"version":"dev","canTunnel":true}`},
		{`{"method":"read","args":{"text":"` + file + `"}}`, `{"servers":[{"title":"","protocol":"amneziawg","address":"203.0.113.5:51820","text":"` + file + `"}]}`},
		{`{"method":"read","args":{"text":"hello"}}`, `{"problem":{"code":"link-unknown"}}`},
		{`{"method":"site","args":{"text":"https://Example.com/x"}}`, `{"site":"example.com"}`},
		{`{"method":"site","args":{"text":"a b"}}`, `{"problem":{"code":"site-wrong","values":{"site":"a b"}}}`},
		{`{"method":"check","args":{"text":"hello"}}`, `{"problem":{"code":"link-unknown"}}`},
		{`{"method":"list","args":{"id":"a","text":"` + file + `","phone":0}}`, `{"problem":{"code":"no-list"}}`},
		{`{"method":"set","args":{"settings":{"servers":[{"id":"a","text":"` + file + `"}],"chosen":"a","goesOn":true,"direct":["example.com"]}}}`, `{}`},
		{`{"method":"set","args":{"settings":{"sites":["a b"]}}}`, `{"problem":{"code":"site-wrong","values":{"site":"a b"}}}`},
		{`{"method":"status","args":{"seen":-1,"wait":0}}`, `{"version":0,"phase":"off","server":"","since":0,"took":0,"problem":null,"in":0,"out":0,"sites":[],"paths":[],"quic":""}`},
		{`{"method":"journal","args":{}}`, `[]`},
		{`{"method":"stop"}`, `{}`},
		// garbage
		{`hello`, `{"problem":{"code":"request-wrong","values":{"detail":"this is not a question in JSON"}}}`},
		{`[]`, `{"problem":{"code":"request-wrong","values":{"detail":"this is not a question in JSON"}}}`},
		{`{"method":"status","args":{"seen":"x"}}`, `{"problem":{"code":"request-wrong","values":{"detail":"the arguments are not what was expected"}}}`},
		{`{"method":"set","args":{"settings":"secret"}}`, `{"problem":{"code":"request-wrong","values":{"detail":"the arguments are not what was expected"}}}`},
		{`{"method":"set"}`, `{"problem":{"code":"request-wrong","values":{"detail":"no settings"}}}`},
		{`{"method":"reboot"}`, `{"problem":{"code":"request-wrong","values":{"detail":"there is no such method"}}}`},
		{`{}`, `{"problem":{"code":"request-wrong","values":{"detail":"there is no such method"}}}`},
		{"\x00\xff", `{"problem":{"code":"request-wrong","values":{"detail":"this is not a question in JSON"}}}`},
	} {
		if got := send(t, socket, c.question+"\n"); got != c.want {
			t.Errorf("%.60s\n got %s\nwant %s", c.question, got, c.want)
		}
	}
}

func TestTooMuch(t *testing.T) {
	socket := serveAt(t, newTunnel(core.NewRemote(), &toy{}, true))
	if got := send(t, socket, `{"method":"read","args":{"text":"`+strings.Repeat("x", largestQuestion+1<<20)+`"}}`+"\n"); !strings.Contains(got, "too long") {
		t.Error(got)
	}
	if got := send(t, socket, `{"method":"read","args":{"text":"`+strings.Repeat("x", largestQuestion-100)+`"}}`+"\n"); !strings.Contains(got, "link-unknown") {
		t.Error(got)
	}
}

func TestSlowClient(t *testing.T) {
	socket := serveAt(t, newTunnel(core.NewRemote(), &toy{}, true))
	c, err := net.Dial("unix", socket)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	_, _ = io.WriteString(c, `{"method":`)
	start := time.Now()
	if got, _ := io.ReadAll(c); len(got) != 0 || time.Since(start) > 10*patience {
		t.Errorf("%q after %v", got, time.Since(start))
	}
	if got := send(t, socket, `{"method":"stop"}`+"\n"); got != "{}" {
		t.Error(got)
	}
}

// A window waits for news while another one turns the tunnel on.
func TestLongPoll(t *testing.T) {
	tn := newTunnel(core.NewRemote(), &toy{list: []route{home4(1)}}, true)
	socket := serveAt(t, tn)
	type news struct {
		Version int
		Phase   core.Phase
	}
	answer := make(chan news)
	go func() {
		var n news
		_ = json.Unmarshal([]byte(send(t, socket, `{"method":"status","args":{"seen":0,"wait":15000}}`+"\n")), &n)
		answer <- n
	}()
	time.Sleep(50 * time.Millisecond)
	start := time.Now()
	if got := send(t, socket, `{"method":"about"}`+"\n"); !strings.Contains(got, "dev") || time.Since(start) > time.Second {
		t.Error("the second client had to wait:", got)
	}
	if got := send(t, socket, `{"method":"start"}`+"\n"); got != "{}" {
		t.Error(got)
	}
	if n := <-answer; n.Version == 0 || n.Phase == core.Off || time.Since(start) > 5*time.Second {
		t.Errorf("%+v after %v", n, time.Since(start))
	}
	start = time.Now()
	send(t, socket, `{"method":"status","args":{"seen":1000000,"wait":60000}}`+"\n")
	if time.Since(start) > time.Second {
		t.Error("an unknown version has to be answered at once")
	}
}

func TestStartAndStop(t *testing.T) {
	c := &toy{list: []route{home4(1)}}
	tn := newTunnel(core.NewRemote(), c, true)
	for range 2 { // the second time it is on already
		if err := tn.start(); err != nil {
			t.Fatal(err)
		}
	}
	if want := []string{"putBack", "open", "setUp", "keep"}; !slices.Equal(c.steps, want) || !c.isOurs {
		t.Error(c.steps)
	}
	if err := tn.stop(); err != nil || c.isOurs || tn.remote.Status().Phase != core.Off {
		t.Error(err, c.isOurs, tn.remote.Status())
	}
	select {
	case <-c.device.closed:
	default:
		t.Error("the interface is still there")
	}
	for _, step := range []string{"open", "setUp", "keep"} {
		c.fails = step
		if err := tn.start(); core.CodeOf(err) != "tunnel-failed" || c.isOurs || tn.isOn {
			t.Error(step, err, c.isOurs)
		}
	}
	c.fails = ""
	if err := tn.start(); err != nil {
		t.Error("after failures:", err)
	}
	c.device.Close() // somebody has removed the interface
	wait(t, "everything is put back", func() bool { c.mu.Lock(); defer c.mu.Unlock(); return !c.isOurs })
	wait(t, "off", func() bool { tn.mu.Lock(); defer tn.mu.Unlock(); return !tn.isOn })
	if err := newTunnel(core.NewRemote(), c, false).start(); core.CodeOf(err) != "no-rights" {
		t.Error(err)
	}
}

func wait(t *testing.T, what string, is func() bool) {
	t.Helper()
	for end := time.Now().Add(5 * time.Second); !is(); time.Sleep(5 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("not in time: ", what)
		}
	}
}

func TestMoves(t *testing.T) {
	c := &toy{list: []route{home4(1)}}
	tn := newTunnel(core.NewRemote(), c, true)
	if err := tn.remote.Set(core.Settings{Servers: []core.Server{{ID: "a", Text: strings.ReplaceAll(strings.ReplaceAll(file, `\n`, "\n"), "203.0.113.5", "127.0.0.1")}}, Chosen: "a"}); err != nil {
		t.Fatal(err)
	}
	if err := tn.start(); err != nil {
		t.Fatal(err)
	}
	defer tn.stop()
	change := func(list ...route) {
		c.mu.Lock()
		defer c.mu.Unlock()
		c.list = list
	}
	phase := func(p core.Phase) func() bool { return func() bool { return tn.remote.Status().Phase == p } }
	wait(t, "connecting", phase(core.Connecting))
	change()
	wait(t, "no network", phase(core.NoNetwork))
	change(home4(2))
	wait(t, "connecting in another one", phase(core.Connecting))
	change(route{Index: 9, Name: "toy"}) // only our own is left
	wait(t, "no network again", phase(core.NoNetwork))
}

// The helper ends with its window.
func TestHelper(t *testing.T) {
	folder, err := os.MkdirTemp("", "p")
	if err != nil {
		t.Fatal(err)
	}
	defer os.RemoveAll(folder)
	socket := filepath.Join(folder, "new", "s")
	c := exec.Command(os.Args[0])
	c.Env = append(os.Environ(), "PLACEBO_COMMAND=run\n--socket\n"+socket+"\n--helper")
	c.Stderr = os.Stderr
	in, err := c.StdinPipe()
	if err != nil {
		t.Fatal(err)
	}
	if err := c.Start(); err != nil {
		t.Fatal(err)
	}
	defer c.Process.Kill()
	wait(t, "the socket", func() bool { _, err := os.Stat(socket); return err == nil })
	if got := send(t, socket, `{"method":"about"}`+"\n"); got != `{"version":"dev","canTunnel":false}` {
		t.Error(got)
	}
	if got := send(t, socket, `{"method":"start"}`+"\n"); got != `{"problem":{"code":"no-rights"}}` {
		t.Error(got)
	}
	if s, err := os.Stat(socket); err != nil || hasModes && s.Mode().Perm()&0o077 != 0 {
		t.Error(s.Mode(), err)
	}
	if s, err := os.Stat(filepath.Dir(socket)); err != nil || hasModes && s.Mode().Perm() != 0o700 {
		t.Error(s.Mode(), err)
	}
	if _, err := listen(socket, false); err == nil {
		t.Error("two services at one socket")
	}
	in.Close()
	ended := make(chan error, 1)
	go func() { ended <- c.Wait() }()
	select {
	case err := <-ended:
		if err != nil {
			t.Error(err)
		}
	case <-time.After(5 * time.Second):
		t.Error("it goes on without its window")
	}
	if _, err := os.Stat(socket); !errors.Is(err, fs.ErrNotExist) {
		t.Error("the socket is left", err)
	}
}

func TestSocketPlace(t *testing.T) {
	folder, err := os.MkdirTemp("", "p")
	if err != nil {
		t.Fatal(err)
	}
	defer os.RemoveAll(folder)
	open := filepath.Join(folder, "open")
	_ = os.Mkdir(open, 0o777)
	_ = os.Chmod(open, 0o777)
	for _, isShared := range []bool{false, true} {
		if !hasModes {
			break // the folder of the tests is only for their user there
		}
		if ln, err := listen(filepath.Join(open, "s"), isShared); err == nil {
			ln.Close()
			t.Error("a socket where anybody can replace it")
		}
	}
	path := filepath.Join(folder, "s")
	old, err := net.Listen("unix", path) // killed: the file stays
	if err != nil {
		t.Fatal(err)
	}
	old.(*net.UnixListener).SetUnlinkOnClose(false)
	old.Close()
	ln, err := listen(path, false)
	if err != nil {
		t.Fatal(err)
	}
	ln.Close()
	if _, err := listen(filepath.Join(folder, strings.Repeat("x", 120)), false); err == nil || !strings.Contains(err.Error(), "longer") {
		t.Error(err)
	}
}

func TestCommands(t *testing.T) {
	for _, args := range [][]string{{}, {"walk"}, {"run", "now"}, {"run", "--helper"}, {"run", "--what"}, {"version", "1"}} {
		if err := command(args); err == nil || strings.Contains(err.Error(), "\n") {
			t.Error(args, err)
		}
	}
	if !newComputer().mayTunnel() {
		for _, c := range []string{"install", "uninstall"} {
			if err := command([]string{c}); err == nil || strings.Contains(err.Error(), "\n") {
				t.Error(c, err)
			}
		}
	}
}

func TestChoose(t *testing.T) {
	wifi, cable, six := route{Index: 2, Name: "wlan0", Gateway: "203.0.113.1", Metric: 600}, route{Index: 3, Name: "eth0", Gateway: "203.0.113.129", Metric: 100},
		route{Index: 2, Name: "wlan0", Gateway: "fe80::1", Is6: true, Metric: 1024}
	ours := []route{{Index: 9, Name: "placebo"}, {Index: 9, Name: "placebo", Is6: true}}
	for name, c := range map[string]struct {
		routes    []route
		four, six int
	}{
		"nothing": {}, "only our own": {routes: ours}, "a cable and Wi-Fi": {append(ours, wifi, cable, six), 3, 2},
		"the cable is out": {append(ours, wifi, six), 2, 2}, "only IPv6": {append(ours, six), 0, 2}, "a route to nowhere": {[]route{{Name: "x"}}, 0, 0},
	} {
		if p := choose(c.routes, 9); p.Four.Index != c.four || p.Six.Index != c.six || p.isOnline() != (c.four+c.six > 0) {
			t.Errorf("%s: %+v", name, p)
		}
	}
	a := choose([]route{wifi}, 9)
	b := choose([]route{wifi, six}, 9)
	if !a.isSame(b) {
		t.Error("IPv6 that comes later cuts everything")
	}
	b.Four.Addresses = "203.0.113.8/24"
	if a.isSame(b) || a.isSame(place{}) || a.isSame(choose([]route{cable}, 9)) || choose([]route{six}, 9).isSame(place{}) {
		t.Error("a move was not noticed")
	}
}

// Every address is either local or has exactly one route into the tunnel.
func TestRoutes(t *testing.T) {
	routes := without(everything, local)
	for s, isIn := range map[string]bool{"1.1.1.1": true, "203.0.113.7": true, "198.18.0.2": true, "198.19.255.255": true, "223.255.255.255": true, "9.255.255.255": true, "11.0.0.0": true,
		"172.15.0.1": true, "172.32.0.1": true, "100.64.0.1": true, "2001:db8::1": true, "fe00::1": true, "0.0.0.1": true,
		"10.0.0.1": false, "172.16.0.1": false, "172.31.255.255": false, "192.168.1.1": false, "169.254.1.1": false, "224.0.0.251": false, "255.255.255.255": false, "127.0.0.1": false,
		"fe80::1": false, "fd00::1": false, "ff02::1": false} {
		n := 0
		for _, r := range routes {
			if r.Contains(netip.MustParseAddr(s)) {
				n++
			}
		}
		if want := map[bool]int{true: 1}[isIn]; n != want || isLocal(netip.MustParseAddr(s)) == isIn {
			t.Error(s, n, "routes")
		}
	}
	for _, r := range routes {
		if r.Bits() == 0 || r != r.Masked() {
			t.Error(r)
		}
	}
	t.Log(len(routes), "routes:", routes)
}

// raw is a socket that only tells whether somebody has touched it.
type raw struct{ isTouched bool }

func (r *raw) Control(f func(uintptr)) error  { r.isTouched = true; return errors.New("touched") }
func (r *raw) Read(func(uintptr) bool) error  { return nil }
func (r *raw) Write(func(uintptr) bool) error { return nil }

var _ syscall.RawConn = (*raw)(nil)

func TestLead(t *testing.T) {
	lead := outside(place{Four: exit{Index: 1, Name: "lo"}}).Lead
	for _, c := range []struct {
		network, address string
		isTied, isFine   bool
	}{{"tcp4", "203.0.113.5:443", true, false}, {"udp4", ":0", true, false}, {"udp4", "0.0.0.0:0", true, false}, {"tcp4", "192.168.1.1:53", false, true},
		{"udp4", "127.0.0.1:53", false, true}, {"udp6", "[fe80::1%lo]:53", false, true}, {"tcp6", "[2001:db8::1]:443", false, false}, {"udp6", "[::]:0", false, false}} {
		r := &raw{}
		if err := lead(c.network, c.address, r); r.isTouched != c.isTied || (err == nil) != c.isFine {
			t.Errorf("%+v: %v %v", c, r.isTouched, err)
		}
	}
}

func TestUsable(t *testing.T) {
	for in, want := range map[string]string{
		"192.168.1.1 192.168.1.1 fe80::1%eth0": "192.168.1.1 fe80::1%eth0", "198.18.0.2 9.9.9.9#dns.example.com": "9.9.9.9", "203.0.113.1:53": "203.0.113.1",
		"127.0.0.1": "127.0.0.1 1.1.1.1 8.8.8.8", "": "1.1.1.1 8.8.8.8", "what": "1.1.1.1 8.8.8.8",
	} {
		var got []string
		for _, ip := range usable(strings.Fields(in)) {
			got = append(got, ip.String())
		}
		if strings.Join(got, " ") != want {
			t.Errorf("%q: %v", in, got)
		}
	}
}

func TestPackets(t *testing.T) {
	d := &batches{toyDevice: toyDevice{events: make(chan tun.Event)}, list: [][]string{{"a", "bb"}, {}, {"ccc"}}}
	p := newPackets(d)
	b := make([]byte, 100)
	for _, want := range []string{"a", "bb", "ccc"} {
		if n, err := p.Read(b); err != nil || string(b[:n]) != want {
			t.Errorf("%q %v", b[:n], err)
		}
	}
	if _, err := p.Read(b); !errors.Is(err, os.ErrClosed) {
		t.Error(err)
	}
	for _, s := range []string{"long packet", "short"} {
		if n, err := p.Write([]byte(s)); n != len(s) || err != nil || d.written != s {
			t.Error(n, err, d.written)
		}
	}
}

type batches struct {
	toyDevice
	list    [][]string
	written string
}

func (d *batches) BatchSize() int { return 4 }
func (d *batches) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	if len(d.list) == 0 {
		return 0, os.ErrClosed
	}
	now := d.list[0]
	d.list = d.list[1:]
	for i, s := range now {
		sizes[i] = copy(bufs[i][offset:], s)
	}
	if len(now) == 0 {
		return 0, tun.ErrTooManySegments
	}
	return len(now), nil
}
func (d *batches) Write(bufs [][]byte, offset int) (int, error) {
	d.written = string(bufs[0][offset:])
	return 1, errors.New("no buffer space")
}

// /etc/resolv.conf comes back in every form, also after a crash: then nothing but the file with the changes is left.
func TestResolv(t *testing.T) {
	const theirs, newer = "nameserver 192.168.1.1\nsearch example.com\n", "nameserver 192.168.7.1\n"
	for name, c := range map[string]struct {
		before func(folder, path string) error
		during func(folder, path string) error
		after  string // text, or a link with ->
	}{
		"a file": {before: func(_, p string) error { return os.WriteFile(p, []byte(theirs), 0o640) }, after: theirs},
		"a link": {before: func(f, p string) error {
			return errors.Join(os.WriteFile(f+"/real", []byte(theirs), 0o644), os.Symlink("real", p))
		}, after: "->real"},
		"a dead link": {before: func(f, p string) error { return os.Symlink("nowhere", p) }, after: "->nowhere"},
		"nothing":     {before: func(_, _ string) error { return nil }},
		"rewritten":   {before: func(_, p string) error { return os.WriteFile(p, []byte(theirs), 0o644) }, during: func(_, p string) error { return os.WriteFile(p, []byte(newer), 0o644) }, after: newer},
		"rewritten by a move": {before: func(f, p string) error {
			return errors.Join(os.WriteFile(f+"/real", []byte(theirs), 0o644), os.Symlink("real", p))
		},
			during: func(f, p string) error {
				return errors.Join(os.WriteFile(f+"/real", []byte(newer), 0o644), os.WriteFile(p, []byte(newer), 0o644))
			}, after: "->real"},
	} {
		for _, hasCrashed := range []bool{false, true} {
			folder := t.TempDir()
			path, r := filepath.Join(folder, "resolv.conf"), &record{path: filepath.Join(folder, "state", "changes.json")}
			f := resolv{path, r}
			if err := c.before(folder, path); err != nil {
				t.Fatal(err)
			}
			mode := fs.FileMode(0)
			if s, err := os.Stat(path); err == nil {
				mode = s.Mode()
			}
			read := func() string { b, _ := os.ReadFile(path); return string(b) }
			for range 2 {
				if err := f.take("198.18.0.2"); err != nil {
					t.Fatal(name, err)
				}
			}
			if got := (oldFile{Text: read()}).servers(); !slices.Equal(got, []string{"198.18.0.2"}) {
				t.Errorf("%s: %q", name, read())
			}
			want := "192.168.1.1"
			if c.during != nil {
				if err := errors.Join(c.during(folder, path), f.take("198.18.0.2")); err != nil {
					t.Fatal(name, err)
				}
				want = "192.168.7.1"
			}
			if old, err := f.before(); err != nil || old.Text != "" && !slices.Equal(old.servers(), []string{want}) {
				t.Error(name, old, err)
			}
			if hasCrashed {
				r = &record{path: r.path}
				f = resolv{path, r}
			}
			if err := errors.Join(r.load(), f.putBack(), f.putBack()); err != nil {
				t.Fatal(name, err)
			}
			if link, is := strings.CutPrefix(c.after, "->"); is {
				if got, _ := os.Readlink(path); got != link {
					t.Errorf("%s: a link to %q", name, got)
				}
			} else if read() != c.after {
				t.Errorf("%s: %q", name, read())
			} else if s, err := os.Stat(path); err == nil && s.Mode() != mode {
				t.Error(name, s.Mode(), mode)
			} else if c.after == "" && !errors.Is(err, fs.ErrNotExist) {
				t.Error(name, err)
			}
			if left, _ := filepath.Glob(filepath.Join(folder, "*", "*")); len(left) != 0 {
				t.Error(name, "left over:", left)
			}
		}
	}
}

// Whatever somebody has put there after a crash is newer than what we remember.
func TestResolvOfOthersStays(t *testing.T) {
	folder := t.TempDir()
	path, r := filepath.Join(folder, "resolv.conf"), &record{path: filepath.Join(folder, "changes.json")}
	_ = os.WriteFile(path, []byte("nameserver 192.168.1.1\n"), 0o644)
	if err := (resolv{path, r}).take("198.18.0.2"); err != nil {
		t.Fatal(err)
	}
	_ = os.WriteFile(path, []byte("nameserver 192.168.9.9\n"), 0o644)
	if err := errors.Join(r.load(), resolv{path, r}.putBack()); err != nil {
		t.Fatal(err)
	}
	if b, _ := os.ReadFile(path); string(b) != "nameserver 192.168.9.9\n" {
		t.Errorf("%q", b)
	}
}

func TestRecord(t *testing.T) {
	r := &record{path: filepath.Join(t.TempDir(), "a", "changes.json")}
	if err := errors.Join(r.load(), r.save()); err != nil {
		t.Fatal("empty:", err)
	}
	r.ReversePath = map[string]string{"eth0": "1"}
	r.Services = map[string][]string{"Wi-Fi": {}}
	if err := r.save(); err != nil {
		t.Fatal(err)
	}
	if s, _ := os.Stat(r.path); hasModes && s.Mode().Perm() != 0o600 {
		t.Error(s.Mode())
	}
	again := &record{path: r.path}
	if err := again.load(); err != nil || again.ReversePath["eth0"] != "1" || again.Services["Wi-Fi"] == nil {
		t.Errorf("%+v %v", again, err)
	}
	_ = os.WriteFile(r.path, []byte("{half"), 0o600)
	if err := again.load(); err != nil || !again.isEmpty() {
		t.Errorf("damaged: %+v %v", again, err)
	}
}

func TestInstalledCopy(t *testing.T) {
	folder := t.TempDir()
	from, to := filepath.Join(folder, "a"), filepath.Join(folder, "b")
	_ = os.WriteFile(from, []byte("new"), 0o600)
	_ = os.WriteFile(to, []byte("old program"), 0o600)
	if err := copyFile(from, to); err != nil {
		t.Fatal(err)
	}
	b, _ := os.ReadFile(to)
	if s, _ := os.Stat(to); string(b) != "new" || hasModes && s.Mode().Perm() != 0o755 {
		t.Error(string(b), s.Mode())
	}
	socket := serveAt(t, newTunnel(core.NewRemote(), &toy{}, true))
	if got, err := askVersion(socket); got != "dev" || err != nil {
		t.Error(got, err)
	}
	if err := waitForAnswer(socket); err != nil {
		t.Error(err)
	}
}
