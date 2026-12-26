//go:build windows

package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"syscall"
	"time"
	"unsafe"
)

var (
	modKernel32      = syscall.NewLazyDLL("kernel32.dll")
	procLockFileEx   = modKernel32.NewProc("LockFileEx")
	procUnlockFileEx = modKernel32.NewProc("UnlockFileEx")
)

const (
	lockfileFailImmediately = 0x00000001
	lockfileExclusiveLock   = 0x00000002
	winErrSharingViolation  = syscall.Errno(32)
	winErrLockViolation     = syscall.Errno(33)
)

// GatewayLock holds an OS-enforced exclusive lock on ~/.alice-watching/gateway.lock.
type GatewayLock struct {
	file *os.File
	path string
}

var ErrGatewayLocked = errors.New("gateway lock is already held by another AliceIsWatching Host process")

// AcquireGatewayLock obtains an exclusive, non-blocking LockFileEx lock on <dir>/gateway.lock.
func AcquireGatewayLock(dir, listenAddr string) (*GatewayLock, error) {
	if err := os.MkdirAll(dir, 0700); err != nil {
		return nil, fmt.Errorf("create data dir: %w", err)
	}
	lockPath := filepath.Join(dir, "gateway.lock")
	f, err := os.OpenFile(lockPath, os.O_CREATE|os.O_RDWR, 0600)
	if err != nil {
		return nil, fmt.Errorf("open gateway lock: %w", err)
	}
	var ol syscall.Overlapped
	r1, _, callErr := procLockFileEx.Call(
		uintptr(f.Fd()),
		uintptr(lockfileExclusiveLock|lockfileFailImmediately),
		0,
		1,
		0,
		uintptr(unsafe.Pointer(&ol)),
	)
	if r1 == 0 {
		f.Close()
		if callErr == winErrLockViolation || callErr == winErrSharingViolation {
			return nil, ErrGatewayLocked
		}
		return nil, fmt.Errorf("LockFileEx failed: %w", callErr)
	}
	meta, _ := json.Marshal(map[string]any{
		"pid":         os.Getpid(),
		"startedAtMs": time.Now().UnixMilli(),
		"addr":        listenAddr,
		"protocol":    "v2",
	})
	_ = f.Truncate(0)
	_, _ = f.Seek(0, 0)
	_, _ = f.Write(append(meta, '\n'))
	_ = f.Sync()
	return &GatewayLock{file: f, path: lockPath}, nil
}

// Release unlocks and closes the lock file handle.
func (g *GatewayLock) Release() error {
	if g == nil || g.file == nil {
		return nil
	}
	var ol syscall.Overlapped
	_, _, _ = procUnlockFileEx.Call(
		uintptr(g.file.Fd()),
		0,
		1,
		0,
		uintptr(unsafe.Pointer(&ol)),
	)
	err := g.file.Close()
	g.file = nil
	return err
}
