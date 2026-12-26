//go:build !windows

package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
)

type codexPkgEntry struct {
	name       string
	rootFolder string
}

// resolveCodexBinary resolves Codex CLI on non-Windows platforms via CODEX_PATH,
// CODEX_BIN, or PATH.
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
	return "", false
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
