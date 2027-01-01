package core

import (
	"context"
	"encoding/json"
	"io"
	"net"
	"net/netip"
	"os"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/net/dns/dnsmessage"

	"github.com/only-ports/placebo"
)

func quick(t testing.TB, s Settings) *Engine {
	t.Helper()
	e := NewEngine(nil)
	e.times = times{check: 4 * time.Second, hurry: time.Second, silence: time.Second, calm: time.Second, again: 200 * time.Millisecond, longest: time.Second, avoid: time.Minute, quiet: time.Second}
	if isRace { // everything is many times slower, a slow server must not look like a blocked one
		e.times.check, e.times.hurry = 15*time.Second, 6*time.Second
	}
	if err := e.Set(s); err != nil {
		t.Fatal(err)
	}
	return e
}

func (e *Engine) waitFor(t testing.TB, what string, is func(Status) bool) Status {
	t.Helper()
	for end := time.Now().Add(40 * time.Second); time.Now().Before(end); time.Sleep(20 * time.Millisecond) {
		if s := e.Status(); is(s) {
			return s
		}
	}
	t.Fatalf("%s: %+v %+v", what, e.Status(), e.Journal())
	return Status{}
}

func on(id string) func(Status) bool {
	return func(s Status) bool { return s.Phase == Connected && s.Server == id }
}

// isRace is true under the race detector. It stops the program in the code of Xray, which reads the insides of TLS,
// and two network stacks of gVisor in one program only wait for each other there.
var isRace bool

// Every protocol carries what applications do.
func TestProtocols(t *testing.T) {
	for name, server := range map[string]func(testing.TB) string{
		"placebo": placeboServer, "vless": func(t testing.TB) string { return vlessServer(t, false) },
		"xhttp": func(t testing.TB) string { return vlessServer(t, true) }, "amneziawg": amneziaServer,
	} {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			if isRace && name != "placebo" {
				t.Skip("not under the race detector")
			}
			e := quick(t, Settings{Servers: []Server{{"a", server(t)}}, Chosen: "a"})
			p := newPhone(t, e)
			if err := p.echo("early.example.com", 443, 1000); err != nil { // before there is a connection
				t.Error("the first connection:", err)
			}
			e.waitFor(t, "connected", on("a"))
			for port, size := range map[int]int{80: 1 << 20, 443: 2 << 20, 7000: 5} {
				if err := p.echo("site.example.com", port, size); err != nil {
					t.Errorf("port %d: %v", port, err)
				}
			}
			if err := p.slow("site.example.com"); err != nil {
				t.Error("an answer after the end of the question:", err)
			}
			c, err := p.open("udp", "call.example.com", 7000)
			if err != nil {
				t.Fatal(err)
			}
			defer c.Close()
			for _, size := range []int{1, 1100} {
				b := make([]byte, 2000)
				must[int](t)(c.Write(make([]byte, size)))
				if n, err := c.Read(b); n != size || err != nil {
					t.Fatalf("a datagram of %d bytes: %d %v", size, n, err)
				}
			}
			if s := e.Status(); s.In < 3<<20 || s.Out < 3<<20 || len(s.Sites) != 3 || s.Sites[0] != (Site{Name: "call.example.com"}) {
				t.Errorf("%+v", s)
			} else if path := map[string]string{"placebo": "HTTP/", "vless": "VLESS", "xhttp": "XHTTP", "amneziawg": "AmneziaWG"}[name]; len(s.Paths) == 0 || !strings.HasPrefix(s.Paths[0].Name, path) || s.Paths[0].Over == "" {
				t.Errorf("not by %s: %+v", path, s.Paths)
			}
			e.Network(true) // the same servers, another network
			if err := p.echo("site.example.com", 443, 1<<20); err != nil {
				t.Error("after a move:", err)
			}
		})
	}
}

func TestDNS(t *testing.T) {
	p := newPhone(t, quick(t, Settings{}))
	first := p.find("a.example.com", dnsmessage.TypeA).Answers[0].Body.(*dnsmessage.AResource).A
	if again := p.find("A.example.com", dnsmessage.TypeA).Answers[0].Body.(*dnsmessage.AResource).A; again != first {
		t.Error("a name has two addresses")
	}
	for name, kind := range map[string]dnsmessage.Type{"b.example.com": dnsmessage.TypeAAAA, "c.example.com": typeHTTPS, "printer.local": dnsmessage.TypeA, "use-application-dns.net": dnsmessage.TypeA} {
		if m := p.find(name, kind); len(m.Answers) != 0 {
			t.Error(name, m.Answers)
		}
	}
}

