package main

import (
	"encoding/json"
	"errors"
	"io"
	"net"
	"os"
	"time"
)

// The service has full rights, so it must not run a file that somebody without them can replace. That is why install
// takes a copy into a folder that only root or administrators can change. A window calls install through the question of
// the system for these rights and sees only how it ends: 0 when the service answers, or a line about the reason.

const startTime = 30 * time.Second // for the service to stop or to answer

// copyFile puts a file under another name at once, so that there is never a half of it.
func copyFile(from, to string) error {
	in, err := os.Open(from)
	if err != nil {
		return err
	}
	defer in.Close()
	fresh := to + ".new"
	_ = os.Remove(fresh)
	out, err := os.OpenFile(fresh, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o755)
	if err != nil {
		return err
	}
	_, err = io.Copy(out, in)
	if err = errors.Join(err, out.Chmod(0o755), out.Sync(), out.Close()); err == nil {
		err = os.Rename(fresh, to)
	}
	if err != nil {
		_ = os.Remove(fresh)
	}
	return err
}

// waitForAnswer returns when the service at the socket is the one that was just installed.
func waitForAnswer(socket string) error {
	last := errors.New("no answer")
	for end := time.Now().Add(startTime); time.Now().Before(end); time.Sleep(200 * time.Millisecond) {
		running, err := askVersion(socket)
		if err == nil && running == version {
			return nil
		}
		if err == nil {
			err = errors.New("version " + running + " is running")
		}
		last = err
	}
	return errors.New("the service does not start: " + last.Error())
}

func askVersion(socket string) (string, error) {
	c, err := net.DialTimeout("unix", socket, time.Second)
	if err != nil {
		return "", err
	}
	defer c.Close()
	_ = c.SetDeadline(time.Now().Add(patience))
	if _, err := io.WriteString(c, `{"method":"about"}`+"\n"); err != nil {
		return "", err
	}
	data, err := io.ReadAll(c)
	if err != nil {
		return "", err
	}
	var about struct{ Version string }
	if err := json.Unmarshal(data, &about); err != nil || about.Version == "" {
		return "", errors.New("the socket belongs to another program")
	}
	return about.Version, nil
}
