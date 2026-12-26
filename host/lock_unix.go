//go:build !windows

package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"syscall"
	"time"
)

// GatewayLock holds an OS-enforced exclusive flock on ~/.alice-watching/gateway.lock.
type GatewayLock struct {
	file *os.File
	path string
}

var ErrGatewayLocked = errors.New("gateway lock is already held by another AliceIsWatching Host process")

// AcquireGatewayLock obtains an exclusive, non-blocking flock on <dir>/gateway.lock.
func AcquireGatewayLock(dir, listenAddr string) (*GatewayLock, error) {
	if err := os.MkdirAll(dir, 0700); err != nil {
		return nil, fmt.Errorf("create data dir: %w", err)
	}
	lockPath := filepath.Join(dir, "gateway.lock")
	f, err := os.OpenFile(lockPath, os.O_CREATE|os.O_RDWR, 0600)
	if err != nil {
		return nil, fmt.Errorf("open gateway lock: %w", err)
	}
	if err := syscall.Flock(int(f.Fd()), syscall.LOCK_EX|syscall.LOCK_NB); err != nil {
		f.Close()
		if errors.Is(err, syscall.EWOULDBLOCK) || errors.Is(err, syscall.EAGAIN) {
			return nil, ErrGatewayLocked
		}
		return nil, fmt.Errorf("flock failed: %w", err)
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
	_ = syscall.Flock(int(g.file.Fd()), syscall.LOCK_UN)
	err := g.file.Close()
	g.file = nil
	return err
}
