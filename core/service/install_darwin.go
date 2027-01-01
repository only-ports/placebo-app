package main

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"time"
)

const (
	programName = "placebo-service"
	label       = "io.github.only-ports.placebo.service"
	plistPath   = "/Library/LaunchDaemons/" + label + ".plist"
	logPath     = "/var/log/placebo-service.log"
)

// The first one is as on Linux. Homebrew on old computers gives parts of /usr/local to a user, then the second is used.
var homes = []string{"/usr/local/libexec/placebo", "/Library/PrivilegedHelperTools/" + label}

const plist = `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<key>Label</key><string>` + label + `</string>
	<key>ProgramArguments</key><array><string>PROGRAM</string><string>run</string></array>
	<key>RunAtLoad</key><true/>
	<key>KeepAlive</key><true/>
	<key>ExitTimeOut</key><integer>25</integer>
	<key>ProcessType</key><string>Interactive</string>
	<key>StandardErrorPath</key><string>` + logPath + `</string>
</dict>
</plist>
`

func install() error {
	if os.Geteuid() != 0 {
		return errRoot
	}
	if err := stopService(); err != nil {
		return err
	}
	path, err := settle(homes...)
	if err != nil {
		return err
	}
	if err := os.WriteFile(plistPath, []byte(strings.ReplaceAll(plist, "PROGRAM", path)), 0o644); err != nil {
		return err
	}
	_, _ = run("", "/bin/launchctl", "enable", "system/"+label)
	if _, err := run("", "/bin/launchctl", "bootstrap", "system", plistPath); err != nil {
		return err
	}
	return waitForAnswer(usualSocket())
}

// stopService waits until the service is gone: launchd does not take a new one before that.
func stopService() error {
	for end := time.Now().Add(startTime); time.Now().Before(end); time.Sleep(200 * time.Millisecond) {
		if _, err := run("", "/bin/launchctl", "print", "system/"+label); err != nil {
			return nil // there is none
		}
		_, _ = run("", "/bin/launchctl", "bootout", "system/"+label)
	}
	return errors.New("the old service does not stop")
}

func uninstall() error {
	if os.Geteuid() != 0 {
		return errRoot
	}
	if err := stopService(); err != nil {
		return err
	}
	c := newComputer()
	if err := c.putBack(); err != nil {
		return err
	}
	return removeAll(append(homes, plistPath, logPath, filepath.Dir(c.r.path), filepath.Dir(usualSocket()))...)
}
