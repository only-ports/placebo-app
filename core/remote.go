package core

import (
	"context"
	"encoding/json"
	"io"
	"sync"
	"time"
)

// Remote is the engine for a window written in another language: every answer is JSON in UTF-8. The app for Android and
// the service for computers are two ways to call it.
type Remote struct {
	*Engine

	mu      sync.Mutex
	version int
	news    chan struct{}
	stop    context.CancelFunc
	stopped chan struct{}
}

// NewRemote makes an engine that is off.
func NewRemote() *Remote {
	r := &Remote{news: make(chan struct{})}
	r.Engine = NewEngine(r.changed)
	return r
}

func (r *Remote) changed() {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.version++
	close(r.news)
	r.news = make(chan struct{})
}

// Answer returns v as JSON, or what the error means for a person.
func Answer(v any, err error) []byte {
	if err != nil {
		v = map[string]any{"problem": AsProblem(err)}
	}
	data, _ := json.Marshal(v)
	return data
}

// question has what belongs to any of the questions.
type question struct {
	Text     string            `json:"text"`
	Texts    []string          `json:"texts"`
	ID       string            `json:"id"`
	Phone    int               `json:"phone"`
	Seen     int               `json:"seen"`
	Wait     int               `json:"wait"` // milliseconds
	Settings *Settings         `json:"settings"`
	Files    map[string]string `json:"files"`
	Data     []byte            `json:"data"` // in base64
	Password string            `json:"password"`
}

const longestWait = time.Minute

// Wrong is the answer to a question that makes no sense. That is a mistake in a program and not of a person.
func Wrong(detail string) []byte { return Answer(nil, problem("request-wrong", "detail", detail)) }

// Ask answers the questions of a window. The arguments are JSON, and so is the answer.
func (r *Remote) Ask(method string, args []byte) []byte {
	var q question
	if len(args) > 0 && json.Unmarshal(args, &q) != nil { // the error would repeat a part of it, and that may be a secret
		return Wrong("the arguments are not what was expected")
	}
	ctx := context.Background()
	switch method {
	case "read":
		found, err := Read(q.Text)
		return Answer(map[string]any{"servers": found}, err)
	case "site":
		site, err := CleanSite(q.Text)
		return Answer(map[string]any{"site": site}, err)
	case "sites":
		good, wrong := CleanSites(q.Texts)
		return Answer(map[string]any{"sites": good, "wrong": wrong}, nil)
	case "check":
		return Answer(Check(ctx, q.Text))
	case "list":
		list, err := r.List(ctx, Server{ID: q.ID, Text: q.Text}, q.Phone)
		return Answer(map[string]any{"list": list}, err)
	case "set":
		if q.Settings == nil {
			return Wrong("no settings")
		}
		return Answer(struct{}{}, r.Set(*q.Settings))
	case "pack":
		data, err := Pack(q.Files, q.Password)
		return Answer(map[string]any{"data": data}, err)
	case "unpack":
		files, err := Unpack(q.Data, q.Password)
		return Answer(map[string]any{"files": files}, err)
	case "network":
		return Answer(Interface(), nil)
	case "status":
		return r.status(q.Seen, min(time.Duration(max(q.Wait, 0))*time.Millisecond, longestWait))
	case "journal":
		return Answer(r.Journal(), nil)
	}
	return Wrong("there is no such method")
}

// status waits until something has changed since the given version, but not longer than wait.
func (r *Remote) status(seen int, wait time.Duration) []byte {
	r.mu.Lock()
	now, change := r.version, r.news
	r.mu.Unlock()
	if now == seen {
		select {
		case <-change:
		case <-time.After(wait):
		}
	}
	r.mu.Lock()
	now = r.version
	r.mu.Unlock()
	return Answer(struct {
		Version int `json:"version"`
		Status
	}{now, r.Status()}, nil)
}

// Start carries the traffic of dev until Stop and takes it for itself. What it returns is closed when that has ended,
// also when dev has broken.
func (r *Remote) Start(dev io.ReadWriteCloser) <-chan struct{} {
	r.Stop()
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	r.mu.Lock()
	r.stop, r.stopped = cancel, done
	r.mu.Unlock()
	go func() {
		defer close(done)
		_ = r.Serve(ctx, dev)
	}()
	return done
}

// Stop returns when nothing of the tunnel is left.
func (r *Remote) Stop() {
	r.mu.Lock()
	cancel, done := r.stop, r.stopped
	r.stop = nil
	r.mu.Unlock()
	if cancel != nil {
		cancel()
		<-done
	}
}