// A blocked server lets connections open and swallows what goes through them.
func TestGoesOnWhenBlocked(t *testing.T) {
	first, g := blockable(t, placeboServer(t))
	e := quick(t, Settings{Servers: []Server{{"b", placeboServer(t)}, {"a", first}}, Chosen: "a", GoesOn: true})
	p := newPhone(t, e)
	e.waitFor(t, "the chosen one", on("a"))
	g.isBlocked.Store(true)
	go func() {
		for p.ctx.Err() == nil { // somebody uses the phone
			_ = p.echo("site.example.com", 443, 100)
			time.Sleep(100 * time.Millisecond)
		}
	}()
	e.waitFor(t, "the next one", on("b"))
	if last := e.Journal()[0]; last.Code != "connected" || last.Values["instead"] != "a" {
		t.Errorf("the journal does not tell that it is a spare: %+v", last)
	}
	if err := p.echo("site.example.com", 443, 1<<20); err != nil {
		t.Error(err)
	}
	// Another change of the settings must not bring back the blocked one, another network does.
	if err := e.Set(Settings{Servers: e.settings.Servers, Chosen: "a", GoesOn: true, Sites: []string{"example.net"}}); err != nil {
		t.Fatal(err)
	}
	time.Sleep(700 * time.Millisecond)
	if s := e.Status(); !on("b")(s) {
		t.Errorf("%+v", s)
	}
	g.isBlocked.Store(false)
	e.Network(true)
	e.waitFor(t, "back in another network", on("a"))
}

// The chosen server is used again when it has a new address, and when it simply works again.
func TestGoesBack(t *testing.T) {
	link := placeboServer(t)
	first, g := blockable(t, link)
	g.isBlocked.Store(true)
	spare := Server{"b", placeboServer(t)}
	e := quick(t, Settings{Servers: []Server{{"a", first}, spare}, Chosen: "a", GoesOn: true})
	newPhone(t, e)
	e.waitFor(t, "a spare", on("b"))
	time.Sleep(time.Second)
	if s := e.Status(); !on("b")(s) {
		t.Fatalf("back too early: %+v", s)
	}
	start := time.Now()
	if err := e.Set(Settings{Servers: []Server{{"a", link}, spare}, Chosen: "a", GoesOn: true}); err != nil {
		t.Fatal(err)
	}
	e.waitFor(t, "the new address", on("a"))
	if took := time.Since(start); took > 5*time.Second && !isRace {
		t.Error("it took", took)
	}

	other := quick(t, Settings{Servers: []Server{{"a", first}, spare}, Chosen: "a", GoesOn: true})
	other.times.avoid = 2 * time.Second
	p := newPhone(t, other)
	other.waitFor(t, "a spare", on("b"))
	g.isBlocked.Store(false)
	for end := time.Now().Add(4 * time.Second); time.Now().Before(end); time.Sleep(100 * time.Millisecond) {
		if err := p.echo("site.example.com", 443, 1000); err != nil {
			t.Fatal("a download was cut to go back:", err)
		}
		if s := other.Status(); !on("b")(s) {
			t.Fatalf("back in the middle of the work: %+v", s)
		}
	}
	other.waitFor(t, "back when it is quiet", on("a"))
}

func TestStaysWithoutGoingOn(t *testing.T) {
	first, g := blockable(t, placeboServer(t))
	g.isBlocked.Store(true)
	list := []Server{{"a", first}, {"b", placeboServer(t)}}
	e := quick(t, Settings{Servers: list, Chosen: "a"})
	newPhone(t, e)
	e.waitFor(t, "waiting", func(s Status) bool { return s.Phase == Waiting && s.Problem != nil && s.Problem.Code == "no-answer" })
	if err := e.Set(Settings{Servers: list, Chosen: "b"}); err != nil {
		t.Fatal(err)
	}
	e.waitFor(t, "another choice", on("b"))
	e.Network(false)
	e.waitFor(t, "no network", func(s Status) bool { return s.Phase == NoNetwork })
	e.Network(true)
	e.waitFor(t, "the network again", on("b"))
}

func TestDirectSites(t *testing.T) {
	e := quick(t, Settings{Sites: []string{"https://near.example/page", "*.zone"}})
	sites, _ := internet(t)
	asked := make(chan string, 10)
	e.tunnel.near = func(ctx context.Context, network, address string) (net.Conn, error) {
		asked <- address
		return (&net.Dialer{}).DialContext(ctx, network, sites)
	}
	p := newPhone(t, e) // without any server
	for _, name := range []string{"near.example", "www.near.example", "any.zone"} {
		if err := p.echo(name, 443, 100000); err != nil {
			t.Error(name, err)
		}
		if got := <-asked; got != name+":443" {
			t.Error(got)
		}
	}
	if s := e.Status().Sites[0]; !s.Direct || s.Name != "any.zone" {
		t.Error(s)
	}
}

