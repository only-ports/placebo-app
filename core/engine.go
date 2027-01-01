package core

import (
	"bufio"
	"cmp"
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"slices"
	"sync"
	"time"

	"github.com/only-ports/placebo"
)

// Settings are what a person has chosen.
type Settings struct {
	Servers []Server `json:"servers"` // the first ones are tried first
	Chosen  string   `json:"chosen"`  // id of a server
	GoesOn  bool     `json:"goesOn"`  // to another server when the chosen one does not work
	Sites   []string `json:"sites"`   // that go past the servers
	IsOnly  bool     `json:"only"`    // the other way around: only these sites go through the servers
}

// Phase is what the engine is doing.
type Phase string

const (
	Off        Phase = "off"
	Connecting Phase = "connecting"
	Connected  Phase = "connected"
	Waiting    Phase = "waiting" // nothing has worked, it tries again in a while
	NoNetwork  Phase = "no-network"
)

// Status is everything the screens show.
type Status struct {
	Phase   Phase    `json:"phase"`
	Server  string   `json:"server"`  // id of the one that works or is being tried
	Since   int64    `json:"since"`   // when it was connected
	Took    int64    `json:"took"`    // milliseconds of the last check
	Problem *Problem `json:"problem"` // why it does not work
	In      int64    `json:"in"`
	Out     int64    `json:"out"`
	Sites   []Site   `json:"sites"`
	Paths   []Path   `json:"paths"` // how traffic goes to the server that works
	QUIC    string   `json:"quic"`  // how the network treats HTTP/3: works, slow, blocked, or empty
}

// Event is a line of the journal.
type Event struct {
	At     int64             `json:"at"`
	Code   string            `json:"code"`
	Values map[string]string `json:"values,omitempty"`
}

// times of the engine, tests make them short.
type times struct {
	check   time.Duration // for a server to show that it works
	hurry   time.Duration // the next server is tried without waiting for this one to fail
	silence time.Duration // applications speak and nobody answers
	calm    time.Duration // between checks of a server that has passed one
	again   time.Duration // before everything is tried once more, longer after every failure
	longest time.Duration
	avoid   time.Duration // a server that has stopped working is tried last
	quiet   time.Duration // without traffic, to go back to the chosen server
}

var usualTimes = times{check: 12 * time.Second, hurry: 5 * time.Second, silence: 6 * time.Second, calm: 20 * time.Second,
	again: 3 * time.Second, longest: time.Minute, avoid: 10 * time.Minute, quiet: 5 * time.Second}

// checkPages answer with nothing. They are what phones and browsers ask to see whether there is internet.
var checkPages = []string{"cp.cloudflare.com:80", "www.gstatic.com:80"}

// live is a server that works.
type live struct {
	Server
	way  way
	took time.Duration
	path Path
	quic placebo.QUICState // that was told last
}

// Engine keeps the device connected.
type Engine struct {
	times  times
	tunnel *tunnel
	tell   func() // something has changed

	mu       sync.Mutex
	settings Settings
	status   Status
	isOnline bool
	now      *live
	ready    chan struct{} // closed while there is a server
	kick     chan struct{} // settings or the network have changed
	hasMoved bool
	failed   map[string]time.Time
	journal  []Event
}

// NewEngine makes an engine that is off. The function is called when the status changes and must return soon.
func NewEngine(tell func()) *Engine {
	e := &Engine{times: usualTimes, tell: tell, isOnline: true, ready: make(chan struct{}), kick: make(chan struct{}, 1),
		failed: map[string]time.Time{}, status: Status{Phase: Off}}
	e.tunnel = newTunnel(e.server)
	return e
}

// Set changes the settings, also while the engine works.
func (e *Engine) Set(s Settings) error {
	sites, err := newSiteSet(s.Sites)
	if err != nil {
		return err
	}
	e.tunnel.choose(sites, s.IsOnly)
	e.mu.Lock()
	if s.Chosen != e.settings.Chosen {
		clear(e.failed) // whoever chooses a server wants to see it tried
	}
	for _, server := range s.Servers {
		if !slices.Contains(e.settings.Servers, server) {
			delete(e.failed, server.ID) // it has got another address or key
		}
	}
	e.settings = s
	e.mu.Unlock()
	e.hurry()
	return nil
}

// SetGuard sets a function that tells whether the application behind a new connection may use the tunnel, nil lets
// everything in. An application that the system keeps out can still bind a socket to the interface of the tunnel, and
// would see the address of the server from there.
func (e *Engine) SetGuard(mayEnter func(c Conversation) bool) { e.tunnel.guard.Store(&mayEnter) }

func (e *Engine) hurry() {
	select {
	case e.kick <- struct{}{}:
	default:
	}
}

