// Package core is what the app does on every platform: it reads links, connects to a server by Placebo, VLESS or
// AmneziaWG, takes the traffic of the whole device and moves on to another server when one is blocked.
package core

import (
	"context"
	"encoding/base64"
	"net"
	"strings"
)

// Server is a way out of the network: what a person has pasted or scanned.
type Server struct {
	ID   string `json:"id"`
	Text string `json:"text"` // a link or the whole file of AmneziaWG, a secret
}

// Found is a server that was read from a text.
type Found struct {
	Title    string `json:"title"` // may be empty, a file has no name inside
	Protocol string `json:"protocol"`
	Address  string `json:"address"` // host:port
	Text     string `json:"text"`
}

// Protocols that a server can have.
const (
	Placebo   = "placebo"
	VLESS     = "vless"
	AmneziaWG = "amneziawg"
)

// way carries connections through one server. A name in an address is resolved behind the server.
type way interface {
	DialContext(ctx context.Context, network, address string) (net.Conn, error)
	// Moved tells that the device is in another network.
	Moved()
	Close() error
}

// splicer is a way that is faster when it gets the whole connection of an application.
type splicer interface {
	Splice(ctx context.Context, app net.Conn, network, address string) error
}

// Path is a part of what a server carries.
type Path struct {
	Name string `json:"name"` // like HTTP/3
	Over string `json:"over"` // TCP or UDP
	In   int64  `json:"in"`   // on the wire, 0 when it is not counted
	Out  int64  `json:"out"`
}

// config is a text that was understood.
type config interface {
	found() Found
	open() (way, error)
	// path tells how traffic goes when there is only one way to go, a client of Placebo tells it by itself.
	path() Path
	// secret is the key that proves to the server who we are, or nil when a list can not be asked for, see list.go.
	secret() []byte
}

// parse reads one server.
func parse(text string) (config, error) {
	text = strings.TrimSpace(text)
	scheme, _, _ := strings.Cut(text, "://")
	switch {
	case strings.EqualFold(scheme, Placebo):
		return parsePlacebo(text)
	case strings.EqualFold(scheme, VLESS):
		return parseVLESS(text)
	case strings.Contains(text, "[Interface]"):
		return parseAmneziaWG(text)
	}
	return nil, problem("link-unknown")
}

// Read finds the servers in a text: a file of AmneziaWG or links, one in a line. When some lines are links and others
// are not, the others are skipped.
func Read(text string) ([]Found, error) {
	parts := []string{text}
	if !strings.Contains(text, "[Interface]") {
		parts = strings.Fields(text)
	}
	var out []Found
	first := error(problem("link-unknown"))
	seen := map[string]bool{}
	for _, part := range parts {
		c, err := parse(part)
		switch {
		case err != nil:
			if CodeOf(first) == "link-unknown" {
				first = err
			}
		case !seen[c.found().Text]:
			seen[c.found().Text] = true
			out = append(out, c.found())
		}
	}
	if out == nil {
		if inside, ok := unwrap(text); ok {
			return Read(inside)
		}
		return nil, first
	}
	return out, nil
}

// unwrap opens a list of links that is written in base64, as most panels give it.
func unwrap(text string) (string, bool) {
	s := strings.NewReplacer("-", "+", "_", "/", "=", "").Replace(strings.Join(strings.Fields(text), ""))
	data, err := base64.RawStdEncoding.DecodeString(s)
	return string(data), err == nil && strings.Contains(string(data), "://")
}
