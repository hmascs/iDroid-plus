// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"crypto/sha256"
	"encoding/hex"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
)

func TestPhoneInstallTargets(t *testing.T) {
	for _, tc := range []struct {
		build, version, os, cryptex, app string
		size                             int64
	}{
		{"24B156", "27.2.1", "141-10327-223.dmg.aea", "141-09773-235.dmg.aea", "141-08824-252.dmg", 11435790353},
		{"24C101", "27.3.1", "141-80802-107.dmg.aea", "141-81792-113.dmg.aea", "141-82350-115.dmg", 11565832408},
		{"22G100", "18.6.2", "043-19442-102.dmg.aea", "043-19195-102.dmg.aea", "043-18958-102.dmg", 9178153651},
	} {
		fw, err := installFirmware(phoneDevice, tc.build, false)
		if err != nil || fw.ipswSize != tc.size || phoneReleases[tc.build].version != tc.version ||
			fw.systemImage != tc.os || fw.cryptexImage != tc.cryptex || fw.appCryptexImage != tc.app ||
			len(fw.members()) != 4 || fw.deviceTree != "DeviceTree.d27ap.im4p" {
			t.Fatalf("%s: firmware = %+v, err = %v", tc.build, fw, err)
		}
		_, err = installFirmware(phoneDevice, tc.build, true)
		if (err == nil) != (tc.build == phoneBuild) {
			t.Errorf("upgrade to %s: %v", tc.build, err)
		}
	}
	home := t.TempDir()
	stage := filepath.Join(home, "root.new")
	if err := os.Mkdir(stage, 0700); err != nil {
		t.Fatal(err)
	}
	for _, args := range [][]string{
		{"-build", "24C100"}, {"-build", "24B156", "-upgrade"},
		{"-build", "24C101", "-device", "iPad14,1"},
	} {
		if err := install(append([]string{"-root", stage, "-firmware", home, "-ikernel", "unused"}, args...)); err == nil {
			t.Fatalf("accepted %v", args)
		}
		if _, err := os.Stat(stage); err != nil {
			t.Fatalf("rejected install touched staging: %v", err)
		}
	}
}

