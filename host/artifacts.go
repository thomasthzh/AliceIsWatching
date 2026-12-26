package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
)

// ArtifactRef matches protocol/v2/schema.json#/$defs/ArtifactRef.
type ArtifactRef struct {
	ArtifactID  string `json:"artifactId"`
	Name        string `json:"name"`
	Version     string `json:"version"`
	SizeBytes   int64  `json:"sizeBytes"`
	UpdatedAtMs int64  `json:"updatedAtMs"`
}

// NumberedDiff matches protocol/v2/schema.json#/$defs/NumberedDiff.
type NumberedDiff struct {
	Cwd            string     `json:"cwd"`
	ContentVersion string     `json:"contentVersion"`
	FilePath       string     `json:"filePath"`
	IsEmpty        bool       `json:"isEmpty"`
	AddedLines     int        `json:"addedLines"`
	RemovedLines   int        `json:"removedLines"`
	HasMore        bool       `json:"hasMore"`
	NextPageCursor *string    `json:"nextPageCursor"`
	Hunks          []DiffHunk `json:"hunks"`
}

type DiffHunk struct {
	Header string     `json:"header"`
	Lines  []DiffLine `json:"lines"`
}

type DiffLine struct {
	Kind    string `json:"kind"` // "ctx" | "add" | "del"
	OldLine *int   `json:"oldLine"`
	NewLine *int   `json:"newLine"`
	Text    string `json:"text"`
}

type artifactEntry struct {
	id        string
	agent     string
	sessionID string
	rootDir   string
	relName   string
	fullPath  string
}

type AnnotationRecord struct {
	ID         string `json:"id"`
	ArtifactID string `json:"artifactId"`
	Version    string `json:"version"`
	Start      int    `json:"start"`
	End        int    `json:"end"`
	Quote      string `json:"quote"`
	Comment    string `json:"comment"`
	DeviceID   string `json:"deviceId"`
	CreatedAt  int64  `json:"createdAtMs"`
}

var (
	ErrArtifactNotFound = errors.New("artifact not registered")
	ErrArtifactUnsafe   = errors.New("artifact failed symlink/junction containment check")
	ErrVersionConflict  = errors.New("artifact version mismatch; client draft preserved")
)

// ArtifactRegistry maps opaque server-assigned artifactIds to verified local files (P0-02).
// Clients NEVER pass raw filesystem paths to GET /v2/artifacts/{artifactId}.
type ArtifactRegistry struct {
	mu          sync.RWMutex
	entries     map[string]*artifactEntry
	annotations map[string][]AnnotationRecord
	annoPath    string
	hub         *EventHub
}

func NewArtifactRegistry(dataDir string, hub *EventHub) *ArtifactRegistry {
	ar := &ArtifactRegistry{
		entries:     map[string]*artifactEntry{},
		annotations: map[string][]AnnotationRecord{},
		annoPath:    filepath.Join(dataDir, "annotations.json"),
		hub:         hub,
	}
	if raw, err := os.ReadFile(ar.annoPath); err == nil {
		_ = json.Unmarshal(raw, &ar.annotations)
	}
	return ar
}

func makeArtifactID(agent, sessionID, relName string) string {
	sum := sha256.Sum256([]byte(agent + "\n" + sessionID + "\n" + relName))
	return base64.RawURLEncoding.EncodeToString(sum[:24]) // 32 base64url chars
}

