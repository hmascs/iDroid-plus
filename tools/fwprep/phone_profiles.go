// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

const (
	phone18Version        = "18.6.2"
	phone18Build          = "22G100"
	phonePlusDevice       = "iPhone14,8"
	phonePlus272CacheUUID = "50317d8edd1b3226985df060333cf2b0"
	phonePlus273CacheUUID = "bf6eaaa4390638738546ac1172baa088"
)

// Allow only the inspected customer restore combinations. The tree and the
// System images of a D28AP differ from the D27AP even for the same iOS build.
// iOS 18.6.2 is the exception: both iPhone 14 and iPhone 14 Plus use the same
// dyld shared cache (UUID phone18CacheUUID), so its two QuartzCore patches are
// shared. The Android peer (PhoneProfile.java) has the compressed member sizes.
var phoneProfiles = map[string]map[string]phoneRelease{
	phoneDevice: phoneReleases,
	phonePlusDevice: {
		phone18Build: {phone18Version, phone18CacheUUID, firmwareSet{
			ipswSize: 9177265316, systemImage: "043-19423-102.dmg.aea", systemSize: 6979321856,
			cryptexImage: "043-19182-102.dmg.aea", cryptexSize: 1677721600,
			appCryptexImage: "043-18958-102.dmg", appCryptexSize: 16777216,
			deviceTree: "DeviceTree.d28ap.im4p", deviceTreeSize: 48757,
		}},
		phone272Build: {phone272Version, phonePlus272CacheUUID, firmwareSet{
			ipswSize: 11434857900, systemImage: "141-10147-223.dmg.aea", systemSize: 8388608000,
			cryptexImage: "141-10943-234.dmg.aea", cryptexSize: 2415919104,
			appCryptexImage: "141-08824-252.dmg", appCryptexSize: 16777216,
			deviceTree: "DeviceTree.d28ap.im4p", deviceTreeSize: 49433,
		}},
		phoneBuild: {phoneVersion, phonePlus273CacheUUID, firmwareSet{
			ipswSize: 11564923858, systemImage: "141-82286-107.dmg.aea", systemSize: 8455716864,
			cryptexImage: "141-81573-114.dmg.aea", cryptexSize: 2483027968,
			appCryptexImage: "141-82350-115.dmg", appCryptexSize: 16777216,
			deviceTree: "DeviceTree.d28ap.im4p", deviceTreeSize: 49434,
		}},
	},
}

// Each Plus cache has the same image addresses and subcache layout as the
// corresponding 14. All target sites are in subcaches with matching UUIDs.
// Use this only to select code locations. Overlay headers and the camera
// state must always contain the UUID actually read from the cache.
func cacheLayout(id string) string {
	switch id {
	case phonePlus272CacheUUID:
		return phoneCacheUUID
	case phonePlus273CacheUUID:
		return phone273CacheUUID
	}
	return id
}

// Compare the installed machine with the requested one before touching a
// data volume. Only the original iPhone predates the identity sidecar.
func checkInstalledModel(root, model string) error {
	r, err := os.OpenRoot(root)
	if err != nil {
		return err
	}
	defer r.Close()
	raw, err := r.ReadFile(filepath.Join(registryDir, identityFile))
	if err != nil {
		if os.IsNotExist(err) && model == phoneDevice {
			return nil
		}
		return fmt.Errorf("read %s device identity: %w", root, err)
	}
	found := false
	var machine, board string
	for _, line := range strings.Split(string(raw), "\n") {
		if v, ok := strings.CutPrefix(line, "machine="); ok {
			if found {
				return fmt.Errorf("%s: unexpected device identity for %s", root, model)
			}
			machine = v
			found = true
		} else if v, ok := strings.CutPrefix(line, "board="); ok && board == "" {
			board = v
		}
	}
	if !found {
		return fmt.Errorf("%s: missing machine for %s", root, model)
	}
	// A spoofed iOS 27 phone reports the iPhone Air model in its identity
	// sidecar while keeping its D27AP/D28AP board; accept it for that board's
	// phone so upgrades and data migration are not rejected as another device.
	if machine == model {
		return nil
	}
	if machine == airModel {
		if want := map[string]string{phoneDevice: "D27AP", phonePlusDevice: "D28AP"}[model]; want != "" && board == want {
			return nil
		}
	}
	return fmt.Errorf("%s: unexpected device identity for %s", root, model)
}
