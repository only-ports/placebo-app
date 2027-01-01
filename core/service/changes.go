package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"
)

// changes is what was in the system before us. It is on the disk as long as something of ours is in the system, so the
// next start after a crash can put it back. There is nothing secret in it.
type changes struct {
	// Resolv is /etc/resolv.conf of Linux.
	Resolv *oldFile `json:"resolv,omitempty"`
	// ReversePath has the mode of a filter of Linux for each interface.
	ReversePath map[string]string `json:"reversePath,omitempty"`
	// Services has the DNS servers of each network service of macOS that were set by hand, often none.
	Services map[string][]string `json:"services,omitempty"`
	// Scoped has the routes of macOS that lead our own connections past the tunnel.
	Scoped []scopedRoute `json:"scoped,omitempty"`
	// Rule tells that Windows has our rule for DNS.
	Rule bool `json:"rule,omitempty"`
}

func (c changes) isEmpty() bool {
	return c.Resolv == nil && len(c.ReversePath) == 0 && len(c.Services) == 0 && len(c.Scoped) == 0 && !c.Rule
}

// scopedRoute is a default route only for the sockets that are tied to the interface.
type scopedRoute struct {
	Name    string `json:"name"`
	Gateway string `json:"gateway"`
	Is6     bool   `json:"is6,omitempty"`
}

// record is the file with the changes.
type record struct {
	path string
	changes
}

// load reads what an earlier life has left. A damaged file counts as none: nobody could do anything about it.
func (r *record) load() error {
	r.changes = changes{}
	data, err := os.ReadFile(r.path)
	if errors.Is(err, fs.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	if json.Unmarshal(data, &r.changes) != nil {
		r.changes = changes{}
	}
	return nil
}

// save comes before the change itself, so that a crash between the two does no harm.
func (r *record) save() error {
	if r.isEmpty() {
		if err := os.Remove(r.path); !errors.Is(err, fs.ErrNotExist) {
			return err
		}
		return nil
	}
	data, err := json.Marshal(r.changes)
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(r.path), 0o700); err != nil {
		return err
	}
	fresh := r.path + ".new"
	f, err := os.OpenFile(fresh, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o600)
	if err != nil {
		return err
	}
	_, err = f.Write(data)
	if err := errors.Join(err, f.Sync(), f.Close()); err != nil {
		return err
	}
	return os.Rename(fresh, r.path)
}

// oldFile is a file as it was: a link, a text or nothing.
type oldFile struct {
	Link     string      `json:"link,omitempty"`
	Text     string      `json:"text,omitempty"`
	Mode     fs.FileMode `json:"mode,omitempty"`
	IsAbsent bool        `json:"absent,omitempty"`
}

// resolv is /etc/resolv.conf: where programs of Linux read which DNS server to ask. Others write it too, for example
// when the network changes.
type resolv struct {
	path string
	r    *record
}

const resolvHead = "# Placebo is on and answers DNS itself. What was here comes back when it is turned off.\n"

func (f resolv) now() (oldFile, error) {
	link, err := os.Readlink(f.path)
	if err != nil {
		link = ""
	}
	info, err := os.Stat(f.path)
	if errors.Is(err, fs.ErrNotExist) {
		return oldFile{Link: link, IsAbsent: link == ""}, nil
	}
	if err != nil {
		return oldFile{}, err
	}
	text, err := os.ReadFile(f.path)
	return oldFile{Link: link, Text: string(text), Mode: info.Mode().Perm()}, err
}

func (f oldFile) isOurs() bool { return f.Link == "" && strings.HasPrefix(f.Text, resolvHead) }

// before is the file of the others.
func (f resolv) before() (oldFile, error) {
	old := f.r.Resolv
	if old == nil {
		return f.now()
	}
	if old.Link == "" {
		return *old, nil
	}
	target := old.Link // the one who writes it goes on
	if !filepath.IsAbs(target) {
		target = filepath.Join(filepath.Dir(f.path), target)
	}
	if text, err := os.ReadFile(target); err == nil {
		return oldFile{Link: old.Link, Text: string(text), Mode: old.Mode}, nil
	}
	return *old, nil
}

// servers returns the addresses in the file.
func (f oldFile) servers() (out []string) {
	for line := range strings.Lines(f.Text) {
		if words := strings.Fields(line); len(words) > 1 && words[0] == "nameserver" {
			out = append(out, words[1])
		}
	}
	return out
}

// take puts our file there. When somebody has written another one since, that is what comes back in the end.
func (f resolv) take(server string) error {
	now, err := f.now()
	if err != nil || now.isOurs() {
		return err
	}
	if old := f.r.Resolv; old == nil || old.Link == "" || now.Link != "" { // behind a link the newest is there anyway
		f.r.Resolv = &now
		if err := f.r.save(); err != nil {
			return err
		}
	}
	ours := []byte(resolvHead + "nameserver " + server + "\n")
	if now.Link == "" {
		return f.write(ours, 0o644)
	}
	return replace(f.path, func(fresh string) error { return os.WriteFile(fresh, ours, 0o644) })
}

// write keeps the file and its owner. In a container it is impossible to put another one there.
func (f resolv) write(text []byte, mode fs.FileMode) error {
	if err := os.WriteFile(f.path, text, mode); err != nil {
		return err
	}
	return os.Chmod(f.path, mode)
}

func (f resolv) putBack() error {
	old := f.r.Resolv
	if old == nil {
		return nil
	}
	now, err := f.now()
	if err != nil {
		return err
	}
	if now.isOurs() || now.IsAbsent { // else somebody has put a newer one there
		switch {
		case old.IsAbsent:
			err = os.Remove(f.path)
		case old.Link != "":
			err = replace(f.path, func(fresh string) error { return os.Symlink(old.Link, fresh) })
		default:
			err = f.write([]byte(old.Text), old.Mode)
		}
		if err != nil && !errors.Is(err, fs.ErrNotExist) {
			return err
		}
	}
	f.r.Resolv = nil
	return f.r.save()
}

// replace makes a file next to the old one and moves it there, so that there is always one.
func replace(path string, create func(fresh string) error) error {
	fresh := path + ".placebo"
	_ = os.Remove(fresh)
	err := create(fresh)
	if err == nil {
		err = os.Rename(fresh, path)
	}
	if err != nil {
		_ = os.Remove(fresh)
	}
	return err
}

// run gives the input to a tool of the system and returns what it has said. Tests put another one here.
var run = func(input, name string, args ...string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	c := exec.CommandContext(ctx, name, args...)
	c.Env = append(os.Environ(), "LC_ALL=C")
	c.Stdin = strings.NewReader(input)
	out, err := c.CombinedOutput()
	if err != nil {
		said := string(bytes.TrimSpace(out))
		if said == "" {
			said = err.Error()
		}
		return string(out), errors.New(filepath.Base(name) + ": " + strings.Join(strings.Fields(said), " "))
	}
	return string(out), nil
}
