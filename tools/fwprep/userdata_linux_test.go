// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"archive/tar"
	"bytes"
	"crypto/sha256"
	"io"
	"os"
	"path/filepath"
	"testing"

	"golang.org/x/sys/unix"
)

func volumeFixture(t *testing.T, root, version, build string) string {
	t.Helper()
	dir := filepath.Join(root, volumePath)
	for _, p := range []string{"private/var/mobile/Documents", "private/var/keybags", "sbin", "System/Library/CoreServices", "private/preboot"} {
		if err := os.MkdirAll(filepath.Join(root, p), 0755); err != nil {
			t.Fatal(err)
		}
	}
	for p, content := range map[string]string{
		"sbin/launchd":                                    "SYSTEM ONLY",
		"private/preboot/firmware.dmg":                    "NEVER EXPORT",
		"private/var/mobile/Documents/photo":              "user content",
		"private/var/keybags/sample":                      "fixture",
		"System/Library/CoreServices/SystemVersion.plist": "<plist version=\"1.0\"><dict><key>ProductVersion</key><string>" + version + "</string><key>ProductBuildVersion</key><string>" + build + "</string></dict></plist>",
	} {
		if err := os.WriteFile(filepath.Join(root, p), []byte(content), 0600); err != nil {
			t.Fatal(err)
		}
	}
	return dir
}

func TestDataArchive(t *testing.T) {
	root := t.TempDir()
	dir := volumeFixture(t, root, "27.2.1", "24B156")
	photo := filepath.Join(dir, "mobile/Documents/photo")
	if err := os.Link(photo, photo+"2"); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink("/private/preboot/firmware.dmg", filepath.Join(dir, "mobile/link")); err != nil {
		t.Fatal(err)
	}
	value := []byte{0, 255, 0, 35}
	if err := unix.Setxattr(photo, ownerXattrName, value, 0); err != nil {
		t.Fatal(err)
	}
	var out bytes.Buffer
	if err := exportData(dir, phoneDevice, "24B156", &out); err != nil {
		t.Fatal(err)
	}
	for _, text := range []string{"NEVER EXPORT", "SYSTEM ONLY"} {
		if bytes.Contains(out.Bytes(), []byte(text)) {
			t.Fatal("system image leaked")
		}
	}
	restore := t.TempDir()
	if err := readData(bytes.NewReader(out.Bytes()), restore, phoneDevice, "24B156", 1<<20); err != nil {
		t.Fatal(err)
	}
	p := filepath.Join(restore, "mobile/Documents/photo")
	a, e := os.Stat(p)
	if e != nil {
		t.Fatal(e)
	}
	b, e := os.Stat(p + "2")
	if e != nil || !os.SameFile(a, b) || a.Mode().Perm() != 0600 {
		t.Fatal("lost mode or hard link")
	}
	if v, err := dataAttributes(p); err != nil || v[ownerXattrName] != string(value) {
		t.Fatal("lost xattr", err)
	}
	if link, err := os.Readlink(filepath.Join(restore, "mobile/link")); err != nil || link != "/private/preboot/firmware.dmg" {
		t.Fatal("lost symlink", err)
	}
	raw := out.Bytes()
	for _, bad := range [][]byte{raw[:len(raw)-1], raw[:len(raw)/2], append(bytes.Clone(raw), 0), bytes.Replace(raw, []byte("user content"), []byte("fake content"), 1)} {
		if readData(bytes.NewReader(bad), "", phoneDevice, "24B156", 1<<20) == nil {
			t.Fatal("accepted damaged input")
		}
	}
	if readData(bytes.NewReader(raw), "", phoneDevice, "24C101", 1<<20) == nil || readData(bytes.NewReader(raw), "", "iPad14,1", "24B156", 1<<20) == nil || readData(bytes.NewReader(raw), "", phoneDevice, "24B156", 1) == nil {
		t.Fatal("missing preconditions")
	}
}

func TestDataArchivePaths(t *testing.T) {
	for _, path := range []string{"../outside", "/absolute", "mobile/link/escape", "mobile/../other", "mobile"} {
		t.Run(path, func(t *testing.T) {
			out := new(bytes.Buffer)
			io.WriteString(out, envelope(phoneDevice, "test"))
			w := tar.NewWriter(out)
			for _, h := range []*tar.Header{{Name: ".", Typeflag: tar.TypeDir}, {Name: "mobile", Typeflag: tar.TypeDir}, {Name: "mobile/link", Typeflag: tar.TypeSymlink, Linkname: "../../"}, {Name: path, Typeflag: tar.TypeReg}} {
				if err := w.WriteHeader(h); err != nil {
					t.Fatal(err)
				}
			}
			if err := w.Close(); err != nil {
				t.Fatal(err)
			}
			hash := sha256.Sum256(out.Bytes())
			out.Write(hash[:])
			dest := t.TempDir()
			if readData(out, dest, phoneDevice, "test", 1<<20) == nil {
				t.Fatal("accepted", path)
			}
		})
	}
}

