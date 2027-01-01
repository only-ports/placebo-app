package main

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
)

const (
	programName = "placebo-service"
	unitName    = "placebo.service"
	unitPath    = "/etc/systemd/system/" + unitName
)

// In some systems a group may write into /usr/local, then the second one is used.
var homes = []string{"/usr/local/libexec/placebo", "/opt/placebo"}

// The service needs root to write /etc/resolv.conf, but of the powers of root only two for the network.
const unit = `[Unit]
Description=Placebo, the tunnel for the whole system
Wants=network.target
After=network.target dbus.socket systemd-resolved.service

[Service]
ExecStart=PROGRAM run
Restart=on-failure
RestartSec=1
TimeoutStopSec=25
RuntimeDirectory=placebo
StateDirectory=placebo
StateDirectoryMode=0700
CapabilityBoundingSet=CAP_NET_ADMIN CAP_NET_RAW
NoNewPrivileges=yes
ProtectHome=yes
PrivateTmp=yes

[Install]
WantedBy=multi-user.target
`

func install() error {
	if os.Geteuid() != 0 {
		return errRoot
	}
	if _, err := os.Stat("/run/systemd/system"); err != nil {
		return errors.New("there is no systemd, start placebo-service run by your own means")
	}
	path, err := settle(homes...)
	if err != nil {
		return err
	}
	if err := os.WriteFile(unitPath, []byte(strings.ReplaceAll(unit, "PROGRAM", path)), 0o644); err != nil {
		return err
	}
	for _, args := range [][]string{{"daemon-reload"}, {"enable", unitName}, {"restart", unitName}} {
		if _, err := run("", "systemctl", args...); err != nil {
			return err
		}
	}
	return waitForAnswer(usualSocket())
}

func uninstall() error {
	if os.Geteuid() != 0 {
		return errRoot
	}
	if _, err := os.Stat(unitPath); err == nil {
		if _, err := run("", "systemctl", "disable", "--now", unitName); err != nil {
			return err
		}
	}
	c := newComputer()
	if err := c.putBack(); err != nil {
		return err
	}
	err := removeAll(append(homes, unitPath, filepath.Dir(c.r.path), filepath.Dir(usualSocket()))...)
	_, _ = run("", "systemctl", "daemon-reload")
	return err
}