func TestPhoneCacheBuildIsolation(t *testing.T) {
	dir := t.TempDir()
	prev := cameraInventoryOverride
	defer func() {
		cameraInventoryOverride = prev
		selectCodePatches(t.TempDir())
	}()
	cameraInventoryOverride = filepath.Join(dir, "cameras.json")
	inventory := []byte(`{"Back Camera":{"videoWidth":3840,"videoHeight":2160},"Back Ultra Wide Camera":{"DisplayZoom":0.6},"Back Telephoto Camera":{"DisplayZoom":2.5}}`)
	if err := os.WriteFile(cameraInventoryOverride, inventory, 0600); err != nil {
		t.Fatal(err)
	}
	main := filepath.Join(dir, "dyld_shared_cache_arm64e")
	for _, tc := range []struct {
		model, build, uuid string
		layout             cameraLayout
		other              cameraLayout
		static             int
	}{
		{phoneDevice, phone272Build, phoneCacheUUID, camera272, camera273, len(codePatches)},
		{phoneDevice, phoneBuild, phone273CacheUUID, camera273, camera272, 51},
		{phonePlusDevice, phone272Build, phonePlus272CacheUUID, camera272, camera273, len(codePatches)},
		{phonePlusDevice, phoneBuild, phonePlus273CacheUUID, camera273, camera272, 51},
		{phone13ProMaxDevice, phone272Build, phone13ProMax272CacheUUID, camera272, camera273, len(codePatches)},
		{phone13ProMaxDevice, phoneBuild, phone13ProMax273CacheUUID, camera273, camera272, 51},
		{phoneSE3Device, phone272Build, phoneSE3272CacheUUID, camera272, camera273, len(codePatches)},
		{phoneSE3Device, phoneBuild, phoneSE3273CacheUUID, camera273, camera272, 51},
		{phone14ProDevice, phone272Build, phone14Pro272CacheUUID, camera272, camera273, len(codePatches)},
		{phone14ProDevice, phoneBuild, phone14Pro273CacheUUID, camera273, camera272, 51},
		{phone14ProMaxDevice, phone272Build, phone14ProMax272CacheUUID, camera272, camera273, len(codePatches)},
		{phone14ProMaxDevice, phoneBuild, phone14ProMax273CacheUUID, camera273, camera272, 51},
	} {
		id, err := hex.DecodeString(tc.uuid)
		if err != nil || len(id) != 16 {
			t.Fatal("invalid cache UUID")
		}
		if err := os.WriteFile(main, append(make([]byte, 0x58), id...), 0600); err != nil {
			t.Fatal(err)
		}
		for _, model := range []string{phoneDevice, phonePlusDevice, phone13ProMaxDevice, phoneSE3Device,
			phone14ProDevice, phone14ProMaxDevice, "unknown"} {
			for _, build := range []string{phone272Build, phoneBuild, "unknown"} {
				if err := checkPhoneCache(dir, model, build); (err == nil) != (model == tc.model && build == tc.build) {
					t.Fatalf("cache %s %s checked as %s %s: %v", tc.model, tc.build, model, build, err)
				}
			}
		}
		selectCodePatches(dir)
		if activeCacheUUID != tc.uuid || len(activePatches) != tc.static+31 {
			t.Fatalf("%s: selected %d sites for %s", tc.build, len(activePatches), activeCacheUUID)
		}
		used := map[uint64]codePatch{}
		overlay := map[string]int{}
		for _, p := range activePatches {
			if len(p.words) == 0 || p.addr%4 != 0 {
				t.Fatalf("%s: malformed patch %#x", tc.build, p.addr)
			}
			if tc.build == phoneBuild {
				if h, e := hex.DecodeString(p.sum); e != nil || len(h) != sha256.Size {
					t.Fatalf("unverified site %#x", p.addr)
				}
			}
			for i := range p.words {
				a := p.addr + uint64(i)*4
				if _, ok := used[a]; ok {
					t.Fatalf("%s: overlapping sites at %#x", tc.build, a)
				}
				used[a] = p
			}
			if p.cpuSubcache != "" {
				overlay[overlayFile(p)] += len(p.words)
			}
		}
		if !used[tc.layout.slot.addr].camera || used[tc.other.slot.addr].camera {
			t.Fatal("wrong CameraUI layout")
		}
		for _, site := range []uint64{
			tc.layout.superWideSupported.addr, tc.layout.wideDualSupported.addr,
			tc.layout.dualSupported.addr, tc.layout.tripleCamera.addr,
		} {
			if p, ok := used[site]; !ok || !p.camera || len(p.words) != 2 ||
				p.words[0] != 0x52800020 || p.words[1] != 0xD65F03C0 {
				t.Fatalf("%s: missing multi-lens capability patch at %#x", tc.build, site)
			}
		}
		for _, site := range []uint64{tc.layout.wideDualSwitch.addr, tc.layout.wideDualStub.addr} {
			if p, ok := used[site]; !ok || !p.camera {
				t.Fatalf("%s: missing wide-dual continuous zoom patch at %#x", tc.build, site)
			}
		}
		for _, file := range []string{cpuFile, cpuAppsFile, alwaysFile} {
			if n := overlay[file]; n < 1 || n > 64 {
				t.Errorf("%s: %s has %d words", tc.build, file, n)
			}
		}
		if tc.build == phoneBuild {
			for _, a := range []uint64{0x184301BB4, 0x1846BA540, 0x1846BA544} {
				if _, ok := used[a]; ok {
					t.Fatalf("24B156 compositor address %#x on 24C101", a)
				}
			}
			for _, a := range []uint64{0x18433CDC4, 0x1846FA02C, 0x1846FA030} {
				if p := used[a]; p.cpuSubcache != ".01" || overlayFile(p) != cpuFile {
					t.Fatalf("not CPU-only: %#x", a)
				}
			}
			if err := saveRestoreFiles(dir); err == nil || !strings.Contains(err.Error(), "missing shared cache mapping") {
				t.Fatalf("accepted incomplete 24C101 cache: %v", err)
			}
		}
	}
	if err := os.Truncate(main, 0x60); err != nil {
		t.Fatal(err)
	}
	if checkPhoneCache(dir, phoneDevice, phone272Build) == nil {
		t.Fatal("accepted short cache header")
	}
}

