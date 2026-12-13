package main

import (
	"fmt"
	"os"
	"syscall"
	"time"
)

// Retain a local file instance across gateway restarts, even if different
// conversations share a session.jsonl filename and identical format header.
// Only a digest of the entire binding is exposed to the phone.
func init() {
	fileInstance = func(f *os.File) string {
		var info syscall.ByHandleFileInformation
		if syscall.GetFileInformationByHandle(syscall.Handle(f.Fd()), &info) != nil {
			// A filesystem without file IDs must not guess continuity after restart.
			return fmt.Sprintf("ephemeral:%d", time.Now().UnixNano())
		}
		return fmt.Sprintf("%x-%x-%x-%x", info.VolumeSerialNumber, info.FileIndexHigh, info.FileIndexLow, info.CreationTime.Nanoseconds())
	}
}
