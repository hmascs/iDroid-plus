// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"os"
	"path/filepath"
	"testing"
)

func islandFixture(t *testing.T, root string) string {
	t.Helper()
	path := filepath.Join(root, islandCachePath)
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	doc := map[string]any{
		"CacheExtra": map[string]any{
			islandArtworkKey: map[string]any{
				islandSubtypeKey:                  uint64(2532),
				"ArtworkDeviceProductDescription": "iPhone 14",
			},
			islandCapabilityKey: false,
			"OtherKey":          "kept",
		},
		"CacheData": []byte{1, 2, 3, 4},
		"CacheUUID": "uuid",
	}
	if err := writePlist(path, doc); err != nil {
		t.Fatal(err)
	}
	return path
}

func readMarker(t *testing.T, root string) string {
	t.Helper()
	raw, err := os.ReadFile(filepath.Join(root, screenClassMarker))
	if err != nil {
		t.Fatal(err)
	}
	return string(raw)
}

func TestEnableIsland(t *testing.T) {
	root := t.TempDir()
	path := islandFixture(t, root)
	if err := enableIsland(root, true, screenClassIsland); err != nil {
		t.Fatal(err)
	}
	doc := readDict(t, path)
	extra, ok := doc["CacheExtra"].(map[string]any)
	if !ok {
		t.Fatalf("no CacheExtra: %#v", doc)
	}
	art, ok := extra[islandArtworkKey].(map[string]any)
	if !ok {
		t.Fatalf("no artwork dictionary: %#v", extra)
	}
	if !plistIntEquals(art[islandSubtypeKey], 2556) || art["ArtworkDeviceProductDescription"] != "iPhone 14" {
		t.Fatalf("artwork %#v", art)
	}
	if extra[islandCapabilityKey] != true || extra["OtherKey"] != "kept" {
		t.Fatalf("extra %#v", extra)
	}
	if !plistIntEquals(extra[screenClassKey], screenClassIsland) {
		t.Fatalf("main-screen-class %#v", extra[screenClassKey])
	}
	if got := readMarker(t, root); got != "36\n" {
		t.Fatalf("screen class marker %q", got)
	}
	if data, _ := doc["CacheData"].([]byte); !bytes.Equal(data, []byte{1, 2, 3, 4}) || doc["CacheUUID"] != "uuid" {
		t.Fatalf("other keys changed: %#v", doc)
	}

	// A second run leaves the file as it is.
	before, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := enableIsland(root, true, screenClassIsland); err != nil {
		t.Fatal(err)
	}
	after, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(before, after) {
		t.Fatal("already patched cache was rewritten")
	}
}

// Without the Dynamic Island only main-screen-class is pinned: the firmware's notch
// artwork and capability stay as they were, and the marker tells the guest's daemon the
// notch class for a cache made at first boot.
func TestEnableIslandWithoutIsland(t *testing.T) {
	root := t.TempDir()
	path := islandFixture(t, root)
	if err := enableIsland(root, false, screenClassNotch); err != nil {
		t.Fatal(err)
	}
	doc := readDict(t, path)
	extra, ok := doc["CacheExtra"].(map[string]any)
	if !ok {
		t.Fatalf("no CacheExtra: %#v", doc)
	}
	art, ok := extra[islandArtworkKey].(map[string]any)
	if !ok || !plistIntEquals(art[islandSubtypeKey], 2532) {
		t.Fatalf("notch artwork changed: %#v", extra[islandArtworkKey])
	}
	if extra[islandCapabilityKey] != false {
		t.Fatalf("notch capability changed: %#v", extra[islandCapabilityKey])
	}
	if !plistIntEquals(extra[screenClassKey], screenClassNotch) {
		t.Fatalf("main-screen-class %#v", extra[screenClassKey])
	}
	if got := readMarker(t, root); got != "18\n" {
		t.Fatalf("screen class marker %q", got)
	}
}

func TestEnableIslandWithoutCache(t *testing.T) {
	root := t.TempDir()
	if err := enableIsland(root, true, screenClassIsland); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(root, islandCachePath)); !os.IsNotExist(err) {
		t.Fatalf("cache created: %v", err)
	}
	if got := readMarker(t, root); got != "36\n" {
		t.Fatalf("screen class marker %q", got)
	}
}

func TestEnableIslandRejectsBadCache(t *testing.T) {
	root := t.TempDir()
	path := filepath.Join(root, islandCachePath)
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte("not a plist"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := enableIsland(root, true, screenClassIsland); err == nil {
		t.Fatal("bad cache accepted")
	}
	if b, err := os.ReadFile(path); err != nil || string(b) != "not a plist" {
		t.Fatalf("bad cache changed: %q, %v", b, err)
	}
}