func TestPhone18InstallTargets(t *testing.T) {
	for _, tc := range []struct {
		device, tree, system, cryptex string
		size                          int64
		treeSize                      uint64
		uuid                          string
	}{
		{phoneDevice, "DeviceTree.d27ap.im4p", "043-19442-102.dmg.aea", "043-19195-102.dmg.aea", 9178153651, 50862, phone18CacheUUID},
		{phonePlusDevice, "DeviceTree.d28ap.im4p", "043-19423-102.dmg.aea", "043-19182-102.dmg.aea", 9177265316, 48757, phone18CacheUUID},
		{phone13ProMaxDevice, "DeviceTree.d64ap.im4p", "043-19235-102.dmg.aea", "043-19315-102.dmg.aea", 9224154822, 48301, phone13ProMax18CacheUUID},
		{phoneSE3Device, "DeviceTree.d49ap.im4p", "043-19022-102.dmg.aea", "043-19575-102.dmg.aea", 8847873997, 47684, phoneSE318CacheUUID},
		{phone14ProDevice, "DeviceTree.d73ap.im4p", "043-18532-102.dmg.aea", "043-18771-102.dmg.aea", 9335078348, 50046, phone14Pro18CacheUUID},
		{phone14ProMaxDevice, "DeviceTree.d74ap.im4p", "043-19426-102.dmg.aea", "043-19185-102.dmg.aea", 9312270690, 51570, phone14ProMax18CacheUUID},
	} {
		fw, err := installFirmware(tc.device, phone18Build, false)
		if err != nil || fw.ipswSize != tc.size || fw.deviceTree != tc.tree || fw.deviceTreeSize != tc.treeSize ||
			fw.systemImage != tc.system || fw.cryptexImage != tc.cryptex || fw.appCryptexImage != "043-18958-102.dmg" {
			t.Fatalf("%s 22G100: firmware = %+v, err = %v", tc.device, fw, err)
		}
		if got := phoneProfiles[tc.device][phone18Build].uuid; got != tc.uuid {
			t.Fatalf("%s 22G100 cache UUID = %s, want %s", tc.device, got, tc.uuid)
		}
		if _, err := installFirmware(tc.device, phone18Build, true); err == nil {
			t.Fatalf("%s accepted an upgrade to 22G100", tc.device)
		}
	}
	// iPhone 15,2 and 15,3 share the same 18.6.2 main cache; the other models do not.
	if phone14Pro18CacheUUID != phone14ProMax18CacheUUID || phone13ProMax18CacheUUID == phoneSE318CacheUUID {
		t.Fatal("unexpected iOS 18 cache UUID relationships")
	}
}

