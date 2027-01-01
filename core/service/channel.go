package main

import (
	"bufio"
	"bytes"
	"encoding/json"
	"errors"
	"io"
	"net"
	"time"

	"github.com/only-ports/placebo-app/core"
)

// A window asks one question over each connection: a line {"method":"...","args":{...}}. The answer is a line with one
// JSON document, then the connection is closed. An error is {"problem":{"code":"...","values":{...}}}. A window has to
// stop reading at the end of the line: Windows sometimes never tells the other side that a connection was closed.

const (
	largestQuestion = 8 << 20 // a file with settings goes through here
	manyQuestions   = 64      // at the same time
	manyStrangers   = 8
)

// patience is for a client to send its question and to take the answer, tests make it short.
var patience = 5 * time.Second

type question struct {
	Method string          `json:"method"`
	Args   json.RawMessage `json:"args"`
}

// stranger is a client who may not ask, see mayAsk. Everybody hears the same: {"problem":{"code":"no-rights"}}.
type stranger struct{ net.Conn }

type channel struct{ tunnel *tunnel }

// serve works until ln is closed.
func (c *channel) serve(ln net.Listener) {
	places, strangers := make(chan struct{}, manyQuestions), make(chan struct{}, manyStrangers)
	for {
		client, err := ln.Accept()
		if errors.Is(err, net.ErrClosed) {
			return
		}
		if err != nil { // no free descriptors, for example
			time.Sleep(100 * time.Millisecond)
			continue
		}
		place := places
		if _, is := client.(stranger); is {
			place = strangers
			if len(strangers) == manyStrangers { // they must not be in the way of the others
				client.Close()
				continue
			}
		}
		place <- struct{}{}
		go func() {
			defer func() { <-place }()
			defer client.Close()
			c.talk(client)
		}()
	}
}

func (c *channel) talk(client net.Conn) {
	_ = client.SetDeadline(time.Now().Add(patience))
	line, err := readLine(client)
	isTooLong := errors.Is(err, errTooLong)
	if err != nil && !isTooLong {
		return // nobody waits for an answer any more
	}
	var answer []byte
	_, isStranger := client.(stranger)
	switch {
	case isStranger:
		answer = core.Answer(nil, problem("no-rights"))
	case isTooLong:
		answer = core.Wrong("the question is too long")
	default:
		_ = client.SetDeadline(time.Time{}) // some answers take long
		answer = c.answer(line)
	}
	_ = client.SetDeadline(time.Now().Add(patience))
	if _, err := client.Write(append(answer, '\n')); err != nil || !isTooLong {
		return
	}
	// It reads the answer only after it has sent everything, and closing before that would take the answer away.
	if half, ok := client.(interface{ CloseWrite() error }); ok {
		_ = half.CloseWrite()
	}
	_, _ = io.CopyN(io.Discard, client, 16*largestQuestion)
}

var errTooLong = errors.New("too long")

// readLine takes the end of the input for the end of the line too.
func readLine(r io.Reader) ([]byte, error) {
	line, err := bufio.NewReaderSize(io.LimitReader(r, largestQuestion+1), 4<<10).ReadBytes('\n')
	switch {
	case len(line) > largestQuestion:
		return line, errTooLong
	case errors.Is(err, io.EOF) && len(bytes.TrimSpace(line)) > 0:
		err = nil
	}
	return line, err
}

func problem(code string, values ...string) error {
	p := &core.Problem{Code: code}
	if len(values) > 0 {
		p.Values = map[string]string{values[0]: values[1]}
	}
	return p
}

func (c *channel) answer(line []byte) []byte {
	var q question
	if json.Unmarshal(line, &q) != nil { // the error would repeat a part of the question, and that may be a secret
		return core.Wrong("this is not a question in JSON")
	}
	switch q.Method { // the rest does not depend on where the core runs
	case "about":
		return core.Answer(struct {
			Version   string `json:"version"`
			CanTunnel bool   `json:"canTunnel"`
		}{version, c.tunnel.may}, nil)
	case "start":
		return core.Answer(struct{}{}, c.tunnel.start())
	case "stop":
		return core.Answer(struct{}{}, c.tunnel.stop())
	}
	return c.tunnel.remote.Ask(q.Method, q.Args)
}