func TestDataUpgrade(t *testing.T) {
	t.Chdir(t.TempDir())
	dir := volumeFixture(t, "root", "27.2.1", "24B156")
	next := volumeFixture(t, "root.new", "27.3.1", "24C101")
	p := filepath.Join(dir, "mobile/Documents/photo")
	if err := os.WriteFile(p, []byte("original"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := migrateData("root", "root.new", phoneDevice); err != nil {
		t.Fatal(err)
	}
	check := func(path, want string) {
		t.Helper()
		b, err := os.ReadFile(path)
		if err != nil || string(b) != want {
			t.Fatal(path, err, string(b))
		}
	}
	check(p, "original")
	check(filepath.Join(next, "mobile/Documents/photo"), "original")
	flush := syncRoot
	syncRoot = func(string) error { return unix.ENOSPC }
	defer func() { syncRoot = flush }()
	if userData([]string{"publish", phoneDevice}) == nil {
		t.Fatal("accepted failed flush")
	}
	if v, _, _ := systemRelease("root"); v != "27.2.1" {
		t.Fatal("lost old root", v)
	}
	if _, err := os.Stat("root.previous"); !os.IsNotExist(err) {
		t.Fatal("failed flush published a snapshot")
	}
	syncRoot = flush
	if err := userData([]string{"publish", phoneDevice}); err != nil {
		t.Fatal(err)
	}
	if v, _, _ := systemRelease("root"); v != "27.3.1" {
		t.Fatal("wrong root", v)
	}
	if err := os.WriteFile(p, []byte("after"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := userData([]string{"rollback", phoneDevice}); err != nil {
		t.Fatal(err)
	}
	check(p, "original")
	check(filepath.Join("root.previous", p[len("root/"):]), "after")
}

func TestDataLinks(t *testing.T) {
	for _, target := range []string{"/data/local/tmp", "/storage/emulated/0", "/proc/self/fd/1", "../../../../escape", "/var/../sdcard/x"} {
		if validDataLink("mobile/link", target) {
			t.Fatal(target)
		}
	}
	for _, target := range []string{"/private/var/mobile", "../keybags", "../../../usr/lib"} {
		if !validDataLink("mobile/link", target) {
			t.Fatal(target)
		}
	}
}

func TestDataImport(t *testing.T) {
	t.Chdir(t.TempDir())
	dir := volumeFixture(t, "root", phoneVersion, phoneBuild)
	photo := filepath.Join("mobile", "Documents", "photo")
	var backup bytes.Buffer
	if err := exportData(dir, phoneDevice, phoneBuild, &backup); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, photo), []byte("current"), 0600); err != nil {
		t.Fatal(err)
	}
	restore := func(data []byte) error {
		if err := os.WriteFile("backup", data, 0600); err != nil {
			t.Fatal(err)
		}
		f, err := os.Open("backup")
		if err != nil {
			t.Fatal(err)
		}
		defer f.Close()
		old := os.Stdin
		os.Stdin = f
		defer func() { os.Stdin = old }()
		return userData([]string{"import", phoneDevice})
	}
	check := func(path, want string) {
		t.Helper()
		b, err := os.ReadFile(path)
		if err != nil || string(b) != want {
			t.Fatal(path, err, string(b))
		}
	}
	raw := backup.Bytes()
	for _, bad := range [][]byte{raw[:len(raw)-1], bytes.Replace(raw, []byte(phoneBuild), []byte("24B156"), 1)} {
		if restore(bad) == nil {
			t.Fatal("invalid import succeeded")
		}
		check(filepath.Join(dir, photo), "current")
	}
	if err := restore(raw); err != nil {
		t.Fatal(err)
	}
	if restore(raw) == nil {
		t.Fatal("overwrote recovery snapshot")
	}
	previous := filepath.Join("data.previous-"+phoneBuild, photo)
	check(previous, "current")
	check(filepath.Join(dir, photo), "user content")
	if err := userData([]string{"undo", phoneDevice}); err != nil {
		t.Fatal(err)
	}
	check(previous, "user content")
	check(filepath.Join(dir, photo), "current")
	check("root/sbin/launchd", "SYSTEM ONLY")
	check("root/private/preboot/firmware.dmg", "NEVER EXPORT")
}

func TestCheckInstalledModelSpoofedAirIdentity(t *testing.T) {
	for _, tc := range []struct {
		name, machine, board string
		models               map[string]bool
	}{
		{"air on D27", airModel, "D27AP", map[string]bool{phoneDevice: true, phonePlusDevice: false}},
		{"air on D28", airModel, "D28AP", map[string]bool{phoneDevice: false, phonePlusDevice: true}},
		{"air without board", airModel, "", map[string]bool{phoneDevice: false, phonePlusDevice: false}},
		{"plus", phonePlusDevice, "D28AP", map[string]bool{phoneDevice: false, phonePlusDevice: true}},
		{"14", phoneDevice, "D27AP", map[string]bool{phoneDevice: true, phonePlusDevice: false}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			root := t.TempDir()
			dir := filepath.Join(root, registryDir)
			if err := os.MkdirAll(dir, 0o700); err != nil {
				t.Fatal(err)
			}
			lines := "machine=" + tc.machine + "\n"
			if tc.board != "" {
				lines += "board=" + tc.board + "\n"
			}
			if err := os.WriteFile(filepath.Join(dir, identityFile), []byte(lines), 0o644); err != nil {
				t.Fatal(err)
			}
			for model, wantOK := range tc.models {
				if err := checkInstalledModel(root, model); (err == nil) != wantOK {
					t.Errorf("checkInstalledModel(%s) = %v, want ok %v", model, err, wantOK)
				}
			}
		})
	}
}

func TestDataPhoneIsolation(t *testing.T) {
	t.Chdir(t.TempDir())
	active := volumeFixture(t, "root", phone272Version, phone272Build)
	next := volumeFixture(t, "root.new", phoneVersion, phoneBuild)
	id := func(root, machine string) {
		t.Helper()
		dir := filepath.Join(root, registryDir)
		if err := os.MkdirAll(dir, 0700); err != nil {
			t.Fatal(err)
		}
		if err := writeIdentity(dir, identityTree(map[string]string{"model": machine})); err != nil {
			t.Fatal(err)
		}
	}
	// An older 14 can lack a machine sidecar. No Plus can.
	if checkInstalledModel("root", phonePlusDevice) == nil || checkInstalledModel("root", phoneDevice) != nil {
		t.Fatal("incorrect legacy fallback")
	}
	id("root", phonePlusDevice)
	if err := os.WriteFile(filepath.Join(active, "mobile/Documents/photo"), []byte("plus"), 0600); err != nil {
		t.Fatal(err)
	}
	for _, op := range []string{"version", "export", "size", "verify", "import", "undo", "publish", "rollback"} {
		if userData([]string{op, phoneDevice}) == nil {
			t.Errorf("%s allowed a different machine", op)
		}
	}
	if migrateData("root", "root.new", phoneDevice) == nil {
		t.Fatal("cross-device migration accepted")
	}
	if err := install([]string{"-root", "root.new", "-firmware", ".", "-ikernel", "unused", "-upgrade", "-device", phoneDevice}); err == nil {
		t.Fatal("cross-device upgrade accepted")
	}
	if _, err := dataVolume("root.new"); err != nil {
		t.Fatalf("rejected upgrade damaged staging: %v", err)
	}
	var archive bytes.Buffer
	if err := exportData(active, phonePlusDevice, phone272Build, &archive); err != nil {
		t.Fatal(err)
	}
	if readData(bytes.NewReader(archive.Bytes()), "", phoneDevice, phone272Build, 1<<20) == nil {
		t.Fatal("accepted a different machine's backup")
	}
	if err := readData(bytes.NewReader(archive.Bytes()), "", phonePlusDevice, phone272Build, 1<<20); err != nil {
		t.Fatal(err)
	}
	if err := migrateData("root", "root.new", phonePlusDevice); err != nil {
		t.Fatal(err)
	}
	if b, err := os.ReadFile(filepath.Join(next, "mobile/Documents/photo")); err != nil || string(b) != "plus" {
		t.Fatalf("lost photo: %q %v", b, err)
	}
	id("root.new", phoneDevice)
	if userData([]string{"publish", phonePlusDevice}) == nil {
		t.Fatal("published a different machine's system")
	}
	id("root.new", phonePlusDevice)
	if err := userData([]string{"publish", phonePlusDevice}); err != nil {
		t.Fatal(err)
	}
	id("root.previous", phoneDevice)
	if userData([]string{"rollback", phonePlusDevice}) == nil {
		t.Fatal("restored a different machine's system")
	}
	id("root.previous", phonePlusDevice)
	if err := userData([]string{"rollback", phonePlusDevice}); err != nil {
		t.Fatal(err)
	}
	if v, b, err := systemRelease("root"); err != nil || v != phone272Version || b != phone272Build {
		t.Fatalf("wrong restored version: %s %s %v", v, b, err)
	}
}