func TestPhone18CacheSelection(t *testing.T) {
	dir := t.TempDir()
	main := filepath.Join(dir, "dyld_shared_cache_arm64e")
	for _, tc := range []struct {
		device, uuid string
		patches      []codePatch
	}{
		{phoneDevice, phone18CacheUUID, phone18CrashCodePatches},
		{phonePlusDevice, phone18CacheUUID, phone18CrashCodePatches},
		{phone13ProMaxDevice, phone13ProMax18CacheUUID, phone18CodePatches},
		{phoneSE3Device, phoneSE318CacheUUID, phone18CodePatches},
		{phone14ProDevice, phone14Pro18CacheUUID, phone18ProCodePatches},
		{phone14ProMaxDevice, phone14ProMax18CacheUUID, phone18ProCodePatches},
	} {
		raw, err := hex.DecodeString(tc.uuid)
		if err != nil || len(raw) != 16 {
			t.Fatal("invalid iOS 18 cache UUID")
		}
		if err := os.WriteFile(main, append(make([]byte, 0x58), raw...), 0600); err != nil {
			t.Fatal(err)
		}
		if err := checkPhoneCache(dir, tc.device, phone18Build); err != nil {
			t.Fatalf("%s 18.6.2 cache rejected: %v", tc.device, err)
		}
		for _, other := range []string{phoneDevice, phonePlusDevice, phone13ProMaxDevice, phoneSE3Device,
			phone14ProDevice, phone14ProMaxDevice} {
			same := tc.uuid == phoneProfiles[other][phone18Build].uuid
			if err := checkPhoneCache(dir, other, phone18Build); (err == nil) != same {
				t.Fatalf("%s cache checked as %s: %v", tc.device, other, err)
			}
		}
		if err := checkPhoneCache(dir, tc.device, phoneBuild); err == nil {
			t.Fatalf("%s 18.6.2 cache accepted as 27.3.1", tc.device)
		}
		selectCodePatches(dir)
		if len(activePatches) != len(tc.patches) {
			t.Fatalf("%s: selected %d sites, want %d", tc.device, len(activePatches), len(tc.patches))
		}
		for i := range tc.patches {
			if activePatches[i].addr != tc.patches[i].addr || !reflect.DeepEqual(activePatches[i].words, tc.patches[i].words) ||
				activePatches[i].withGPU != tc.patches[i].withGPU {
				t.Fatalf("%s: patch %d = %+v, want %+v", tc.device, i, activePatches[i], tc.patches[i])
			}
		}
		if !restoreForGPUByCache[tc.uuid] {
			t.Fatalf("%s: iOS 18 cache lacks GPU restore", tc.device)
		}
	}
}

func TestPhonePlusInstallTargets(t *testing.T) {
	for _, tc := range []struct {
		build, version, system, cryptex, app string
		size                                 int64
		treeSize                             uint64
	}{
		{"22G100", "18.6.2", "043-19423-102.dmg.aea", "043-19182-102.dmg.aea", "043-18958-102.dmg", 9177265316, 48757},
		{"24B156", "27.2.1", "141-10147-223.dmg.aea", "141-10943-234.dmg.aea", "141-08824-252.dmg", 11434857900, 49433},
		{"24C101", "27.3.1", "141-82286-107.dmg.aea", "141-81573-114.dmg.aea", "141-82350-115.dmg", 11564923858, 49434},
	} {
		fw, err := installFirmware(phonePlusDevice, tc.build, false)
		if err != nil || fw.systemImage != tc.system || fw.cryptexImage != tc.cryptex || fw.appCryptexImage != tc.app ||
			fw.ipswSize != tc.size || fw.deviceTree != "DeviceTree.d28ap.im4p" || fw.deviceTreeSize != tc.treeSize {
			t.Fatalf("%s: firmware = %+v, err = %v", tc.build, fw, err)
		}
		if phoneProfiles[phonePlusDevice][tc.build].version != tc.version {
			t.Fatalf("%s: version = %s", tc.build, phoneProfiles[phonePlusDevice][tc.build].version)
		}
		if _, err = installFirmware(phonePlusDevice, tc.build, true); (err == nil) != (tc.build == phoneBuild) {
			t.Errorf("upgrade to %s: %v", tc.build, err)
		}
	}
	for _, tc := range []struct {
		model, tree string
		size        int64
		treeSize    uint64
		system      string
		cryptex     string
	}{
		{"iPhone14,3", "DeviceTree.d64ap.im4p", 11548936426, 48941, "141-09734-223.dmg.aea", "141-10360-236.dmg.aea"},
		{"iPhone14,6", "DeviceTree.d49ap.im4p", 11104859103, 48315, "141-08816-224.dmg.aea", "141-09479-234.dmg.aea"},
		{"iPhone15,2", "DeviceTree.d73ap.im4p", 11595753374, 50817, "141-10354-223.dmg.aea", "141-09733-235.dmg.aea"},
		{"iPhone15,3", "DeviceTree.d74ap.im4p", 11569906998, 52387, "141-09780-223.dmg.aea", "141-10350-235.dmg.aea"},
	} {
		fw, err := installFirmware(tc.model, phone272Build, false)
		if err != nil || fw.ipswSize != tc.size || fw.deviceTree != tc.tree || fw.deviceTreeSize != tc.treeSize ||
			fw.systemImage != tc.system || fw.cryptexImage != tc.cryptex || fw.appCryptexImage != "141-08824-252.dmg" {
			t.Fatalf("%s 24B156: firmware = %+v, err = %v", tc.model, fw, err)
		}
		if _, err := installFirmware(tc.model, phone272Build, true); err == nil {
			t.Fatalf("%s accepted upgrade to 24B156", tc.model)
		}
		fw, err = installFirmware(tc.model, phoneBuild, true)
		if err != nil || fw.ipswSize == 0 || fw.deviceTree != tc.tree || fw.deviceTreeSize == 0 {
			t.Fatalf("%s 24C101 upgrade: firmware = %+v, err = %v", tc.model, fw, err)
		}
	}
	for _, model := range []string{"iPhone14,8/.."} {
		if _, err := installFirmware(model, phoneBuild, false); err == nil {
			t.Fatalf("accepted unverified device %s", model)
		}
	}
	if _, err := installFirmware(phonePlusDevice, "24C100", false); err == nil {
		t.Fatal("accepted unverified build")
	}
}

