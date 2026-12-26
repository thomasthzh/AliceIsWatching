//go:build windows

package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"unsafe"
)

var (
	modAdvapi32        = syscall.NewLazyDLL("advapi32.dll")
	procRegOpenKeyExW  = modAdvapi32.NewProc("RegOpenKeyExW")
	procRegEnumKeyExW  = modAdvapi32.NewProc("RegEnumKeyExW")
	procRegQueryValueW = modAdvapi32.NewProc("RegQueryValueExW")
	procRegCloseKey    = modAdvapi32.NewProc("RegCloseKey")
)

const (
	hkeyCurrentUser = uintptr(0x80000001)
	keyRead         = uintptr(0x20019)
	regSZ           = 1
	regExpandSZ     = 2
	errNoMoreItems  = 259
)

type codexPkgEntry struct {
	name       string
	rootFolder string
}

// resolveCodexBinary resolves the Codex CLI executable without ever calling
// os.ReadDir on C:\Program Files\WindowsApps (which fails with Access Denied
// when non-elevated).
//
// Resolution precedence:
//  1. CODEX_PATH env var
//  2. CODEX_BIN env var
//  3. PATH via exec.LookPath("codex")
//  4. HKCU AppModel Repository Packages (OpenAI.Codex_* highest version -> app\resources\codex.exe)
func resolveCodexBinary() (string, bool) {
	for _, envName := range []string{"CODEX_PATH", "CODEX_BIN"} {
		if p := strings.TrimSpace(os.Getenv(envName)); p != "" {
			if info, err := os.Stat(p); err == nil && info.Mode().IsRegular() {
				return p, true
			}
		}
	}
	if p, err := exec.LookPath("codex"); err == nil && p != "" {
		return p, true
	}
	entries := readHKCUCodexPackages()
	if best, ok := selectBestCodexPackage(entries, isRegularFile); ok {
		return best, true
	}
	return "", false
}

func isRegularFile(path string) bool {
	info, err := os.Stat(path)
	return err == nil && info.Mode().IsRegular()
}

func readHKCUCodexPackages() []codexPkgEntry {
	const basePath = `Software\Classes\Local Settings\Software\Microsoft\Windows\CurrentVersion\AppModel\Repository\Packages`
	keyPtr, err := syscall.UTF16PtrFromString(basePath)
	if err != nil {
		return nil
	}
	var rootHandle uintptr
	r1, _, _ := procRegOpenKeyExW.Call(hkeyCurrentUser, uintptr(unsafe.Pointer(keyPtr)), 0, keyRead, uintptr(unsafe.Pointer(&rootHandle)))
	if r1 != 0 {
		return nil
	}
	defer procRegCloseKey.Call(rootHandle)

	var entries []codexPkgEntry
	nameBuf := make([]uint16, 256)
	for idx := uint32(0); ; idx++ {
		nameLen := uint32(len(nameBuf))
		r, _, _ := procRegEnumKeyExW.Call(
			rootHandle,
			uintptr(idx),
			uintptr(unsafe.Pointer(&nameBuf[0])),
			uintptr(unsafe.Pointer(&nameLen)),
			0, 0, 0, 0,
		)
		if r == errNoMoreItems {
			break
		}
		if r != 0 {
			continue
		}
		subName := syscall.UTF16ToString(nameBuf[:nameLen])
		if !strings.HasPrefix(subName, "OpenAI.Codex_") {
			continue
		}
		if folder := queryHKCUString(rootHandle, subName, "PackageRootFolder"); folder != "" {
			entries = append(entries, codexPkgEntry{name: subName, rootFolder: folder})
		}
	}
	return entries
}

func queryHKCUString(parent uintptr, subName, valueName string) string {
	subPtr, err := syscall.UTF16PtrFromString(subName)
	if err != nil {
		return ""
	}
	var h uintptr
	if r, _, _ := procRegOpenKeyExW.Call(parent, uintptr(unsafe.Pointer(subPtr)), 0, keyRead, uintptr(unsafe.Pointer(&h))); r != 0 {
		return ""
	}
	defer procRegCloseKey.Call(h)

	valPtr, err := syscall.UTF16PtrFromString(valueName)
	if err != nil {
		return ""
	}
	var valType uint32
	var bufSize uint32
	r, _, _ := procRegQueryValueW.Call(h, uintptr(unsafe.Pointer(valPtr)), 0, uintptr(unsafe.Pointer(&valType)), 0, uintptr(unsafe.Pointer(&bufSize)))
	if r != 0 || bufSize == 0 || (valType != regSZ && valType != regExpandSZ) {
		return ""
	}
	buf := make([]uint16, (bufSize+1)/2)
	r, _, _ = procRegQueryValueW.Call(h, uintptr(unsafe.Pointer(valPtr)), 0, uintptr(unsafe.Pointer(&valType)), uintptr(unsafe.Pointer(&buf[0])), uintptr(unsafe.Pointer(&bufSize)))
	if r != 0 {
		return ""
	}
	return strings.TrimSpace(syscall.UTF16ToString(buf))
}

func parsePackageVersion(pkgName string) [4]int {
	var ver [4]int
	rest, ok := strings.CutPrefix(pkgName, "OpenAI.Codex_")
	if !ok {
		return ver
	}
	verStr, _, _ := strings.Cut(rest, "_")
	parts := strings.Split(verStr, ".")
	for i := 0; i < len(parts) && i < 4; i++ {
		n, err := strconv.Atoi(parts[i])
		if err == nil && n > 0 {
			ver[i] = n
		}
	}
	return ver
}

func versionGreater(a, b [4]int) bool {
	for i := 0; i < 4; i++ {
		if a[i] != b[i] {
			return a[i] > b[i]
		}
	}
	return false
}

// selectBestCodexPackage picks the highest-version OpenAI.Codex_* package whose
// app\resources\codex.exe exists according to existsFn.
func selectBestCodexPackage(entries []codexPkgEntry, existsFn func(string) bool) (string, bool) {
	var bestPath string
	var bestVer [4]int
	found := false
	for _, entry := range entries {
		if !strings.HasPrefix(entry.name, "OpenAI.Codex_") || entry.rootFolder == "" {
			continue
		}
		candidate := filepath.Join(entry.rootFolder, "app", "resources", "codex.exe")
		if !existsFn(candidate) {
			continue
		}
		v := parsePackageVersion(entry.name)
		if !found || versionGreater(v, bestVer) {
			bestPath = candidate
			bestVer = v
			found = true
		}
	}
	return bestPath, found
}
