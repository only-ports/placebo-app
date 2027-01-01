//go:build linux || darwin

package main

import (
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"syscall"
	"time"
)

const longestPath = 103 // of a socket on macOS, Linux has a little more

// listen opens the socket: for the whole system, or only for the user of this program.
func listen(path string, isShared bool) (net.Listener, error) {
	if len(path) > longestPath {
		return nil, fmt.Errorf("the path of the socket is longer than %d bytes", longestPath)
	}
	folder, mode, closed := filepath.Dir(path), os.FileMode(0o700), os.FileMode(0o077)
	may := isSameUser
	if isShared {
		mode, closed, may = 0o755, 0o022, mayAsk
	}
	if err := os.MkdirAll(folder, mode); err != nil {
		return nil, err
	}
	// Who can write in the folder can put another socket there.
	info, err := os.Stat(folder)
	if err != nil {
		return nil, err
	}
	if s, ok := info.Sys().(*syscall.Stat_t); !ok || int(s.Uid) != os.Geteuid() || info.Mode().Perm()&closed != 0 {
		return nil, fmt.Errorf("the folder %s is open for others", folder)
	}
	if c, err := net.DialTimeout("unix", path, time.Second); err == nil {
		c.Close()
		return nil, errors.New("another one already waits at " + path)
	}
	_ = os.Remove(path) // of one that was killed
	ln, err := net.Listen("unix", path)
	if err != nil {
		return nil, err
	}
	mode = 0o600
	if isShared {
		mode = 0o666
	}
	if err := os.Chmod(path, mode); err != nil {
		ln.Close()
		return nil, err
	}
	return guarded{ln, may}, nil
}

func isSameUser(c *net.UnixConn) bool {
	uid, err := peer(c)
	return err == nil && uid == os.Geteuid()
}

// guarded marks those who may not ask.
type guarded struct {
	net.Listener
	may func(*net.UnixConn) bool
}

func (g guarded) Accept() (net.Conn, error) {
	c, err := g.Listener.Accept()
	if err == nil && !g.may(c.(*net.UnixConn)) {
		return stranger{c}, nil
	}
	return c, err
}

func start(socket string, isHelper bool) error { return runHere(socket, isHelper) }
