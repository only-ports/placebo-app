package core

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"strings"
	"time"

	"golang.org/x/net/dns/dnsmessage"
)

const (
	farDNS     = "1.1.1.1:53" // asked through the server, for everything that is not an address
	fakeTTL    = 60
	dnsTimeout = 10 * time.Second
	typeSVCB   = dnsmessage.Type(64)
	typeHTTPS  = dnsmessage.Type(65)
)

// answer replies to one DNS message, or returns nil for garbage.
func (t *tunnel) answer(ctx context.Context, query []byte) []byte {
	var p dnsmessage.Parser
	h, err := p.Start(query)
	if err != nil || h.Response {
		return nil
	}
	q, err := p.Question()
	if err != nil {
		return nil
	}
	reply := dnsmessage.Message{
		Header:    dnsmessage.Header{ID: h.ID, Response: true, OpCode: h.OpCode, RecursionDesired: h.RecursionDesired, RecursionAvailable: true},
		Questions: []dnsmessage.Question{q},
	}
	name := strings.ToLower(strings.TrimSuffix(q.Name.String(), "."))
	switch {
	case !strings.Contains(name, ".") || strings.HasSuffix(name, ".local") || name == "use-application-dns.net":
		// The last one asks browsers not to go around this DNS.
		reply.RCode = dnsmessage.RCodeNameError
	case q.Type == dnsmessage.TypeA:
		reply.Answers = []dnsmessage.Resource{{
			Header: dnsmessage.ResourceHeader{Name: q.Name, Type: q.Type, Class: q.Class, TTL: fakeTTL},
			Body:   &dnsmessage.AResource{A: t.names.addr(name).As4()},
		}}
	case q.Type == dnsmessage.TypeAAAA || q.Type == typeSVCB || q.Type == typeHTTPS:
		// Empty: the IPv4 answer is enough, and hints with addresses would go around it.
	default:
		if out, err := t.ask(ctx, query); err == nil {
			return out
		}
		reply.RCode = dnsmessage.RCodeServerFailure
	}
	out, err := reply.Pack()
	if err != nil {
		return nil
	}
	return out
}

// ask gives a question to a DNS server behind ours, over TCP: the same message after its length.
func (t *tunnel) ask(ctx context.Context, query []byte) ([]byte, error) {
	ctx, cancel := context.WithTimeout(ctx, dnsTimeout)
	defer cancel()
	c, err := t.far(ctx, "tcp", farDNS)
	if err != nil {
		return nil, err
	}
	defer c.Close()
	defer context.AfterFunc(ctx, func() { c.Close() })()
	if err := writeDNS(c, query); err != nil {
		return nil, err
	}
	return readDNS(c)
}

func writeDNS(w io.Writer, m []byte) error {
	if len(m) > 1<<16-1 {
		return errors.New("the DNS message is too long")
	}
	_, err := w.Write(append(binary.BigEndian.AppendUint16(nil, uint16(len(m))), m...))
	return err
}

func readDNS(r io.Reader) ([]byte, error) {
	var size [2]byte
	if _, err := io.ReadFull(r, size[:]); err != nil {
		return nil, err
	}
	m := make([]byte, binary.BigEndian.Uint16(size[:]))
	_, err := io.ReadFull(r, m)
	return m, err
}

func (t *tunnel) serveDNS(ctx context.Context, c net.Conn) {
	defer c.Close()
	for {
		_ = c.SetDeadline(time.Now().Add(dnsTimeout))
		q, err := readDNS(c)
		if err != nil {
			return
		}
		a := t.answer(ctx, q)
		if a == nil || writeDNS(c, a) != nil {
			return
		}
	}
}