// Network tells that the device has moved to another network or has none.
func (e *Engine) Network(isOnline bool) {
	e.mu.Lock()
	e.isOnline = isOnline
	if isOnline {
		e.hasMoved = true
		clear(e.failed) // another network may let them through
	}
	e.mu.Unlock()
	if isOnline {
		e.tunnel.moved()
	}
	e.hurry()
}

// Serve carries the traffic of dev until it is closed or ctx ends.
func (e *Engine) Serve(ctx context.Context, dev io.ReadWriteCloser) error {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	context.AfterFunc(ctx, func() { dev.Close() })
	done := make(chan struct{})
	go func() {
		defer close(done)
		e.run(ctx)
	}()
	err := e.tunnel.serve(ctx, dev)
	isAsked := ctx.Err() != nil
	cancel()
	<-done
	e.change(func(s *Status) { *s = Status{Phase: Off} })
	if isAsked {
		return nil
	}
	return err
}

// Status returns what the engine is doing.
func (e *Engine) Status() Status {
	e.mu.Lock()
	s, now := e.status, e.now
	e.mu.Unlock()
	s.Paths = []Path{}
	if now != nil && s.Phase == Connected {
		paths, quic := pathsOf(now)
		s.Paths, s.QUIC = paths, string(quic)
	}
	s.In, s.Out, s.Sites = e.tunnel.in.Load(), e.tunnel.out.Load(), e.tunnel.sites()
	return s
}

// Journal returns the last events, the newest first.
func (e *Engine) Journal() []Event {
	e.mu.Lock()
	defer e.mu.Unlock()
	out := append([]Event{}, e.journal...)
	slices.Reverse(out)
	return out
}

func (e *Engine) note(code string, values ...any) {
	p := problem(code, values...)
	e.mu.Lock()
	defer e.mu.Unlock()
	e.journal = append(e.journal, Event{time.Now().Unix(), code, p.Values})
	e.journal = e.journal[max(0, len(e.journal)-200):]
}

func (e *Engine) change(f func(*Status)) {
	e.mu.Lock()
	f(&e.status)
	e.mu.Unlock()
	if e.tell != nil {
		e.tell()
	}
}

// server returns the way to use now and waits for one.
func (e *Engine) server(ctx context.Context) (way, error) {
	for {
		e.mu.Lock()
		now, ready := e.now, e.ready
		e.mu.Unlock()
		if now != nil {
			return now.way, nil
		}
		select {
		case <-ready:
		case <-ctx.Done():
			return nil, ctx.Err()
		}
	}
}

func (e *Engine) use(l *live) {
	e.mu.Lock()
	old := e.now
	e.now = l
	if l != nil {
		close(e.ready)
	} else if old != nil {
		e.ready = make(chan struct{})
	}
	e.mu.Unlock()
	if old != nil && l == nil {
		old.way.Close()
	}
}

func (e *Engine) look() (s Settings, isOnline bool) {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.settings, e.isOnline
}

// run looks for a server that works and stays with it as long as it does.
func (e *Engine) run(ctx context.Context) {
	defer e.use(nil)
	pause := e.times.again
	var next *live // the chosen server that has come back
	for ctx.Err() == nil {
		if _, isOnline := e.look(); !isOnline && next == nil {
			e.note("no-network")
			e.change(func(s *Status) { *s = Status{Phase: NoNetwork} })
			for isOnline = false; !isOnline && ctx.Err() == nil; _, isOnline = e.look() {
				e.sleep(ctx, time.Hour)
			}
			pause = e.times.again
			continue
		}
		l, err := next, error(nil)
		if next = nil; l == nil {
			l, err = e.search(ctx)
		}
		if ctx.Err() != nil {
			if l != nil {
				l.way.Close()
			}
			return
		}
		if l == nil {
			e.change(func(s *Status) { s.Phase, s.Problem = Waiting, AsProblem(err) })
			if e.sleep(ctx, pause) {
				pause = e.times.again
			} else {
				pause = min(2*pause, e.times.longest)
			}
			continue
		}
		pause = e.times.again
		e.use(l)
		values := []any{"server", l.ID, "took", l.took.Milliseconds()}
		if s, _ := e.look(); s.Chosen != l.ID {
			values = append(values, "instead", s.Chosen)
		}
		e.note("connected", values...)
		e.change(func(s *Status) {
			*s = Status{Phase: Connected, Server: l.ID, Since: time.Now().Unix(), Took: l.took.Milliseconds()}
		})
		next = e.watch(ctx, l)
		e.use(nil)
	}
}

// sleep returns true when it was woken up.
func (e *Engine) sleep(ctx context.Context, d time.Duration) bool {
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-e.kick:
		return true
	case <-timer.C:
	case <-ctx.Done():
	}
	return false
}

