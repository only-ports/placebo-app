package main

import (
	"encoding/binary"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
	"unicode/utf16"
)

const programFile = "placebo-service.exe"

func shell(t *testing.T, line string) string {
	t.Helper()
	return strings.ReplaceAll(tool(t, "powershell", "-NoProfile", "-NonInteractive", "-Command", "$ErrorActionPreference = 'Stop'; $ProgressPreference = 'SilentlyContinue'; "+line), "\r\n", "\n")
}

// snapshot is everything about the network that the service could have changed.
func snapshot(t *testing.T) string {
	t.Helper()
	return shell(t, `Get-NetAdapter | Sort-Object Name | ForEach-Object { "$($_.Name) $($_.Status)" }
		Get-NetRoute | ForEach-Object { "$($_.DestinationPrefix) $($_.NextHop) $($_.ifIndex) $($_.RouteMetric)" } | Sort-Object
		Get-DnsClientServerAddress | ForEach-Object { "DNS $($_.InterfaceAlias) $($_.AddressFamily) $($_.ServerAddresses)" } | Sort-Object
		Get-ChildItem -ErrorAction SilentlyContinue 'HKLM:\`+rules+`' | ForEach-Object { "rule $($_.PSChildName)" }
		if (Test-Path '`+filepath.Join(dataFolder(), "changes.json")+`') { 'changes.json' }`)
}

func find(t *testing.T, name string) string {
	return shell(t, "Resolve-DnsName -Type A "+name+" | Out-String")
}

func wayTo(t *testing.T, ip string) string {
	return shell(t, "Find-NetRoute -RemoteIPAddress "+ip+" | ForEach-Object { $_.InterfaceAlias }")
}

func isOurs(way string) bool { return strings.Contains(way, "Placebo") }

// capture looks at all interfaces. The result has the packets as text.
func capture(t *testing.T) func() string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "seen")
	pktmon := func(args ...string) { t.Helper(); tool(t, "pktmon", args...) }
	pktmon("filter", "add", "dns", "-p", "53")
	pktmon("filter", "add", "address", "-i", "203.0.113.7")
	pktmon("start", "--capture", "--pkt-size", "0", "--file-name", path+".etl")
	return func() string {
		pktmon("stop")
		pktmon("filter", "remove")
		pktmon("etl2txt", path+".etl", "--out", path+".txt")
		data, err := os.ReadFile(path + ".txt")
		if err != nil {
			t.Fatal(err)
		}
		words := make([]uint16, len(data)/2) // it writes UTF-16
		for i := range words {
			words[i] = binary.LittleEndian.Uint16(data[2*i:])
		}
		return string(utf16.Decode(words))
	}
}

func killService(t *testing.T) {
	tool(t, "taskkill", "/F", "/IM", programFile)
	time.Sleep(time.Second)
}

func leftovers() string {
	folder, _ := home()
	out := ""
	for _, path := range []string{folder, filepath.Dir(folder), dataFolder()} {
		if _, err := os.Stat(path); err == nil {
			out += path + " "
		}
	}
	if exec.Command("sc.exe", "query", serviceName).Run() == nil {
		out += serviceName
	}
	return out
}

func unplug(t *testing.T) (plugIn func()) {
	p, err := see(newComputer(), 0)
	if err != nil || p.Four.Name == "" {
		t.Fatal(p, err)
	}
	shell(t, "Disable-NetAdapter -Confirm:$false -Name '"+p.Four.Name+"'")
	return func() { shell(t, "Enable-NetAdapter -Confirm:$false -Name '"+p.Four.Name+"'") }
}
