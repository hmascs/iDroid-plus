package main

import (
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"os"
	"path/filepath"
	"testing"
)

// Offline audit of the patch tables against a real shared cache tree.
//
// Set IDROID_CACHE_DIR to a directory holding dyld_shared_cache_arm64e and its
// subcaches (the com.apple.dyld folder of an extracted OS). Every active patch
// must either match its recorded sha256 or already carry the patched words; the
// generated camera patches must match for every inventory variant and must not
// collide. Without the variable the tests skip, so ordinary runs stay offline.

type auditCacheFile struct {
	path string
	f    *os.File
	maps []mapping
}

func openAuditCache(dir string) []auditCacheFile {
	paths, _ := filepath.Glob(filepath.Join(dir, "dyld_shared_cache_arm64e*"))
	var out []auditCacheFile
	for _, p := range paths {
		if !cacheFileName.MatchString(filepath.Base(p)) {
			continue
		}
		f, err := os.Open(p)
		if err != nil {
			continue
		}
		hdr := make([]byte, 0x200)
		if _, err := f.ReadAt(hdr, 0); err != nil || string(hdr[:7]) != "dyld_v1" {
			f.Close()
			continue
		}
		off := binary.LittleEndian.Uint32(hdr[0x10:])
		count := binary.LittleEndian.Uint32(hdr[0x14:])
		if off == 0 || count == 0 || count > 4096 {
			f.Close()
			continue
		}
		tab := make([]byte, int(count)*32)
		if _, err := f.ReadAt(tab, int64(off)); err != nil {
			f.Close()
			continue
		}
		var maps []mapping
		for i := 0; i < int(count); i++ {
			e := tab[i*32:]
			maps = append(maps, mapping{addr: le.Uint64(e), size: le.Uint64(e[8:]), foff: le.Uint64(e[16:]), initp: le.Uint32(e[28:])})
		}
		out = append(out, auditCacheFile{p, f, maps})
	}
	return out
}

func closeAuditCache(fs []auditCacheFile) {
	for _, f := range fs {
		f.f.Close()
	}
}

// auditOnePatch checks one patch against the cache and returns its state:
// 0 ok (source bytes match expect/sum as fwprep's validation does), 1 already patched, 2 bad.
func auditOnePatch(fs []auditCacheFile, p codePatch, t *testing.T) (ok, patched, bad int) {
	n := len(p.words) * 4
	found := false
	for _, f := range fs {
		for _, m := range f.maps {
			if m.initp&4 == 0 || p.addr < m.addr || p.addr+uint64(n) > m.addr+m.size {
				continue
			}
			off := m.foff + p.addr - m.addr
			raw := make([]byte, n)
			if _, err := f.f.ReadAt(raw, int64(off)); err != nil {
				continue
			}
			found = true
			same := true
			for i, w := range p.words {
				if le.Uint32(raw[i*4:]) != w {
					same = false
				}
			}
			if same {
				patched++
				continue
			}
			matches := true
			for i, w := range p.expect {
				if le.Uint32(raw[i*4:]) != w {
					matches = false
					break
				}
			}
			sum := sha256.Sum256(raw[:len(p.words)*4])
			if p.sum != "" && hex.EncodeToString(sum[:]) != p.sum {
				matches = false
			}
			if matches {
				ok++
				continue
			}
			bad++
			t.Logf("MISMATCH addr=%#x file=%s sumwant=%s sumhave=%s expect=%08x words=%08x raw=%x camera=%v cpuSub=%s",
				p.addr, filepath.Base(f.path), p.sum, hex.EncodeToString(sum[:]), p.expect, p.words, raw, p.camera, p.cpuSubcache)
		}
	}
	if !found {
		bad++
		t.Logf("NOTFOUND addr=%#x words=%08x", p.addr, p.words)
	}
	return ok, patched, bad
}

func TestAuditPhoneCachePatches(t *testing.T) {
	dir := os.Getenv("IDROID_CACHE_DIR")
	if dir == "" {
		t.Skip("IDROID_CACHE_DIR not set")
	}
	selectCodePatches(dir)
	if activeCacheUUID != phoneCacheUUID && activeCacheUUID != phone273CacheUUID {
		t.Skipf("cache %s has no phone patch table", activeCacheUUID)
	}
	fs := openAuditCache(dir)
	defer closeAuditCache(fs)
	ok, patched, bad := 0, 0, 0
	for _, p := range activePatches {
		if p.unpatch {
			continue
		}
		a, b, c := auditOnePatch(fs, p, t)
		ok += a
		patched += b
		bad += c
	}
	fmt.Printf("AUDIT cache=%s total=%d ok=%d patched=%d bad=%d\n", activeCacheUUID, len(activePatches), ok, patched, bad)
	if ok+patched == 0 {
		t.Fatalf("no non-unpatch patches for cache %s", activeCacheUUID)
	}
	if bad != 0 {
		t.Fatalf("bad=%d", bad)
	}
}

func TestAuditCameraInventory(t *testing.T) {
	dir := os.Getenv("IDROID_CACHE_DIR")
	if dir == "" {
		t.Skip("IDROID_CACHE_DIR not set")
	}
	selectCodePatches(dir)
	var table cameraLayout
	switch activeCacheUUID {
	case phoneCacheUUID:
		table = camera272
	case phone273CacheUUID:
		table = camera273
	default:
		t.Skipf("cache %s has no camera patch table", activeCacheUUID)
	}
	fs := openAuditCache(dir)
	defer closeAuditCache(fs)
	variants := []cameraPatchParams{
		{},
		{present: true},
		{present: true, ultra: true, ultraDisplay: 0.5},
		{present: true, tele: true, teleDisplay: 2},
		{present: true, ultra: true, ultraDisplay: 0.5, tele: true, teleDisplay: 2},
		{present: true, video4k30: true},
		{present: true, ultra: true, ultraDisplay: 0.5, tele: true, teleDisplay: 2, video4k30: true},
	}
	for _, v := range variants {
		ps := append(table.cameraCapabilityPatches(v), table.camera4kPatches(v)...)
		ok, patched, bad := 0, 0, 0
		addrs := map[uint64]bool{}
		for _, p := range ps {
			if addrs[p.addr] {
				t.Logf("DUP addr=%#x variant=%+v", p.addr, v)
				bad++
			}
			addrs[p.addr] = true
			a, b, c := auditOnePatch(fs, p, t)
			ok += a
			patched += b
			bad += c
		}
		fmt.Printf("CAMERA cache=%s variant=%+v total=%d ok=%d patched=%d bad=%d\n", activeCacheUUID, v, len(ps), ok, patched, bad)
		if ok+patched == 0 {
			t.Fatalf("variant %+v has no matching camera patch", v)
		}
		if bad != 0 {
			t.Fatalf("variant %+v bad=%d", v, bad)
		}
	}
}