func TestPlusOverlayIdentity(t *testing.T) {
	dir := t.TempDir()
	main := filepath.Join(dir, "dyld_shared_cache_arm64e")
	old, newer := codePatches, patchesByCache[phone273CacheUUID]
	defer func() { codePatches, patchesByCache[phone273CacheUUID] = old, newer }()
	b := patchCacheFile(0x48)
	le.PutUint32(b[0x40+28:], 5)
	sum := sha256.Sum256(b[0x1040:0x1044])
	p := codePatch{cpuSubcache: ".01", addr: 0x10040, sum: hex.EncodeToString(sum[:]), words: []uint32{1}}
	if err := os.WriteFile(main+".01", b, 0600); err != nil {
		t.Fatal(err)
	}
	codePatches = []codePatch{p}
	p.words = []uint32{2}
	patchesByCache[phone273CacheUUID] = []codePatch{p}
	for id, word := range map[string]string{phonePlus272CacheUUID: "00000001", phonePlus273CacheUUID: "00000002"} {
		raw, _ := hex.DecodeString(id)
		if err := os.WriteFile(main, append(make([]byte, 0x58), raw...), 0600); err != nil {
			t.Fatal(err)
		}
		if err := saveCPUOverlay(dir); err != nil {
			t.Fatal(err)
		}
		got, err := os.ReadFile(filepath.Join(dir, cpuFile))
		if err != nil || string(got) != "uuid "+id+"\n10040 "+word+"\nend\n" {
			t.Fatalf("wrong overlay or aliased uuid: %q %v", got, err)
		}
	}
}