// verifyContainedFile ensures rootDir and every path component down to targetPath is
// a real directory/regular file (zero symlinks or Windows junctions) and EvalSymlinks
// remains strictly inside rootDir.
func verifyContainedFile(rootDir, relName string) (string, os.FileInfo, error) {
	if rootDir == "" || relName == "" || strings.ContainsAny(relName, "\\:\r\n") {
		return "", nil, ErrArtifactUnsafe
	}
	cleanRel := filepath.ToSlash(filepath.Clean(relName))
	if cleanRel == "." || strings.HasPrefix(cleanRel, "/") || strings.HasPrefix(cleanRel, "../") || strings.Contains(cleanRel, "/../") {
		return "", nil, ErrArtifactUnsafe
	}
	if !plainTree(rootDir) {
		return "", nil, ErrArtifactUnsafe
	}
	realRoot, err := filepath.EvalSymlinks(rootDir)
	if err != nil {
		return "", nil, ErrArtifactUnsafe
	}
	cur := rootDir
	parts := strings.Split(cleanRel, "/")
	for i, seg := range parts {
		if seg == "" || seg == "." || seg == ".." {
			return "", nil, ErrArtifactUnsafe
		}
		cur = filepath.Join(cur, seg)
		fi, err := os.Lstat(cur)
		if err != nil {
			return "", nil, err
		}
		if fi.Mode()&os.ModeSymlink != 0 {
			return "", nil, ErrArtifactUnsafe
		}
		if i < len(parts)-1 && !fi.IsDir() {
			return "", nil, ErrArtifactUnsafe
		}
		if i == len(parts)-1 && !fi.Mode().IsRegular() {
			return "", nil, ErrArtifactUnsafe
		}
	}
	realTarget, err := filepath.EvalSymlinks(cur)
	if err != nil {
		return "", nil, ErrArtifactUnsafe
	}
	relCheck, err := filepath.Rel(realRoot, realTarget)
	if err != nil || relCheck == ".." || strings.HasPrefix(relCheck, ".."+string(filepath.Separator)) || filepath.IsAbs(relCheck) {
		return "", nil, ErrArtifactUnsafe
	}
	fi, err := os.Lstat(cur)
	if err != nil || !fi.Mode().IsRegular() || fi.Size() > 256<<10 {
		return "", nil, ErrArtifactUnsafe
	}
	return cur, fi, nil
}

// RegisterSessionArtifacts scans allowlisted Antigravity artifacts (task.md,
// implementation_plan.md, walkthrough.md) and registers server-mapped artifactIds.
func (ar *ArtifactRegistry) RegisterSessionArtifacts(agent, sessionID, rootDir string) []ArtifactRef {
	if ar == nil || agent != "antigravity" || rootDir == "" {
		return nil
	}
	refs := make([]ArtifactRef, 0, len(artifacts))
	for _, name := range artifacts {
		fullPath, fi, err := verifyContainedFile(rootDir, name)
		if err != nil {
			continue
		}
		raw, err := os.ReadFile(fullPath)
		if err != nil || len(raw) > 256<<10 {
			continue
		}
		sum := sha256.Sum256(raw)
		ver := hex.EncodeToString(sum[:16])
		id := makeArtifactID(agent, sessionID, name)
		ar.mu.Lock()
		ar.entries[id] = &artifactEntry{
			id:        id,
			agent:     agent,
			sessionID: sessionID,
			rootDir:   rootDir,
			relName:   name,
			fullPath:  fullPath,
		}
		ar.mu.Unlock()
		refs = append(refs, ArtifactRef{
			ArtifactID:  id,
			Name:        name,
			Version:     ver,
			SizeBytes:   fi.Size(),
			UpdatedAtMs: fi.ModTime().UnixMilli(),
		})
	}
	return refs
}

// RegisterExplicit registers a single verified artifact under rootDir (used by tests & deliverables).
func (ar *ArtifactRegistry) RegisterExplicit(agent, sessionID, rootDir, relName string) (ArtifactRef, error) {
	fullPath, fi, err := verifyContainedFile(rootDir, relName)
	if err != nil {
		return ArtifactRef{}, err
	}
	raw, err := os.ReadFile(fullPath)
	if err != nil || len(raw) > 256<<10 {
		return ArtifactRef{}, ErrArtifactUnsafe
	}
	sum := sha256.Sum256(raw)
	ver := hex.EncodeToString(sum[:16])
	id := makeArtifactID(agent, sessionID, relName)
	ar.mu.Lock()
	ar.entries[id] = &artifactEntry{
		id:        id,
		agent:     agent,
		sessionID: sessionID,
		rootDir:   rootDir,
		relName:   relName,
		fullPath:  fullPath,
	}
	ar.mu.Unlock()
	return ArtifactRef{
		ArtifactID:  id,
		Name:        filepath.Base(relName),
		Version:     ver,
		SizeBytes:   fi.Size(),
		UpdatedAtMs: fi.ModTime().UnixMilli(),
	}, nil
}

