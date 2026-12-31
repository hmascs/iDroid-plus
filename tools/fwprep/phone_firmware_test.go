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
		build, uuid string
		layout      cameraLayout
		other       cameraLayout
		static      int
	}{
		{phone272Build, phoneCacheUUID, camera272, camera273, len(codePatches)},
		{phoneBuild, phone273CacheUUID, camera273, camera272, 50},
		{phone272Build, phoneCacheUUID, camera272, camera273, len(codePatches)},
	} {
		id, err := hex.DecodeString(tc.uuid)
		if err != nil || len(id) != 16 {
			t.Fatal("invalid cache UUID")
		}
		if err := os.WriteFile(main, append(make([]byte, 0x58), id...), 0600); err != nil {
			t.Fatal(err)
		}
		for _, build := range []string{phone272Build, phoneBuild, "unknown"} {
			if err := checkPhoneCache(dir, build); (err == nil) != (build == tc.build) {
				t.Fatalf("cache %s checked as %s: %v", tc.build, build, err)
			}
		}
		selectCodePatches(dir)
		if activeCacheUUID != tc.uuid || len(activePatches) != tc.static+21 {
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
	if checkPhoneCache(dir, phone272Build) == nil {
		t.Fatal("accepted short cache header")
	}
}