// order returns the servers in the order to try them.
func (e *Engine) order() []Server {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.hasMoved = false
	if !e.settings.GoesOn {
		return slices.DeleteFunc(slices.Clone(e.settings.Servers), func(s Server) bool { return s.ID != e.settings.Chosen })
	}
	list := slices.Clone(e.settings.Servers)
	rank := func(s Server) int {
		switch {
		case time.Since(e.failed[s.ID]) < e.times.avoid:
			return 2
		case s.ID != e.settings.Chosen:
			return 1
		}
		return 0
	}
	slices.SortStableFunc(list, func(a, b Server) int { return cmp.Compare(rank(a), rank(b)) })
	return list
}

func (e *Engine) avoid(id string) {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.failed[id] = time.Now()
}

// search tries the servers one after another, without waiting long for each, and returns the first that works.
func (e *Engine) search(ctx context.Context) (*live, error) {
	select {
	case <-e.kick: // the order below is made from the newest settings
	default:
	}
	list := e.order()
	if len(list) == 0 {
		return nil, problem("no-server")
	}
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	type result struct {
		id  string
		l   *live
		err error
	}
	results := make(chan result, len(list))
	waits := 0
	defer func() { // whoever comes later is not needed
		go func(n int) {
			for range n {
				if r := <-results; r.l != nil {
					r.l.way.Close()
				}
			}
		}(waits)
	}()
	var first error
	for next := 0; next < len(list) || waits > 0; {
		var hurry <-chan time.Time
		if next < len(list) {
			s := list[next]
			e.change(func(st *Status) { *st = Status{Phase: Connecting, Server: s.ID, Problem: st.Problem} })
			go func() {
				l, err := e.try(ctx, s)
				results <- result{s.ID, l, err}
			}()
			next++
			waits++
			hurry = time.After(e.times.hurry)
		}
		select {
		case r := <-results:
			waits--
			if r.l != nil {
				for _, s := range list[:next] {
					if s.ID == r.id {
						break
					}
					e.avoid(s.ID)
				}
				return r.l, nil
			}
			e.avoid(r.id)
			p := AsProblem(r.err)
			e.note("failed", "server", r.id, "problem", p.Code)
			if first == nil {
				first = p
			}
		case <-hurry:
		case <-e.kick:
			e.hurry()
			return nil, errors.New("the settings have changed")
		case <-ctx.Done():
			return nil, ctx.Err()
		}
	}
	return nil, first
}

// try opens a server and checks it.
func (e *Engine) try(ctx context.Context, s Server) (*live, error) {
	c, err := parse(s.Text)
	if err != nil {
		return nil, err
	}
	w, err := c.open()
	if err != nil {
		return nil, err
	}
	took, err := check(ctx, w, e.times.check)
	if err != nil {
		w.Close()
		return nil, err
	}
	return &live{Server: s, way: w, took: took, path: c.path()}, nil
}

// check asks for a tiny page through a server.
func check(ctx context.Context, w way, limit time.Duration) (time.Duration, error) {
	ctx, cancel := context.WithTimeout(ctx, limit)
	defer cancel()
	type result struct {
		took time.Duration
		err  error
	}
	results := make(chan result, len(checkPages))
	for i, page := range checkPages {
		go func() {
			if i > 0 { // only when the first one is slow
				select {
				case <-time.After(limit / 4):
				case <-ctx.Done():
				}
			}
			start := time.Now()
			err := ask(ctx, w, page)
			results <- result{time.Since(start), err}
		}()
	}
	var first error
	for range checkPages {
		r := <-results
		if r.err == nil {
			return r.took, nil
		}
		if first == nil {
			first = r.err
		}
		if AsProblem(r.err).isFinal() {
			return 0, r.err
		}
	}
	return 0, first
}

func ask(ctx context.Context, w way, page string) error {
	c, err := w.DialContext(ctx, "tcp", page)
	if err != nil {
		return err
	}
	defer c.Close()
	defer context.AfterFunc(ctx, func() { c.Close() })()
	host, _, _ := net.SplitHostPort(page)
	r, err := http.NewRequest(http.MethodGet, "http://"+host+"/generate_204", nil)
	if err != nil {
		return err
	}
	r.Close = true
	if err := r.Write(c); err != nil {
		return err
	}
	answer, err := http.ReadResponse(bufio.NewReader(c), r)
	if err != nil {
		return err
	}
	return answer.Body.Close()
}

