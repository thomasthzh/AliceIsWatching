//go:build !windows

package main

import (
	"fmt"
	"os"
	"syscall"
	"time"
)

func init() {
	fileInstance = func(f *os.File) string {
		fi, err := f.Stat()
		if err != nil {
			return fmt.Sprintf("ephemeral:%d", time.Now().UnixNano())
		}
		st, ok := fi.Sys().(*syscall.Stat_t)
		if !ok || st == nil {
			return fmt.Sprintf("ephemeral:%d", time.Now().UnixNano())
		}
		return fmt.Sprintf("%x-%x", st.Dev, st.Ino)
	}
}
