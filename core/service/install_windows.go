package main

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"time"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/svc"
	"golang.org/x/sys/windows/svc/mgr"
)

const (
	serviceName = "PlaceboService"
	programName = "placebo-service.exe"
	driverName  = "wintun.dll"
)

var errAdministrator = errors.New("this needs the rights of an administrator")

// home is a folder of its own, so that removing it takes nothing of the window away. Only administrators can write in
// the folder of programs, and the new one gets the same rights.
func home() (string, error) {
	path, err := windows.KnownFolderPath(windows.FOLDERID_ProgramFiles, windows.KF_FLAG_DEFAULT)
	return filepath.Join(path, "Placebo", "service"), err
}

func install() error {
	if !windows.GetCurrentProcessToken().IsElevated() {
		return errAdministrator
	}
	folder, err := home()
	if err != nil {
		return err
	}
	own, err := os.Executable()
	if err != nil {
		return err
	}
	path := filepath.Join(folder, programName)
	m, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer m.Disconnect()
	s, err := m.OpenService(serviceName)
	if err == nil {
		if err := stopService(s); err != nil { // a program that runs can not be replaced
			s.Close()
			return err
		}
	}
	if err := os.MkdirAll(folder, 0o755); err == nil && !strings.EqualFold(own, path) {
		if err := copyFile(filepath.Join(filepath.Dir(own), driverName), filepath.Join(folder, driverName)); err != nil {
			return errors.New(driverName + " has to be next to the program: " + err.Error())
		}
		if err := copyFile(own, path); err != nil {
			return err
		}
	} else if err != nil {
		return err
	}
	settings := mgr.Config{StartType: mgr.StartAutomatic, DisplayName: "Placebo", Description: "The tunnel for the whole system",
		Dependencies: []string{"Nsi", "TcpIp", "Dnscache"}}
	if s == nil {
		if s, err = m.CreateService(serviceName, path, settings, "run"); err != nil {
			return err
		}
	} else {
		settings.ServiceType, settings.ErrorControl = windows.SERVICE_WIN32_OWN_PROCESS, mgr.ErrorNormal
		settings.BinaryPathName = windows.ComposeCommandLine([]string{path, "run"})
		if err := s.UpdateConfig(settings); err != nil {
			s.Close()
			return err
		}
	}
	defer s.Close()
	again := mgr.RecoveryAction{Type: mgr.ServiceRestart, Delay: time.Second}
	_ = s.SetRecoveryActions([]mgr.RecoveryAction{again, again, again}, 60)
	if err := s.Start(); err != nil {
		return err
	}
	return waitForAnswer(usualSocket())
}

func stopService(s *mgr.Service) error {
	for end := time.Now().Add(startTime); time.Now().Before(end); time.Sleep(200 * time.Millisecond) {
		now, err := s.Query()
		if err != nil {
			return err
		}
		if now.State == svc.Stopped {
			return nil
		}
		if now.State != svc.StopPending {
			_, _ = s.Control(svc.Stop)
		}
	}
	return errors.New("the old service does not stop")
}

// openService takes only the rights that are needed.
func openService(name string, rights uint32) (*mgr.Service, error) {
	m, err := windows.OpenSCManager(nil, nil, windows.SC_MANAGER_CONNECT)
	if err != nil {
		return nil, err
	}
	defer windows.CloseServiceHandle(m)
	text, err := windows.UTF16PtrFromString(name)
	if err != nil {
		return nil, err
	}
	h, err := windows.OpenService(m, text, rights)
	if err != nil {
		return nil, err
	}
	return &mgr.Service{Name: name, Handle: h}, nil
}

func uninstall() error {
	if !windows.GetCurrentProcessToken().IsElevated() {
		return errAdministrator
	}
	folder, err := home()
	if err != nil {
		return err
	}
	if own, err := os.Executable(); err == nil && strings.EqualFold(own, filepath.Join(folder, programName)) {
		return errors.New("start uninstall from another copy of the program, this one can not remove itself")
	}
	m, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer m.Disconnect()
	if s, err := m.OpenService(serviceName); err == nil {
		defer s.Close()
		if err := errors.Join(stopService(s), s.Delete()); err != nil {
			return err
		}
	}
	c := newComputer()
	if err := c.putBack(); err != nil {
		return err
	}
	err = errors.Join(os.RemoveAll(folder), os.RemoveAll(dataFolder()))
	_ = os.Remove(filepath.Dir(folder)) // only when nothing of the window is there
	return err
}

// start finds out who has started the program: Windows as a service, or a person or a window.
func start(socket string, isHelper bool) error {
	isService, err := svc.IsWindowsService()
	if err != nil || !isService {
		return runHere(socket, isHelper)
	}
	return svc.Run(serviceName, handler(socket))
}

type handler string

func (socket handler) Execute(_ []string, requests <-chan svc.ChangeRequest, status chan<- svc.Status) (bool, uint32) {
	const takes = svc.AcceptStop | svc.AcceptShutdown
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	done := make(chan error, 1)
	go func() { done <- serve(ctx, string(socket), false) }()
	status <- svc.Status{State: svc.Running, Accepts: takes}
	for {
		select {
		case err := <-done:
			if err != nil {
				return true, 1
			}
			return false, 0
		case r := <-requests:
			switch r.Cmd {
			case svc.Interrogate:
				status <- r.CurrentStatus
			case svc.Stop, svc.Shutdown:
				status <- svc.Status{State: svc.StopPending, WaitHint: 25000}
				cancel()
			}
		}
	}
}