// watch returns when it is time to look for a server again, or with the one to go on with.
func (e *Engine) watch(ctx context.Context, l *live) *live {
	calm := time.Now()
	before, _ := e.look()
	for {
		if e.sleep(ctx, time.Second/2) {
			s, isOnline := e.look()
			isWanted := s.Chosen == l.ID || s.GoesOn && s.Chosen == before.Chosen // a spare stays until somebody chooses
			if !isOnline || !isWanted || !slices.Contains(s.Servers, l.Server) {
				return nil
			}
			e.mu.Lock()
			hasMoved := e.hasMoved
			e.hasMoved = false
			e.mu.Unlock()
			if hasMoved {
				e.note("moved")
				if s.Chosen != l.ID { // another network may let it through, and everything is cut anyway
					return nil
				}
				l.way.Moved()
				if !e.isAlive(ctx, l) {
					return nil
				}
				calm = time.Now()
			}
		}
		if ctx.Err() != nil {
			return nil
		}
		e.tellQUIC(l)
		if chosen := e.chosenAgain(ctx, l); chosen != nil {
			return chosen
		}
		out, in := time.Unix(0, e.tunnel.lastOut.Load()), time.Unix(0, e.tunnel.lastIn.Load())
		isSilent := out.Sub(in) > 0 && time.Since(in) > e.times.silence && time.Since(out) < e.times.silence
		if !isSilent || time.Since(calm) < e.times.calm {
			continue
		}
		if !e.isAlive(ctx, l) {
			if ctx.Err() == nil {
				e.avoid(l.ID)
				e.note("silent", "server", l.ID)
			}
			return nil
		}
		calm = time.Now()
	}
}

// tellQUIC writes down when the network begins to treat HTTP/3 in another way: it explains the speed.
func (e *Engine) tellQUIC(l *live) {
	_, now := pathsOf(l)
	if now == l.quic || now == placebo.QUICUnknown {
		return
	}
	was := l.quic
	l.quic = now
	if now == placebo.QUICWorks && was == placebo.QUICUnknown {
		return // as usual
	}
	e.note("quic-"+string(now), "server", l.ID)
	e.change(func(*Status) {})
}

// chosenAgain returns the chosen server when a spare is in use and is not needed any more. Going back breaks what is open,
// so it waits for a moment without traffic.
func (e *Engine) chosenAgain(ctx context.Context, spare *live) *live {
	e.mu.Lock()
	s, failed := e.settings, e.failed[e.settings.Chosen]
	e.mu.Unlock()
	i := slices.IndexFunc(s.Servers, func(x Server) bool { return x.ID == s.Chosen })
	if i < 0 || s.Chosen == spare.ID || time.Since(failed) < e.times.avoid || time.Since(time.Unix(0, e.tunnel.lastIn.Load())) < e.times.quiet {
		return nil
	}
	l, err := e.try(ctx, s.Servers[i])
	if err != nil {
		e.avoid(s.Chosen)
		return nil
	}
	return l
}

// isAlive checks a server twice: one lost page proves nothing.
func (e *Engine) isAlive(ctx context.Context, l *live) bool {
	for range 2 {
		took, err := check(ctx, l.way, e.times.check/2)
		if err == nil {
			e.change(func(s *Status) { s.Took = took.Milliseconds() })
			return true
		}
		if AsProblem(err).isFinal() || ctx.Err() != nil {
			return false
		}
	}
	return false
}

// List asks a server for everything the access includes. When the server is in use, the open connection is taken: a
// second one with the same key of AmneziaWG would push the first one out. The phone is a number from an older list or 0.
func (e *Engine) List(ctx context.Context, s Server, phone int) (*List, error) {
	c, err := parse(s.Text)
	if err != nil {
		return nil, err
	}
	if c.secret() == nil {
		return nil, problem("no-list")
	}
	e.mu.Lock()
	now := e.now
	e.mu.Unlock()
	if now != nil && now.Server == s {
		return askList(ctx, now.way, c.secret(), phone)
	}
	w, err := c.open()
	if err != nil {
		return nil, err
	}
	defer w.Close()
	return askList(ctx, w, c.secret(), phone)
}

// Checked is what Check has found out.
type Checked struct {
	Took int64  `json:"took"` // milliseconds until a tiny page has come
	By   string `json:"by"`   // HTTP/3 or HTTP/2 when the protocol has a choice
}

// Check tries a server that is not in use.
func Check(ctx context.Context, text string) (Checked, error) {
	c, err := parse(text)
	if err != nil {
		return Checked{}, err
	}
	w, err := c.open()
	if err != nil {
		return Checked{}, err
	}
	defer w.Close()
	took, err := check(ctx, w, usualTimes.check)
	if err != nil {
		return Checked{}, err
	}
	out := Checked{Took: max(1, took.Milliseconds())}
	if p, ok := w.(*placebo.Client); ok {
		out.By = map[bool]string{true: "HTTP/3", false: "HTTP/2"}[p.Status().HTTP3]
	}
	return out, nil
}
