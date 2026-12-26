package main

import (
	"bytes"
	"crypto/sha256"
	"debug/pe"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"testing"
)

var expectedHostIconSizes = []int{16, 20, 24, 30, 32, 36, 48, 64, 128, 256}

type icoFrame struct {
	width   int
	height  int
	resID   uint16
	payload []byte
}

func decodeDim(b byte) int {
	if b == 0 {
		return 256
	}
	return int(b)
}

func parseICOFrames(raw []byte) ([]icoFrame, error) {
	if len(raw) < 6 {
		return nil, errors.New("ico too short")
	}
	reserved := binary.LittleEndian.Uint16(raw[0:2])
	typ := binary.LittleEndian.Uint16(raw[2:4])
	count := int(binary.LittleEndian.Uint16(raw[4:6]))
	if reserved != 0 || typ != 1 || count <= 0 {
		return nil, fmt.Errorf("invalid ICO header: reserved=%d type=%d count=%d", reserved, typ, count)
	}
	if len(raw) < 6+count*16 {
		return nil, errors.New("ico directory truncated")
	}
	frames := make([]icoFrame, 0, count)
	for i := 0; i < count; i++ {
		off := 6 + i*16
		w := decodeDim(raw[off])
		h := decodeDim(raw[off+1])
		size := int(binary.LittleEndian.Uint32(raw[off+8 : off+12]))
		imgOff := int(binary.LittleEndian.Uint32(raw[off+12 : off+16]))
		if size <= 0 || imgOff < 0 || imgOff+size > len(raw) {
			return nil, fmt.Errorf("frame %d out of bounds (off=%d size=%d total=%d)", i, imgOff, size, len(raw))
		}
		frames = append(frames, icoFrame{
			width:   w,
			height:  h,
			payload: raw[imgOff : imgOff+size],
		})
	}
	return frames, nil
}

// walkPEResourceDir walks a standard 3-level Windows PE .rsrc tree
// (Type -> Name/ID -> Language -> IMAGE_RESOURCE_DATA_ENTRY).
func parsePEIcons(pePath string) ([]icoFrame, error) {
	f, err := pe.Open(pePath)
	if err != nil {
		return nil, err
	}
	defer f.Close()

	var rsrc *pe.Section
	for _, s := range f.Sections {
		if s.Name == ".rsrc" {
			rsrc = s
			break
		}
	}
	if rsrc == nil {
		return nil, errors.New("PE has no .rsrc section")
	}
	data, err := rsrc.Data()
	if err != nil {
		return nil, err
	}
	rsrcRVA := rsrc.VirtualAddress

	type resEntry struct {
		id     uint32
		isDir  bool
		offset uint32
	}
	readDir := func(dirOff uint32) ([]resEntry, error) {
		if int(dirOff)+16 > len(data) {
			return nil, errors.New("rsrc directory out of range")
		}
		named := int(binary.LittleEndian.Uint16(data[dirOff+12 : dirOff+14]))
		byID := int(binary.LittleEndian.Uint16(data[dirOff+14 : dirOff+16]))
		total := named + byID
		if int(dirOff)+16+total*8 > len(data) {
			return nil, errors.New("rsrc entries out of range")
		}
		out := make([]resEntry, 0, total)
		for i := 0; i < total; i++ {
			eOff := int(dirOff) + 16 + i*8
			nameOrID := binary.LittleEndian.Uint32(data[eOff : eOff+4])
			val := binary.LittleEndian.Uint32(data[eOff+4 : eOff+8])
			out = append(out, resEntry{
				id:     nameOrID,
				isDir:  (val & 0x80000000) != 0,
				offset: val & 0x7FFFFFFF,
			})
		}
		return out, nil
	}
	readDataLeaf := func(leafOff uint32) ([]byte, error) {
		if int(leafOff)+16 > len(data) {
			return nil, errors.New("rsrc data entry out of range")
		}
		dataRVA := binary.LittleEndian.Uint32(data[leafOff : leafOff+4])
		size := binary.LittleEndian.Uint32(data[leafOff+4 : leafOff+8])
		if dataRVA < rsrcRVA {
			return nil, fmt.Errorf("resource RVA 0x%x < .rsrc RVA 0x%x", dataRVA, rsrcRVA)
		}
		rel := dataRVA - rsrcRVA
		if int(rel)+int(size) > len(data) {
			return nil, fmt.Errorf("resource payload out of range (rel=%d size=%d)", rel, size)
		}
		return data[rel : rel+size], nil
	}

	const (
		rtIcon      = 3
		rtGroupIcon = 14
	)
	rtIcons := map[uint16][]byte{}
	var groupIconData []byte

	rootEntries, err := readDir(0)
	if err != nil {
		return nil, err
	}
	for _, typeEnt := range rootEntries {
		if !typeEnt.isDir || (typeEnt.id != rtIcon && typeEnt.id != rtGroupIcon) {
			continue
		}
		nameEntries, err := readDir(typeEnt.offset)
		if err != nil {
			return nil, err
		}
		for _, nameEnt := range nameEntries {
			if !nameEnt.isDir {
				continue
			}
			langEntries, err := readDir(nameEnt.offset)
			if err != nil {
				return nil, err
			}
			if len(langEntries) == 0 || langEntries[0].isDir {
				continue
			}
			payload, err := readDataLeaf(langEntries[0].offset)
			if err != nil {
				return nil, err
			}
			if typeEnt.id == rtIcon {
				rtIcons[uint16(nameEnt.id)] = payload
			} else if typeEnt.id == rtGroupIcon && groupIconData == nil {
				groupIconData = payload
			}
		}
	}

	if len(groupIconData) < 6 {
		return nil, errors.New("PE missing RT_GROUP_ICON (type=14)")
	}
	reserved := binary.LittleEndian.Uint16(groupIconData[0:2])
	typ := binary.LittleEndian.Uint16(groupIconData[2:4])
	count := int(binary.LittleEndian.Uint16(groupIconData[4:6]))
	if reserved != 0 || typ != 1 || count <= 0 || len(groupIconData) < 6+count*14 {
		return nil, fmt.Errorf("invalid RT_GROUP_ICON header (reserved=%d type=%d count=%d len=%d)", reserved, typ, count, len(groupIconData))
	}
	frames := make([]icoFrame, 0, count)
	for i := 0; i < count; i++ {
		off := 6 + i*14
		w := decodeDim(groupIconData[off])
		h := decodeDim(groupIconData[off+1])
		bytesInRes := int(binary.LittleEndian.Uint32(groupIconData[off+8 : off+12]))
		nID := binary.LittleEndian.Uint16(groupIconData[off+12 : off+14])
		payload, ok := rtIcons[nID]
		if !ok {
			return nil, fmt.Errorf("RT_GROUP_ICON frame %d references missing RT_ICON id=%d", i, nID)
		}
		if len(payload) != bytesInRes {
			return nil, fmt.Errorf("RT_ICON id=%d size mismatch: got %d want %d", nID, len(payload), bytesInRes)
		}
		frames = append(frames, icoFrame{
			width:   w,
			height:  h,
			resID:   nID,
			payload: payload,
		})
	}
	return frames, nil
}

