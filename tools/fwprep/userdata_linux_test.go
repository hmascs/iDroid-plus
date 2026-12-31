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
	if err := readData(bytes.NewReader(out.Bytes()), restore, phoneDevice, "24B156", 1000); err != nil {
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
		if readData(bytes.NewReader(bad), "", phoneDevice, "24B156", 1000) == nil {
			t.Fatal("accepted damaged input")
		}
	}
	if readData(bytes.NewReader(raw), "", phoneDevice, "24C101", 1000) == nil || readData(bytes.NewReader(raw), "", "iPad14,1", "24B156", 1000) == nil || readData(bytes.NewReader(raw), "", phoneDevice, "24B156", 1) == nil {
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
			if readData(out, dest, phoneDevice, "test", 1024) == nil {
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
	if err := migrateData("root", "root.new"); err != nil {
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
	if err := os.Rename("root.previous", "root.new"); err != nil {
		t.Fatal(err)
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
