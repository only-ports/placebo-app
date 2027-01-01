package core

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"sync"
	"time"
)

const (
	answerLife  = time.Minute
	manyAnswers = 4096
	nextDNS     = 700 * time.Millisecond // another DNS server is asked too when the first is slow
)

// lookup finds addresses of names inside of a tunnel, or past it, and remembers them for a while.
type lookup struct {
	kind      string // ip4 or ip6
	servers   []*net.Resolver
	isOutside bool

	mu      sync.Mutex
	answers map[string]remembered
}

type remembered struct {
	ip    netip.Addr
	until time.Time
}

func newLookup(kind string, servers []netip.Addr, connect func(context.Context, string, netip.AddrPort) (net.Conn, error)) *lookup {
	l := &lookup{kind: kind, answers: map[string]remembered{}}
	for _, ip := range servers {
		l.servers = append(l.servers, &net.Resolver{PreferGo: true, Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
			return connect(ctx, network, netip.AddrPortFrom(ip, 53))
		}})
	}
	return l
}

func (l *lookup) find(ctx context.Context, name string) (netip.Addr, error) {
	l.mu.Lock()
	old := l.answers[name]
	l.mu.Unlock()
	if time.Now().Before(old.until) {
		return old.ip, nil
	}
	ip, err := l.ask(ctx, name)
	if err != nil {
		return ip, err
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if len(l.answers) >= manyAnswers {
		clear(l.answers)
	}
	l.answers[name] = remembered{ip, time.Now().Add(answerLife)}
	return ip, nil
}

func (l *lookup) ask(ctx context.Context, name string) (netip.Addr, error) {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	type answer struct {
		ip  netip.Addr
		err error
	}
	answers := make(chan answer, len(l.servers))
	for i, server := range l.servers {
		go func() {
			select {
			case <-time.After(time.Duration(i) * nextDNS):
			case <-ctx.Done():
			}
			ips, err := server.LookupNetIP(ctx, l.kind, name+".")
			if err != nil {
				answers <- answer{err: err}
				return
			}
			if l.isOutside && fakeNet.Contains(ips[0].Unmap()) { // a server on this computer has asked us
				answers <- answer{err: errors.New("the DNS server is inside of the tunnel")}
				return
			}
			answers <- answer{ip: ips[0].Unmap()}
		}()
	}
	var last error
	for range l.servers {
		a := <-answers
		var no *net.DNSError
		if a.err == nil || errors.As(a.err, &no) && no.IsNotFound {
			return a.ip, a.err
		}
		last = a.err
	}
	return netip.Addr{}, last
}
