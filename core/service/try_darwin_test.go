package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
	"testing"
	"time"
)

const programFile = "placebo-service"

func shell(t *testing.T, line string) string { t.Helper(); return tool(t, "/bin/sh", "-c", line) }

// snapshot is everything about the network that the service could have changed.
func snapshot(t *testing.T) string {
	t.Helper()
	return shell(t, `networksetup -listallnetworkservices | tail -n +2 | while read -r s; do echo "$s: $(networksetup -getdnsservers "$s" | tr '\n' ' ')"; done
		netstat -rn | awk '$1 == "default" || /utun/ {print $1, $2, $4}' | sort; ifconfig -l
		grep nameserver /etc/resolv.conf; ls /var/db/placebo 2>/dev/null || true`)
}

func find(t *testing.T, name string) string {
	return shell(t, "dscacheutil -q host -a name "+name)
}

func wayTo(t *testing.T, ip string) string { return shell(t, "route -n get "+ip) }

func isOurs(way string) bool { return strings.Contains(way, "interface: utun") }

func primary(t *testing.T) string {
	t.Helper()
	p, err := see(newComputer(), 0)
	if err != nil || p.Four.Name == "" {
		t.Fatal(p, err)
	}
	return p.Four.Name
}

// capture looks at the cable. The result has the packets as text.
func capture(t *testing.T) func() string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "seen")
	f, err := os.Create(path)
	if err != nil {
		t.Fatal(err)
	}
	c := exec.Command("/usr/sbin/tcpdump", "-l", "-n", "-i", primary(t), "port 53 or host 203.0.113.7")
	c.Stdout = f
	if err := c.Start(); err != nil {
		t.Fatal(err)
	}
	time.Sleep(time.Second)
	return func() string {
		_ = c.Process.Signal(syscall.SIGINT)
		_ = c.Wait()
		f.Close()
		data, _ := os.ReadFile(path)
		return string(data)
	}
}

func killService(t *testing.T) { shell(t, "launchctl kill SIGKILL system/"+label) }

func leftovers() string {
	out, _ := exec.Command("/bin/sh", "-c", "ls -d "+plistPath+" "+logPath+" /var/db/placebo /var/run/placebo '"+strings.Join(homes, "' '")+"' 2>/dev/null; launchctl print system/"+label+" 2>/dev/null").Output()
	return string(out)
}

func unplug(t *testing.T) (plugIn func()) {
	name := primary(t)
	shell(t, "ifconfig "+name+" down")
	return func() { shell(t, "ifconfig "+name+" up") }
}

// Somebody who is not at the computer gets nothing out of the service.
func TestTryOthers(t *testing.T) {
	folder := onComputer(t)
	startProgram(t, folder)
	question := `printf '{"method":"about"}\n' | sudo -u `
	if out := shell(t, question+"nobody nc -w 3 -U "+usualSocket()); !strings.Contains(out, "no-rights") {
		t.Error("a stranger:", out)
	}
	owner := strings.TrimSpace(shell(t, "stat -f %Su /dev/console"))
	if out := shell(t, question+owner+" nc -w 3 -U "+usualSocket()); !strings.Contains(out, `"canTunnel":true`) {
		t.Errorf("%s at the computer: %s", owner, out)
	}
}