// TestPhoneCacheVariantTables checks the generated per-cache tables without firmware:
// each table keeps its base table's sites, carries the cache's own icon/poster words and
// relocated H264 site, and reproduces the hard-coded SpringBoard words for the base cache.
func TestPhoneCacheVariantTables(t *testing.T) {
	at := func(table []codePatch, addr uint64) codePatch {
		t.Helper()
		for _, p := range table {
			if p.addr == addr {
				return p
			}
		}
		t.Fatalf("patch at %#x not found", addr)
		return codePatch{}
	}
	base272, base273 := codePatches, phone273CodePatches()
	for _, tc := range []struct {
		base   []codePatch
		addr   uint64
		words  []uint32
		icon   uint64
		poster uint64
	}{
		{base272, 0x227045778, springBoardSnapshotPatch(0x227045778, 0x268144BC0, 0x268144C28),
			0x1C2059ED8, posterPC},
		{base273, 0x22A90DF84, springBoardSnapshotPatch(0x22A90DF84, 0x26811D3A0, 0x26811D420),
			0x1C30CAED8, 0x21F7971A0},
	} {
		if got := at(tc.base, tc.addr).words; !reflect.DeepEqual(got, tc.words) {
			t.Fatalf("base SpringBoard words at %#x = %#x, want %#x", tc.addr, got, tc.words)
		}
		if len(tc.base) == 0 {
			t.Fatal("empty base table")
		}
	}
	// The shared 14 Pro / 14 Pro Max caches must generate identical tables.
	for _, pair := range [][2]string{
		{phone14Pro272CacheUUID, phone14ProMax272CacheUUID},
		{phone14Pro273CacheUUID, phone14ProMax273CacheUUID},
	} {
		a, ok := phoneCachePatches(pair[0])
		if !ok {
			t.Fatalf("no patch table for %s", pair[0])
		}
		b, ok := phoneCachePatches(pair[1])
		if !ok || !reflect.DeepEqual(a, b) {
			t.Fatalf("tables for %s and %s differ", pair[0], pair[1])
		}
	}
	for id, spec := range phoneCacheSpecs {
		table, ok := phoneCachePatches(id)
		if !ok {
			t.Fatalf("no patch table for %s", id)
		}
		base := base272
		if spec.base == phone273CacheUUID {
			base = base273
		}
		if len(table) != len(base) {
			t.Fatalf("%s: %d sites, base has %d", id, len(table), len(base))
		}
		iconAddr, posterAddr, sbAddr := uint64(0x1C2059ED8), uint64(posterPC), uint64(0x227045778)
		if spec.base == phone273CacheUUID {
			iconAddr, posterAddr, sbAddr = 0x1C30CAED8, 0x21F7971A0, 0x22A90DF84
		}
		if got := at(table, iconAddr).words; !reflect.DeepEqual(got, layeredIconCacheAt(spec.icon)) {
			t.Fatalf("%s: icon words not rebuilt", id)
		}
		if got := at(table, posterAddr).words; !reflect.DeepEqual(got, posterSnapshotAt(spec.poster)) {
			t.Fatalf("%s: poster words not rebuilt", id)
		}
		if spec.h264Addr != 0 {
			oldAddr := uint64(0x2460E7C48)
			if spec.base == phone273CacheUUID {
				oldAddr = 0x24B156C48
			}
			for _, p := range table {
				if p.addr == oldAddr {
					t.Fatalf("%s: old H264 site %#x was not relocated", id, oldAddr)
				}
			}
			if p := at(table, spec.h264Addr); p.sum != spec.sums[spec.h264Addr] || p.cpuSubcache == "" {
				t.Fatalf("%s: relocated H264 site is incomplete: %+v", id, p)
			}
		}
		if spec.sbDisplay != 0 {
			if got := at(table, sbAddr).words; !reflect.DeepEqual(got, springBoardSnapshotPatch(sbAddr, spec.sbDisplay, spec.sbOrigin)) {
				t.Fatalf("%s: SpringBoard words not rebuilt", id)
			}
		} else if got, want := at(table, sbAddr).words, at(base, sbAddr).words; !reflect.DeepEqual(got, want) {
			t.Fatalf("%s: SpringBoard words changed unexpectedly", id)
		}
	}
	// 13 Pro Max 27.3 changes the poster string only; its base sum stays valid.
	if got, want := at(mustTable(t, phone13ProMax273CacheUUID), 0x21F7971A0).sum,
		at(base273, 0x21F7971A0).sum; got != want {
		t.Fatalf("13 Pro Max 27.3 poster sum = %s, want base %s", got, want)
	}
}

func mustTable(t *testing.T, id string) []codePatch {
	t.Helper()
	table, ok := phoneCachePatches(id)
	if !ok {
		t.Fatalf("no patch table for %s", id)
	}
	return table
}
