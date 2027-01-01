package main

import (
	"encoding/json"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"

	"github.com/only-ports/placebo-app/core"
)

// What the tests with a real interface have in common: in a container with try_linux_test.go, and on a computer that
// nobody needs afterwards with try_computer_test.go.

// program is the service as it is on a computer.
type program struct {
	*exec.Cmd
	t *testing.T
}

func startProgram(t *testing.T, folder string) *program {
	t.Helper()
	p := &program{exec.Command(filepath.Join(folder, programFile), "run"), t}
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
	p.ask("set", map[string]any{"settings": core.Settings{Servers: []core.Server{{ID: "a", Text: server}}, Chosen: "a", Sites: directSites}}, nil)
	p.ask("start", nil, nil)
	p.waitFor(core.Connected)
}

// get is an ordinary program.
func get(address string) string {
	c := exec.Command("curl", "-s", "-m", "10", address)
	if c.Err != nil {
		c = exec.Command("wget", "-q", "-T", "5", "-O", "-", address)
	}
	out, err := c.Output()
	if err != nil {
		return "failed: " + err.Error()
	}
	return string(out)
}

func placeboLink(t *testing.T, folder string) string {
	link, err := os.ReadFile(folder + "/world/placebo")
	if err != nil {
		t.Fatal(err)
	}
	return string(link)
}
