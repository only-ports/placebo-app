package core

import (
	"bufio"
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/netip"
	"time"
)

// A server of Hopium tells everything an access includes, so that a new port or a new server comes to the phone by itself.
// It is asked inside of the connection, at an address that leads nowhere on the internet.
var listServer = netip.MustParseAddr("192.0.0.8")

const (
	listTime    = 15 * time.Second
	largestList = 1 << 20
	mostServers = 100
)

// List is what an access includes now.
type List struct {
	ID      string   `json:"id"`
	Title   string   `json:"title"`
	Until   string   `json:"until"` // the last day, or empty
	Phone   int      `json:"phone"` // whose files of AmneziaWG are in it
	This    string   `json:"this"`  // the server that was asked
	Servers []Listed `json:"servers"`
}

// Listed is a server in a list. Its id stays when the settings change.
type Listed struct {
	ID       string `json:"id"`
	Title    string `json:"title"`
	Protocol string `json:"protocol"`
	Address  string `json:"address"`
	Text     string `json:"text"`
}

func proof(secret []byte) string {
	h := hmac.New(sha256.New, secret)
	h.Write([]byte("list of servers"))
	return hex.EncodeToString(h.Sum(nil))
}

func askList(ctx context.Context, w way, secret []byte, phone int) (*List, error) {
	ctx, cancel := context.WithTimeout(ctx, listTime)
	defer cancel()
	c, err := w.DialContext(ctx, "tcp", netip.AddrPortFrom(listServer, 80).String())
	if err != nil {
		if isAboutAddress(err) {
			return nil, problem("no-list") // an ordinary server
		}
		return nil, err
	}
	defer c.Close()
	defer context.AfterFunc(ctx, func() { c.Close() })()
	path := "http://" + listServer.String() + "/list"
	if phone > 0 {
		path += fmt.Sprint("?phone=", phone)
	}
	r, err := http.NewRequest(http.MethodGet, path, nil)
	if err != nil {
		return nil, err
	}
	r.Close = true
	r.Header.Set("Authorization", "Bearer "+proof(secret))
	if err := r.Write(c); err != nil {
		return nil, err
	}
	answer, err := http.ReadResponse(bufio.NewReader(c), r)
	if err != nil {
		return nil, err
	}
	defer answer.Body.Close()
	if answer.StatusCode != http.StatusOK {
		return nil, problem("no-list")
	}
	data, err := io.ReadAll(io.LimitReader(answer.Body, largestList))
	if err != nil {
		return nil, err
	}
	var l List
	if json.Unmarshal(data, &l) != nil || l.ID == "" || len(l.Servers) > mostServers {
		return nil, problem("no-list")
	}
	known := []Listed{}
	for _, s := range l.Servers {
		c, err := parse(s.Text)
		if err != nil || s.ID == "" {
			continue // of a protocol that a newer app knows
		}
		f := c.found()
		known = append(known, Listed{s.ID, s.Title, f.Protocol, f.Address, f.Text})
	}
	if len(known) == 0 {
		return nil, problem("no-list") // never a reason to forget the servers that are there
	}
	l.Servers = known
	return &l, nil
}
