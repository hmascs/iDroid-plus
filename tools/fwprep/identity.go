// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"

	"github.com/blacktop/go-plist"
)

// ikernel reads the device and installed version beside the registry. Old phone
// roots without a version file keep the historical kernel defaults.
const identityFile = "identity"

const phoneModel = "iPhone14,7"

// The built-in panels, in pixels and pixels an inch, by model (Apple's published sizes).
var panels = map[string][3]int{
	phonePlusDevice:     {1284, 2778, 458},
	phone13ProMaxDevice: {1284, 2778, 458},
	phoneSE3Device:      {750, 1334, 326},
	phone14ProDevice:    {1179, 2556, 460},
	phone14ProMaxDevice: {1290, 2796, 460},
	// Monocular guest display, not the resolution of either physical panel.
	visionDevice:        {1920, 1080, 264},
	"HomeAccessory17,1": {1088, 1088, 220},
	"AppleTV14,1":       {3840, 2160, 160},
	"Watch7,1":          {352, 430, 326}, "Watch7,3": {352, 430, 326}, // Series 9, 41 mm
	"Watch7,2": {396, 484, 326}, "Watch7,4": {396, 484, 326}, // Series 9, 45 mm
	"Watch7,5":       {410, 502, 338},   // Ultra 2
	"MacBookAir10,1": {2560, 1600, 227}, // MacBook Air 13" M1
	// iPad mini (6th generation)
	"iPad14,1": {1488, 2266, 326}, "iPad14,2": {1488, 2266, 326},
}

// The kern.version of the systems older than the one ikernel reports by itself, by build. The
// phone's root has an identity file only for one of these.
var kernelVersions = map[string]string{
	"22G100": "Darwin Kernel Version 24.6.0: Tue Jul 15 21:54:59 PDT 2025; root:xnu-11417.140.69~16/RELEASE_ARM64_T8110",
}

// writeIdentity writes or removes the identity beside the registry in dir, which is
// System/Library/Caches/idroid of a root (or of a directory with nothing else in it).
func writeIdentity(dir string, dt *dtNode) error {
	path := filepath.Join(dir, identityFile)
	m, _ := dt.prop("model")
	model := cstr(m)
	root := filepath.Join(dir, "../../../..")
	version, build, relErr := systemRelease(root)
	kernel := ""
	if relErr == nil {
		kernel = kernelVersions[build]
	}
	if model == "" || (model == phoneModel && relErr != nil) {
		if err := os.Remove(path); err != nil && !os.IsNotExist(err) {
			return err
		}
		return nil
	}
	c, _ := dt.prop("compatible")
	t, _ := dt.prop("target-type")
	lines := []string{"machine=" + model, "board=" + cstr(c), "target_type=" + cstr(t)}
	if strings.HasPrefix(model, "Watch") {
		lines = append(lines, "hostname=Apple-Watch")
	} else if model == visionDevice {
		lines = append(lines, "hostname=Apple-Vision-Pro")
	} else if model == "HomeAccessory17,1" {
		lines = append(lines, "hostname=HomeView")
	} else if strings.HasPrefix(model, "AppleTV") {
		lines = append(lines, "hostname=Apple-TV")
	} else if strings.HasPrefix(model, "Mac") {
		lines = append(lines, "hostname=Mac")
	}
	if strings.HasPrefix(model, "iPad") {
		lines = append(lines, "hostname=iPad")
	}
	if relErr == nil {
		lines = append(lines, "os_version="+version, "os_build="+build)
	}
	if kernel != "" {
		lines = append(lines, "kern_version="+kernel)
	}
	if p, ok := panels[model]; ok {
		lines = append(lines, fmt.Sprintf("panel_width=%d", p[0]), fmt.Sprintf("panel_height=%d", p[1]),
			fmt.Sprintf("panel_ppi=%d", p[2]))
	} else if model == airModel {
		// A spoofed iPhone Air identity keeps the physical board in its DeviceTree.
		// The Air model itself has no entry here, so recover the panel from the board.
		if p, ok := map[string][3]int{
			"D27AP": {1170, 2532, 460},
			"D28AP": {1284, 2778, 458},
		}[cstr(c)]; ok {
			lines = append(lines, fmt.Sprintf("panel_width=%d", p[0]), fmt.Sprintf("panel_height=%d", p[1]),
				fmt.Sprintf("panel_ppi=%d", p[2]))
		}
	}
	return writeFileAtomic(path, []byte(strings.Join(lines, "\n")+"\n"))
}

func systemRelease(root string) (string, string, error) {
	var v struct{ ProductVersion, ProductBuildVersion string }
	raw, err := os.ReadFile(filepath.Join(root, "System/Library/CoreServices/SystemVersion.plist"))
	if err != nil {
		return "", "", err
	}
	if _, err = plist.Unmarshal(raw, &v); err != nil {
		return "", "", err
	}
	if v.ProductVersion == "" || v.ProductBuildVersion == "" {
		return "", "", errors.New("missing system version")
	}
	return v.ProductVersion, v.ProductBuildVersion, nil
}
