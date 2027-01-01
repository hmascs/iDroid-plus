// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"crypto/sha256"
	"encoding/hex"
	"os"
	"path/filepath"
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
		{phoneDevice, phone272Build, phoneCacheUUID, camera272, camera273, len(codePatches)},
	} {
		id, err := hex.DecodeString(tc.uuid)
		if err != nil || len(id) != 16 {
			t.Fatal("invalid cache UUID")
		}
		if err := os.WriteFile(main, append(make([]byte, 0x58), id...), 0600); err != nil {
			t.Fatal(err)
		}
		for _, model := range []string{phoneDevice, phonePlusDevice, "unknown"} {
			for _, build := range []string{phone272Build, phoneBuild, phone18Build, "unknown"} {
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

func TestPhone18SharedCache(t *testing.T) {
	dir := t.TempDir()
	main := filepath.Join(dir, "dyld_shared_cache_arm64e")
	id, err := hex.DecodeString(phone18CacheUUID)
	if err != nil || len(id) != 16 {
		t.Fatal("invalid iOS 18 cache UUID")
	}
	if err := os.WriteFile(main, append(make([]byte, 0x58), id...), 0600); err != nil {
		t.Fatal(err)
	}
	for _, model := range []string{phoneDevice, phonePlusDevice} {
		if err := checkPhoneCache(dir, model, phone18Build); err != nil {
			t.Fatalf("%s 18.6.2 cache rejected: %v", model, err)
		}
	}
	for _, tc := range [][2]string{
		{phoneDevice, phone272Build}, {phonePlusDevice, phone272Build},
		{phoneDevice, phoneBuild}, {phonePlusDevice, phoneBuild}, {phonePlusDevice, "unknown"},
	} {
		if err := checkPhoneCache(dir, tc[0], tc[1]); err == nil {
			t.Fatalf("18.6.2 cache accepted as %s %s", tc[0], tc[1])
		}
	}
	selectCodePatches(dir)
	if activeCacheUUID != phone18CacheUUID || len(activePatches) != len(phone18CodePatches) {
		t.Fatalf("selected %d sites for %s", len(activePatches), activeCacheUUID)
	}
	for _, p := range activePatches {
		if p.cpuSubcache != "" || len(p.words) == 0 || p.addr%4 != 0 {
			t.Fatalf("malformed iOS 18 patch %#x", p.addr)
		}
	}
	if !restoreForGPUByCache[phone18CacheUUID] {
		t.Fatal("iOS 18 cache lacks the GPU restore overlay")
	}
	if phone18CodePatches[0].addr != 0x18476B7C4 || phone18CodePatches[1].addr != 0x18488CFE4 {
		t.Fatalf("unexpected iOS 18 patch sites: %+v", phone18CodePatches)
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
	if _, err := installFirmware(phonePlusDevice, phone18Build, false); err != nil || phoneProfiles[phonePlusDevice][phone18Build].uuid != phone18CacheUUID {
		t.Fatalf("iPhone 14 Plus 18.6.2 cache: %v", err)
	}
	if _, err := installFirmware(phoneDevice, phone18Build, false); err != nil || phoneProfiles[phoneDevice][phone18Build].uuid != phone18CacheUUID {
		t.Fatalf("iPhone 14 18.6.2 cache: %v", err)
	}
	for _, model := range []string{"iPhone14,3", "iPhone14,6", "iPhone15,2", "iPhone15,3", "iPhone14,8/.."} {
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