func TestHostIconSource10Frames(t *testing.T) {
	icoPath := filepath.Join("..", "art", "AliceIsWatching.ico")
	raw, err := os.ReadFile(icoPath)
	if err != nil {
		t.Fatalf("missing required host icon %s: %v", icoPath, err)
	}
	frames, err := parseICOFrames(raw)
	if err != nil {
		t.Fatalf("parse %s failed: %v", icoPath, err)
	}
	var gotSizes []int
	for i, fr := range frames {
		if fr.width != fr.height {
			t.Fatalf("frame %d not square: %dx%d", i, fr.width, fr.height)
		}
		if len(fr.payload) < 40 {
			t.Fatalf("frame %d payload too small: %d bytes", i, len(fr.payload))
		}
		gotSizes = append(gotSizes, fr.width)
	}
	if !reflect.DeepEqual(gotSizes, expectedHostIconSizes) {
		t.Fatalf("ICO frame sizes mismatch: got %v, want %v", gotSizes, expectedHostIconSizes)
	}
}

func TestHostPEEmbeddedIconReadback(t *testing.T) {
	icoPath := filepath.Join("..", "art", "AliceIsWatching.ico")
	exePath := filepath.Join("..", "dist", "AliceIsWatchingHost.exe")
	if _, err := os.Stat(exePath); os.IsNotExist(err) {
		t.Skipf("dist executable %s not built yet; run `python build.py --host-only` to verify PE icons", exePath)
	}
	icoRaw, err := os.ReadFile(icoPath)
	if err != nil {
		t.Fatalf("read %s: %v", icoPath, err)
	}
	srcFrames, err := parseICOFrames(icoRaw)
	if err != nil {
		t.Fatalf("parse source ICO: %v", err)
	}
	peFrames, err := parsePEIcons(exePath)
	if err != nil {
		t.Fatalf("PE RT_GROUP_ICON/RT_ICON readback failed for %s: %v", exePath, err)
	}
	if len(peFrames) != len(expectedHostIconSizes) || len(peFrames) != len(srcFrames) {
		t.Fatalf("PE icon frame count mismatch: pe=%d src=%d want=%d", len(peFrames), len(srcFrames), len(expectedHostIconSizes))
	}
	for i := range srcFrames {
		sf, pf := srcFrames[i], peFrames[i]
		if pf.width != expectedHostIconSizes[i] || pf.height != expectedHostIconSizes[i] {
			t.Fatalf("PE frame %d dimensions %dx%d != expected %dx%d", i, pf.width, pf.height, expectedHostIconSizes[i], expectedHostIconSizes[i])
		}
		if !bytes.Equal(sf.payload, pf.payload) {
			sHash := sha256.Sum256(sf.payload)
			pHash := sha256.Sum256(pf.payload)
			t.Fatalf("PE RT_ICON id=%d (%dx%d) payload mismatch: src=%s pe=%s",
				pf.resID, pf.width, pf.height, hex.EncodeToString(sHash[:8]), hex.EncodeToString(pHash[:8]))
		}
		t.Logf("PE RT_ICON id=%d frame=%dx%d bytes=%d MATCH", pf.resID, pf.width, pf.height, len(pf.payload))
	}
}