func TestOnlySites(t *testing.T) {
	e := quick(t, Settings{Servers: []Server{{"a", placeboServer(t)}}, Chosen: "a", Sites: []string{"far.example", "203.0.113.0/24"}, IsOnly: true})
	sites, _ := internet(t)
	e.tunnel.near = func(ctx context.Context, network, address string) (net.Conn, error) {
		return (&net.Dialer{}).DialContext(ctx, network, sites)
	}
	p := newPhone(t, e)
	e.waitFor(t, "connected", on("a"))
	for name, want := range map[string]bool{"www.far.example": false, "other.example": true} {
		if err := p.echo(name, 443, 1000); err != nil {
			t.Error(name, err)
		}
		if s := e.Status().Sites[0]; s.Name != name || s.Direct != want {
			t.Error(s)
		}
	}
	for address, want := range map[string]bool{"203.0.113.7:80": false, "198.51.100.7:80": true, "192.168.1.1:80": true} {
		if _, isDirect, err := e.tunnel.where(netip.MustParseAddrPort(address)); isDirect != want || err != nil {
			t.Error(address, isDirect, err)
		}
	}
}

// An application that is kept out of the tunnel binds to its interface all the same.
func TestGuard(t *testing.T) {
	e := quick(t, Settings{IsOnly: true})
	sites, _ := internet(t)
	var opened atomic.Int32
	e.tunnel.near = func(ctx context.Context, network, address string) (net.Conn, error) {
		opened.Add(1)
		return (&net.Dialer{}).DialContext(ctx, network, sites)
	}
	p := newPhone(t, e)
	seen := make(chan Conversation, 10)
	e.SetGuard(func(c Conversation) bool { seen <- c; return false })
	if err := p.echo("site.example", 443, 10); err == nil {
		t.Error("it has got through")
	}
	if c := <-seen; c.Protocol != 6 || c.To.Port() != 443 || !c.From.IsValid() || c.From.Port() == 0 {
		t.Error(c)
	}
	u, err := p.dial("udp", "198.51.100.7:3478")
	if err != nil {
		t.Fatal(err)
	}
	defer u.Close()
	_, _ = u.Write([]byte("hi"))
	if c := <-seen; c.Protocol != 17 || c.To.String() != "198.51.100.7:3478" {
		t.Error(c)
	}
	if opened.Load() != 0 {
		t.Error("something has left the device")
	}
	e.SetGuard(nil)
	if err := p.echo("site.example", 443, 10); err != nil {
		t.Error(err)
	}
}

func TestList(t *testing.T) {
	link := placeboServer(t)
	s := Server{"a", link}
	e := quick(t, Settings{Servers: []Server{s}, Chosen: "a"})
	if _, err := e.List(t.Context(), s, 0); CodeOf(err) != "no-list" {
		t.Error("a server without a list:", err)
	}
	if _, err := e.List(t.Context(), Server{"b", vlessServer(t, false)}, 0); CodeOf(err) != "no-list" {
		t.Error("VLESS can not ask:", err)
	}
	text := must[[]byte](t)(json.Marshal(object{"id": "anna@1", "title": "Anna", "phone": 2, "this": "one", "servers": []object{
		{"id": "one", "title": "Home", "text": link}, {"id": "two", "title": "Phone PHONE", "text": amneziaServer(t)}, {"id": "three", "title": "Later", "text": "pigeon://coop"}}}))
	told.Store(new(string(text)))
	defer told.Store(nil)
	see := func(how string) {
		t.Helper()
		l, err := e.List(t.Context(), s, 2)
		if err != nil || l.ID != "anna@1" || len(l.Servers) != 2 || l.Servers[0].Text != link || l.Servers[1].Protocol != AmneziaWG || l.Servers[1].Title != "Phone 2" {
			t.Errorf("%s: %+v %v", how, l, err)
		}
	}
	see("on its own")
	p := newPhone(t, e)
	e.waitFor(t, "connected", on("a"))
	see("through the open connection")
	// Other applications on the phone must not get to it.
	if c, err := p.dial("tcp", "192.0.0.8:80"); err == nil {
		c.Close()
		t.Error("an application has reached the lists")
	}
	told.Store(new("{\"id\": \"x\", \"servers\": []}"))
	if _, err := e.List(t.Context(), s, 0); CodeOf(err) != "no-list" {
		t.Error("an empty list would take everything away:", err)
	}
}