// Read serves a server-mapped artifactId after re-verifying ACL and symlink/junction containment.
func (ar *ArtifactRegistry) Read(artifactID string, dev *DeviceRecord) (ArtifactRef, string, []AnnotationRecord, int, string, error) {
	ar.mu.RLock()
	entry, ok := ar.entries[artifactID]
	annos := append([]AnnotationRecord(nil), ar.annotations[artifactID]...)
	ar.mu.RUnlock()
	if !ok {
		return ArtifactRef{}, "", nil, 404, "artifact_not_found", ErrArtifactNotFound
	}
	if dev != nil && (!dev.canAccessAgent(entry.agent) || !dev.canAccessSession(entry.sessionID)) {
		return ArtifactRef{}, "", nil, 403, "acl_denied", errors.New("artifact access denied by ACL")
	}
	fullPath, fi, err := verifyContainedFile(entry.rootDir, entry.relName)
	if err != nil {
		return ArtifactRef{}, "", nil, 403, "artifact_unsafe", ErrArtifactUnsafe
	}
	raw, err := os.ReadFile(fullPath)
	if err != nil || len(raw) > 256<<10 {
		return ArtifactRef{}, "", nil, 404, "artifact_unreadable", err
	}
	sum := sha256.Sum256(raw)
	ver := hex.EncodeToString(sum[:16])
	ref := ArtifactRef{
		ArtifactID:  artifactID,
		Name:        filepath.Base(entry.relName),
		Version:     ver,
		SizeBytes:   fi.Size(),
		UpdatedAtMs: fi.ModTime().UnixMilli(),
	}
	return ref, clip(strings.ToValidUTF8(string(raw), ""), 96<<10), annos, 200, "", nil
}

// Annotate binds a single-block versioned annotation to (artifactId, version, byteRange, quote).
// Returns ErrVersionConflict (HTTP 409) if the file changed, preserving the client draft.
func (ar *ArtifactRegistry) Annotate(artifactID, expectedVersion string, start, end int, quote, comment, deviceID string) (AnnotationRecord, string, error) {
	ar.mu.Lock()
	defer ar.mu.Unlock()
	entry, ok := ar.entries[artifactID]
	if !ok {
		return AnnotationRecord{}, "", ErrArtifactNotFound
	}
	fullPath, _, err := verifyContainedFile(entry.rootDir, entry.relName)
	if err != nil {
		return AnnotationRecord{}, "", ErrArtifactUnsafe
	}
	raw, err := os.ReadFile(fullPath)
	if err != nil {
		return AnnotationRecord{}, "", err
	}
	sum := sha256.Sum256(raw)
	curVer := hex.EncodeToString(sum[:16])
	if expectedVersion != curVer {
		return AnnotationRecord{}, curVer, ErrVersionConflict
	}
	if start < 0 || end < start || end > len(raw) {
		return AnnotationRecord{}, curVer, errors.New("byteRange out of bounds")
	}
	if quote != "" && string(raw[start:end]) != quote {
		return AnnotationRecord{}, curVer, ErrVersionConflict
	}
	rec := AnnotationRecord{
		ID:         "ann_" + fingerprint([]byte(artifactID+curVer+strconv.FormatInt(time.Now().UnixNano(), 10))),
		ArtifactID: artifactID,
		Version:    curVer,
		Start:      start,
		End:        end,
		Quote:      quote,
		Comment:    brief(comment, 4096),
		DeviceID:   deviceID,
		CreatedAt:  time.Now().UnixMilli(),
	}
	ar.annotations[artifactID] = append(ar.annotations[artifactID], rec)
	if ar.annoPath != "" {
		if b, err := json.MarshalIndent(ar.annotations, "", "  "); err == nil {
			_ = writeFileAtomic(ar.annoPath, b, 0600)
		}
	}
	if ar.hub != nil {
		go ar.hub.Publish("focus", entry.agent, entry.sessionID, "artifact_updated", map[string]any{
			"artifactId": artifactID,
			"version":    curVer,
			"annotation": rec,
		})
	}
	return rec, curVer, nil
}

