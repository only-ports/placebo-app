//go:build linux || darwin

package main

import (
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"syscall"
)

func init() {
	if os.Geteuid() == 0 { // tools of the system only, whatever the one who has started us had there
		os.Setenv("PATH", "/usr/sbin:/usr/bin:/sbin:/bin:/run/current-system/sw/bin")
	}
}

var errRoot = errors.New("this needs root")

// isSafe tells that nobody but root can put another file into the folder, or another folder in its place.
func isSafe(folder string) error {
	for at := folder; ; at = filepath.Dir(at) {
		info, err := os.Lstat(at)
		if err != nil {
			return err
		}
		s, ok := info.Sys().(*syscall.Stat_t)
		if !ok || s.Uid != 0 {
			return fmt.Errorf("%s does not belong to root", at)
		}
		if info.Mode()&fs.ModeSymlink != 0 {
			real, err := filepath.EvalSymlinks(at)
			if err != nil {
				return err
			}
			if err := isSafe(real); err != nil {
				return err
			}
		} else if p := info.Mode().Perm(); p&0o002 != 0 || p&0o020 != 0 && s.Gid != 0 {
			return fmt.Errorf("%s can be changed by others", at)
		}
		if at == filepath.Dir(at) {
			return nil
		}
	}
}

// settle puts a copy of this program into the first of the folders that is safe.
func settle(folders ...string) (path string, err error) {
	own, err := os.Executable()
	if err != nil {
		return "", err
	}
	var failed error
	for _, folder := range folders {
		err := prepare(folder)
		if err != nil {
			failed = errors.Join(failed, err)
			continue
		}
		path = filepath.Join(folder, programName)
		if a, err := os.Stat(own); err == nil {
			if b, err := os.Stat(path); err == nil && os.SameFile(a, b) {
				return path, nil
			}
		}
		return path, copyFile(own, path)
	}
	return "", failed
}

func prepare(folder string) error {
	old := syscall.Umask(0o022)
	err := os.MkdirAll(folder, 0o755)
	syscall.Umask(old)
	if err != nil {
		return err
	}
	return isSafe(folder)
}

// removeAll ignores what is not there.
func removeAll(paths ...string) (failed error) {
	for _, p := range paths {
		failed = errors.Join(failed, os.RemoveAll(p))
	}
	return failed
}