func TestWrongKey(t *testing.T) {
	l := must[placebo.Link](t)(placebo.ParseLink(placeboServer(t)))
	l.Key = placebo.NewKey()
	if _, err := Check(t.Context(), l.String()); CodeOf(AsProblem(err)) != "access-unknown" {
		t.Error(err)
	}
	link := placeboServer(t)
	if found, err := Check(t.Context(), link); err != nil || found.Took <= 0 || found.By != "HTTP/3" {
		t.Error(found, err)
	}
	l = must[placebo.Link](t)(placebo.ParseLink(link))
	l.QUIC = nil
	if found, err := Check(t.Context(), l.String()); err != nil || found.By != "HTTP/2" {
		t.Error(found, err)
	}
	for newest, want := range map[int]string{placebo.Version - 1: "server-old", placebo.Version + 1: "app-old"} {
		if p := AsProblem(&placebo.Error{Reason: placebo.ReasonVersion, Oldest: newest, Newest: newest}); p.Code != want || !p.isFinal() {
			t.Error(newest, p)
		}
	}
}

func TestRead(t *testing.T) {
	file := amneziaServer(t)
	const link = "vless://8a9f7a4e-2d5c-4b11-9a55-0d7c1f0c2f11@203.0.113.10:443?security=reality&type=xhttp&sni=www.example.com&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=ab#My%20server"
	for text, want := range map[string]string{
		"": "link-unknown", "hello": "link-unknown", "https://example.com/": "link-unknown", "placebo://wrong@203.0.113.10": "link-damaged",
		"vless://wrong@203.0.113.10:443": "link-damaged", strings.Replace(link, ":443", "", 1): "link-damaged",
		strings.Replace(link, "xhttp", "carrier-pigeon", 1): "link-unsupported", strings.Replace(link, "pbk=", "pbk=!", 1): "link-damaged",
		strings.Replace(file, "MTU = 1280", "MTU = many", 1): "file-damaged", strings.Replace(file, "Jc", "Jq", 1): "file-unsupported",
		strings.Replace(file, "Endpoint", "# Endpoint", 1): "file-incomplete", file + "[Peer]\nPublicKey = x\n": "file-peers",
	} {
		if _, err := Read(text); CodeOf(err) != want || strings.Contains(err.Error(), "8a9f7a4e") {
			t.Errorf("%.60q: %v, not %s", text, err, want)
		}
	}
	list, err := Read("Your access:\n" + link + "\n" + link + "\n" + placeboServer(t) + "\n")
	if err != nil || len(list) != 2 || list[0].Title != "My server" || list[0].Address != "203.0.113.10:443" || list[0].Protocol != VLESS || list[1].Protocol != Placebo {
		t.Error(list, err)
	}
	if list, err := Read(file); err != nil || len(list) != 1 || list[0].Protocol != AmneziaWG {
		t.Error(list, err)
	}
}

// PLACEBO_SERVERS is a file with links or a file of AmneziaWG: a check with real servers.
func TestRealServers(t *testing.T) {
	path := os.Getenv("PLACEBO_SERVERS")
	if path == "" {
		t.Skip("no servers")
	}
	list := must[[]Found](t)(Read(string(must[[]byte](t)(os.ReadFile(path)))))
	for _, f := range list {
		t.Run(f.Protocol+" "+f.Title, func(t *testing.T) {
			p := newPhone(t, quick(t, Settings{Servers: []Server{{"a", f.Text}}, Chosen: "a"}))
			start := time.Now()
			c, err := p.open("tcp", "speed.cloudflare.com", 80)
			if err != nil {
				t.Fatal(err)
			}
			defer c.Close()
			const size = 20 << 20
			must[int](t)(io.WriteString(c, "GET /__down?bytes="+strconv.Itoa(size)+" HTTP/1.1\r\nHost: speed.cloudflare.com\r\nConnection: close\r\n\r\n"))
			first := make([]byte, 1)
			must[int](t)(c.Read(first))
			opened := time.Since(start)
			n, err := io.Copy(io.Discard, c)
			took := time.Since(start) - opened
			if n < size || err != nil {
				t.Fatal(n, err)
			}
			t.Logf("the first byte after %d ms, then %.0f Mbit/s", opened.Milliseconds(), float64(n)*8/took.Seconds()/1e6)
			if l, err := NewEngine(nil).List(t.Context(), Server{"a", f.Text}, 0); err == nil {
				t.Logf("the list of %s has %d servers", l.Title, len(l.Servers))
			} else {
				t.Log("no list:", err)
			}
		})
	}
}