// ParseNumberedDiff converts unified git diff output into structured NumberedDiff
// with authoritative server-computed oldLine/newLine numbers and pagination (P0-06).
func ParseNumberedDiff(cwd, filePath, rawDiff string, maxLines int) NumberedDiff {
	if maxLines <= 0 {
		maxLines = 400
	}
	sum := sha256.Sum256([]byte(cwd + "\n" + filePath + "\n" + rawDiff))
	out := NumberedDiff{
		Cwd:            cwd,
		ContentVersion: hex.EncodeToString(sum[:16]),
		FilePath:       filePath,
		IsEmpty:        strings.TrimSpace(rawDiff) == "",
		Hunks:          []DiffHunk{},
	}
	if out.IsEmpty {
		return out
	}
	var cur *DiffHunk
	oldLine, newLine := 0, 0
	totalLines := 0
	for lineBytes := range bytes.Lines([]byte(rawDiff)) {
		line := strings.TrimRight(string(lineBytes), "\r\n")
		if strings.HasPrefix(line, "@@ ") {
			o, n := parseHunkHeader(line)
			oldLine, newLine = o, n
			out.Hunks = append(out.Hunks, DiffHunk{Header: line, Lines: []DiffLine{}})
			cur = &out.Hunks[len(out.Hunks)-1]
			continue
		}
		if cur == nil {
			continue
		}
		if totalLines >= maxLines {
			out.HasMore = true
			cursor := strconv.Itoa(totalLines)
			out.NextPageCursor = &cursor
			break
		}
		if strings.HasPrefix(line, "+") && !strings.HasPrefix(line, "+++") {
			nl := newLine
			newLine++
			out.AddedLines++
			cur.Lines = append(cur.Lines, DiffLine{Kind: "add", NewLine: &nl, Text: line[1:]})
			totalLines++
		} else if strings.HasPrefix(line, "-") && !strings.HasPrefix(line, "---") {
			ol := oldLine
			oldLine++
			out.RemovedLines++
			cur.Lines = append(cur.Lines, DiffLine{Kind: "del", OldLine: &ol, Text: line[1:]})
			totalLines++
		} else if strings.HasPrefix(line, " ") {
			ol, nl := oldLine, newLine
			oldLine++
			newLine++
			cur.Lines = append(cur.Lines, DiffLine{Kind: "ctx", OldLine: &ol, NewLine: &nl, Text: line[1:]})
			totalLines++
		}
	}
	return out
}

func parseHunkHeader(header string) (int, int) {
	// Format: @@ -oldStart[,oldCount] +newStart[,newCount] @@
	oldStart, newStart := 1, 1
	fields := strings.Fields(header)
	for _, f := range fields {
		if strings.HasPrefix(f, "-") {
			numStr, _, _ := strings.Cut(f[1:], ",")
			if v, err := strconv.Atoi(numStr); err == nil && v >= 0 {
				oldStart = v
			}
		} else if strings.HasPrefix(f, "+") {
			numStr, _, _ := strings.Cut(f[1:], ",")
			if v, err := strconv.Atoi(numStr); err == nil && v >= 0 {
				newStart = v
			}
		}
	}
	return oldStart, newStart
}
