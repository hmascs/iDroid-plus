// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"flag"
	"fmt"
	"os"
	"path/filepath"

	"github.com/blacktop/go-plist"
)

// SpringBoard decides whether a phone has the Dynamic Island from MobileGestalt's cache.
// The iPhone 14 (iPhone14,7) firmware reports ArtworkDeviceSubType 2532 and no Dynamic
// Island capability, so its SpringBoard stays on the notched status bar. These two keys
// make it lay out and run the island natively (iPhone 14 Pro's 2556 layout, and the
// capability flag modern iOS checks as well); like the jailbreak/restore tools did, only
// this cache is changed, not the product, board, CPU or serial.
//
// The same cache carries main-screen-class. iOS 27.3's ProgressUI (in DataMigrator's
// migration progress window) looks the class up in a table of iPhone panels, and a panel
// that matches none of them - iDroid's --phone-display can pick any width its
// PhoneDisplay supports, such as 1080x2340 (360 pt at 3x) - is "Unsupported screen
// class", which makes DataMigrator record the migration as failed and SpringBoard never
// reaches the Home Screen. MobileGestalt serves an answer from CacheExtra before working
// it out, so the class is pinned here to a value in that table: the Dynamic Island class
// (36, the iPhone 17/18 Pro panel) with the island, and the d3x notch class (18) without.
const (
	islandArtworkKey    = "oPeik/9e8lQWMszEjbPzng"
	islandSubtypeKey    = "ArtworkDeviceSubType"
	islandCapabilityKey = "YlEtTtHlNesRBMal1CqRaA"
	islandSubtype       = 2556

	screenClassKey    = "fdh+s6j3VijuyrK7xLjd7g" // main-screen-class
	screenClassNotch  = 18
	screenClassIsland = 36
)

// A Data volume made fresh has no MobileGestalt cache until the guest's first boot makes
// one, after this program runs. The guest's daemon reads this file and pins the class in
// the cache as soon as it appears; the number is written here on every boot, so a changed
// display or island setting reaches the next cache the guest builds.
const screenClassMarker = "private/var/root/Library/Caches/com.idroid.screen-class"

// The SystemGroup cache is the one MobileGestalt reads on iOS; the old per-user path is
// kept for roots that still carry one (Kernel.clearMobileGestaltCache removes both).
const (
	islandCachePath   = "private/var/containers/Shared/SystemGroup/systemgroup.com.apple.mobilegestaltcache/Library/Caches/com.apple.MobileGestalt.plist"
	islandLegacyCache = "private/var/mobile/Library/Caches/com.apple.MobileGestalt.plist"
)

func islandCachePaths(root string) []string {
	paths := []string{filepath.Join(root, islandCachePath), filepath.Join(root, islandLegacyCache)}
	shared := filepath.Join(root, "private/var/containers/Shared/SystemGroup")
	if entries, err := os.ReadDir(shared); err == nil {
		first := paths[0]
		for _, e := range entries {
			if !e.IsDir() {
				continue
			}
			p := filepath.Join(shared, e.Name(), "Library/Caches/com.apple.MobileGestalt.plist")
			if p != first {
				paths = append(paths, p)
			}
		}
	}
	return paths
}

func plistIntEquals(v any, want uint64) bool {
	switch n := v.(type) {
	case uint64:
		return n == want
	case int64:
		return n >= 0 && uint64(n) == want
	case int:
		return n >= 0 && uint64(n) == want
	case float64:
		return n == float64(want)
	}
	return false
}

func plistTrue(v any) bool {
	switch n := v.(type) {
	case bool:
		return n
	case uint64:
		return n != 0
	case int64:
		return n != 0
	case int:
		return n != 0
	case float64:
		return n != 0
	}
	return false
}

// patchIslandCache sets the island keys (when island) and main-screen-class in one cache,
// keeping every other key and type. Says whether the file had to change; a missing or
// non-regular file is left alone.
func patchIslandCache(path string, island bool, screenClass int) (bool, error) {
	st, err := os.Lstat(path)
	if os.IsNotExist(err) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	if !st.Mode().IsRegular() {
		return false, nil
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		return false, err
	}
	doc := map[string]any{}
	if _, err := plist.Unmarshal(raw, &doc); err != nil {
		return false, fmt.Errorf("%s: %v", path, err)
	}
	if doc == nil {
		return false, fmt.Errorf("%s: not a dictionary", path)
	}
	extra, ok := doc["CacheExtra"].(map[string]any)
	if !ok {
		return false, fmt.Errorf("%s: no CacheExtra dictionary", path)
	}
	changed := false
	if island {
		art, ok := extra[islandArtworkKey].(map[string]any)
		if !ok {
			if extra[islandArtworkKey] != nil {
				return false, fmt.Errorf("%s: %s is not a dictionary", path, islandArtworkKey)
			}
			art = map[string]any{}
			extra[islandArtworkKey] = art
		}
		if !plistIntEquals(art[islandSubtypeKey], islandSubtype) {
			art[islandSubtypeKey] = uint64(islandSubtype)
			changed = true
		}
		if !plistTrue(extra[islandCapabilityKey]) {
			extra[islandCapabilityKey] = true
			changed = true
		}
	}
	if screenClass > 0 && !plistIntEquals(extra[screenClassKey], uint64(screenClass)) {
		extra[screenClassKey] = uint64(screenClass)
		changed = true
	}
	if !changed {
		return false, nil
	}
	out, err := plist.Marshal(doc, plist.BinaryFormat)
	if err != nil {
		return false, fmt.Errorf("%s: %v", path, err)
	}
	mode := st.Mode().Perm()
	if mode == 0 {
		mode = 0o644
	}
	if err := writeFileAtomicMode(path, out, mode); err != nil {
		return false, fmt.Errorf("%s: %v", path, err)
	}
	return true, nil
}

// enableIsland patches every MobileGestalt cache present in root and writes the class
// marker the guest's daemon uses when it has to make the cache itself. A fresh Data
// volume has none yet: the guest makes it at first boot, and the next boot patches it.
func enableIsland(root string, island bool, screenClass int) error {
	if screenClass <= 0 || screenClass > 999 {
		return fmt.Errorf("island: invalid main-screen-class %d", screenClass)
	}
	marker := filepath.Join(root, screenClassMarker)
	if err := os.MkdirAll(filepath.Dir(marker), 0o755); err != nil {
		return err
	}
	if err := writeFileAtomicMode(marker, []byte(fmt.Sprintf("%d\n", screenClass)), 0o644); err != nil {
		return err
	}
	patched := 0
	for _, path := range islandCachePaths(root) {
		changed, err := patchIslandCache(path, island, screenClass)
		if err != nil {
			return err
		}
		if changed {
			patched++
		}
	}
	if patched == 0 {
		fmt.Println("island: MobileGestalt cache not present or already patched")
	}
	return nil
}

func islandCmd(args []string) error {
	fl := flag.NewFlagSet("island", flag.ExitOnError)
	root := fl.String("root", "", "the root whose MobileGestalt cache to enable the Dynamic Island in")
	island := fl.Bool("island", true, "also set the Dynamic Island artwork and capability keys")
	screenClass := fl.Int("screen-class", screenClassIsland,
		"main-screen-class to write (36 with the Dynamic Island, 18 for the notch)")
	fl.Parse(args)
	if *root == "" || fl.NArg() != 0 {
		usage()
	}
	return enableIsland(*root, *island, *screenClass)
}
