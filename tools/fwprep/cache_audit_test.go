package main

import (
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// Offline audit of the patch tables against a real shared cache.
//
// Give the cache either as an extracted com.apple.dyld directory
// (IDROID_CACHE_DIR) or as a decrypted OS disk image holding it
// (IDROID_CACHE_IMAGE; read through APFS without extracting the 7 GB of
// subcaches). Every active phone patch must match its recorded expect/sum as
// fwprep's validation does, or already carry the patched words; the generated
// camera patches must match for every inventory variant and must not collide.
// Without either variable the tests skip, so ordinary runs stay offline.

type auditMapping struct {
	file             string
	addr, size, foff uint64
	exec             bool
}

type auditSource struct {
	files   map[string]io.ReaderAt
	closers []func()
	maps    []auditMapping
	mains   []string
}

func (s *auditSource) read(file string, off int64, n int) ([]byte, error) {
	b := make([]byte, n)
	got, err := s.files[file].ReadAt(b, off)
	if err != nil && err != io.EOF {
		return nil, err
	}
	if got != n {
		return nil, io.ErrUnexpectedEOF
	}
	return b, nil
}

func (s *auditSource) addMaps(file string, hdr []byte) {
	if len(hdr) < 0x20 || string(hdr[:7]) != "dyld_v1" {
		return
	}
	off, count := binary.LittleEndian.Uint32(hdr[0x10:]), binary.LittleEndian.Uint32(hdr[0x14:])
	if off == 0 || count == 0 || count > 4096 {
		return
	}
	tab, err := s.read(file, int64(off), int(count)*32)
	if err != nil {
		return
	}
	for i := 0; i < int(count); i++ {
		e := tab[i*32:]
		initp := binary.LittleEndian.Uint32(e[28:])
		s.maps = append(s.maps, auditMapping{
			file: file,
			addr: binary.LittleEndian.Uint64(e), size: binary.LittleEndian.Uint64(e[8:]),
			foff: binary.LittleEndian.Uint64(e[16:]), exec: initp&4 != 0,
		})
	}
}

func openAuditSource(t *testing.T) *auditSource {
	dir, image := os.Getenv("IDROID_CACHE_DIR"), os.Getenv("IDROID_CACHE_IMAGE")
	if dir == "" && image == "" {
		t.Skip("IDROID_CACHE_DIR / IDROID_CACHE_IMAGE not set")
	}
	s := &auditSource{files: map[string]io.ReaderAt{}}
	defer func() {
		if t.Failed() {
			for _, c := range s.closers {
				c()
			}
		}
	}()
	if image != "" {
		img, err := openImage(image)
		if err != nil {
			t.Fatal(err)
		}
		r, err := img.reader()
		if err != nil {
			img.Close()
			t.Fatal(err)
		}
		d, err := r.Lookup("/System/Library/Caches/com.apple.dyld")
		if err != nil {
			img.Close()
			t.Fatal(err)
		}
		entries, err := r.ReadDirID(d.ID)
		if err != nil {
			img.Close()
			t.Fatal(err)
		}
		for _, e := range entries {
			if !strings.HasPrefix(e.Name, "dyld_shared_cache_arm64e") {
				continue
			}
			f, err := r.OpenFileID(e.ID)
			if err != nil {
				t.Fatal(err)
			}
			s.files[e.Name] = f
		}
		s.closers = append(s.closers, func() { img.Close() })
	} else {
		paths, _ := filepath.Glob(filepath.Join(dir, "dyld_shared_cache_arm64e*"))
		for _, p := range paths {
			f, err := os.Open(p)
			if err != nil {
				t.Fatal(err)
			}
			name := filepath.Base(p)
			s.files[name] = f
			s.closers = append(s.closers, func() { f.Close() })
		}
	}
	for name := range s.files {
		hdr, err := s.read(name, 0, 0x200)
		if err != nil {
			continue
		}
		if string(hdr[:7]) == "dyld_v1" {
			s.mains = append(s.mains, name)
		}
		s.addMaps(name, hdr)
	}
	return s
}

// readUUID reads the main cache header's UUID (offset 0x58).
func (s *auditSource) readUUID() string {
	hdr, err := s.read("dyld_shared_cache_arm64e", 0, 0x68)
	if err != nil || string(hdr[:7]) != "dyld_v1" {
		return ""
	}
	return hex.EncodeToString(hdr[0x58:0x68])
}

// auditPatch returns ok (source bytes match expect/sum as fwprep's validation
// does), patched (already carry the replacement) and bad counts.
func (s *auditSource) auditPatch(p codePatch, t *testing.T) (ok, patched, bad int) {
	n := len(p.words) * 4
	found := false
	for _, m := range s.maps {
		if !m.exec || p.addr < m.addr || p.addr+uint64(n) > m.addr+m.size {
			continue
		}
		raw, err := s.read(m.file, int64(m.foff+p.addr-m.addr), n)
		if err != nil {
			continue
		}
		found = true
		same := true
		for i, w := range p.words {
			if binary.LittleEndian.Uint32(raw[i*4:]) != w {
				same = false
			}
		}
		if same {
			patched++
			continue
		}
		matches := true
		for i, w := range p.expect {
			if binary.LittleEndian.Uint32(raw[i*4:]) != w {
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
			p.addr, m.file, p.sum, hex.EncodeToString(sum[:]), p.expect, p.words, raw, p.camera, p.cpuSubcache)
	}
	if !found {
		bad++
		t.Logf("NOTFOUND addr=%#x words=%08x", p.addr, p.words)
	}
	return ok, patched, bad
}

func (s *auditSource) selectPatches(t *testing.T) string {
	// selectCodePatches reads the header from a directory; for an image,
	// select the table from the UUID read over APFS.
	if dir := os.Getenv("IDROID_CACHE_DIR"); dir != "" {
		selectCodePatches(dir)
		if activeCacheUUID == "" {
			t.Fatal("no cache UUID in IDROID_CACHE_DIR")
		}
		return cacheLayout(activeCacheUUID)
	}
	uuid := s.readUUID()
	if uuid == "" {
		t.Fatal("no dyld shared cache main file in image")
	}
	activeCacheUUID = uuid
	id := cacheLayout(uuid)
	activePatches = nil
	if p, ok := phoneCachePatches(uuid); ok {
		activePatches = p
	} else {
		for _, p := range codePatches {
			if !p.phone {
				activePatches = append(activePatches, p)
			}
		}
		if id == phoneCacheUUID {
			activePatches = codePatches
		} else if p, ok := patchesByCache[id]; ok {
			activePatches = p
		}
	}
	if id == phoneCacheUUID || id == phone273CacheUUID {
		tt := camera272
		if id == phone273CacheUUID {
			tt = camera273
		}
		activePatches = append(append([]codePatch{}, activePatches...), tt.cameraCapabilityPatches(cameraPatchParams{})...)
		activePatches = append(activePatches, tt.camera4kPatches(cameraPatchParams{})...)
	}
	activeCameraPatchParams = cameraPatchParams{}
	return id
}

func TestAuditPhoneCachePatches(t *testing.T) {
	s := openAuditSource(t)
	defer func() {
		for _, c := range s.closers {
			c()
		}
	}()
	layout := s.selectPatches(t)
	if layout != phoneCacheUUID && layout != phone273CacheUUID {
		t.Skipf("cache %s has no phone patch table", activeCacheUUID)
	}
	ok, patched, bad := 0, 0, 0
	for _, p := range activePatches {
		if p.unpatch {
			continue
		}
		a, b, c := s.auditPatch(p, t)
		ok += a
		patched += b
		bad += c
	}
	fmt.Printf("AUDIT cache=%s layout=%s total=%d ok=%d patched=%d bad=%d\n", activeCacheUUID, layout, len(activePatches), ok, patched, bad)
	if ok+patched == 0 {
		t.Fatalf("no non-unpatch patches for cache %s", activeCacheUUID)
	}
	if bad != 0 {
		t.Fatalf("bad=%d", bad)
	}
}

func TestAuditCameraInventory(t *testing.T) {
	s := openAuditSource(t)
	defer func() {
		for _, c := range s.closers {
			c()
		}
	}()
	selectCodePatches(t.TempDir())
	layout := s.selectPatches(t)
	var table cameraLayout
	switch layout {
	case phoneCacheUUID:
		table = camera272
	case phone273CacheUUID:
		table = camera273
	default:
		t.Skipf("cache %s has no camera patch table", activeCacheUUID)
	}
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
			a, b, c := s.auditPatch(p, t)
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
