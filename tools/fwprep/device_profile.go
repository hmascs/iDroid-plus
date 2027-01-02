// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

// A device profile is the sales identity the phone reports to iOS: the ProductType
// passed to ikernel (--device-model), the PartNumber/RegionInfo/RegulatoryModelNumber
// in the retained DeviceTree, and whether the China-mainland Siri AI path is enabled.
// The firmware board stays D27AP; only the sales identity and runtime model change.
type deviceProfile struct {
	ID          string
	Model       string
	ProductName string
	Regulatory  string
	Region      string
	ModelNumber string
	ChinaAI     bool
}

const (
	deviceProfileFile = "private/var/idroid/device_profile"
)

// Keep this table in sync with app/src/dev/idroid/panel/DeviceModels.java. The
// DeviceTree model-number values omit the retail "/A" suffix, as the firmware does:
// MG364CH/A is stored as MG364CH and the existing Hong Kong identity is MG2P4ZP.
var deviceProfiles = []deviceProfile{
	{
		ID: "air-cn", Model: "iPhone18,4", ProductName: "iPhone Air",
		Regulatory: "A3518", Region: "CH/A", ModelNumber: "MG364CH", ChinaAI: true,
	},
	{
		ID: "pro17-cn", Model: "iPhone18,1", ProductName: "iPhone 17 Pro",
		Regulatory: "A3524", Region: "CH/A", ModelNumber: "MG8T4CH", ChinaAI: true,
	},
	{
		ID: "air-hk", Model: "iPhone18,4", ProductName: "iPhone Air",
		Regulatory: "A3517", Region: "ZA/A", ModelNumber: "MG2P4ZP", ChinaAI: false,
	},
	{
		ID: "air-us", Model: "iPhone18,4", ProductName: "iPhone Air",
		Regulatory: "A3260", Region: "LL/A", ModelNumber: "MG2P4LL", ChinaAI: false,
	},
	{
		ID: "air-jp", Model: "iPhone18,4", ProductName: "iPhone Air",
		Regulatory: "A3516", Region: "J/A", ModelNumber: "MG2P4J", ChinaAI: false,
	},
}

func findDeviceProfile(id string) (deviceProfile, bool) {
	for _, p := range deviceProfiles {
		if p.ID == id {
			return p, true
		}
	}
	return deviceProfile{}, false
}

func isIOS27Root(root string) bool {
	version, _, err := systemRelease(root)
	return err == nil && strings.HasPrefix(version, "27.")
}

func readDeviceProfile(root string) (deviceProfile, error) {
	raw, err := os.ReadFile(filepath.Join(root, deviceProfileFile))
	if err != nil {
		return deviceProfile{}, err
	}
	id := strings.TrimSpace(string(raw))
	p, ok := findDeviceProfile(id)
	if !ok {
		return deviceProfile{}, fmt.Errorf("unknown device profile %q", id)
	}
	return p, nil
}

func writeDeviceProfile(root string, p deviceProfile) error {
	path := filepath.Join(root, deviceProfileFile)
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	return writeFileAtomic(path, []byte(p.ID+"\n"))
}

// applyDeviceProfile writes the sales fields of the chosen preset onto the DeviceTree.
// It runs after applyPhoneSpoofForRoot, so the root model stays the iPhone Air identity
// used by kernel Bluetooth/board classification while the reported sales model changes.
func applyDeviceProfileForRoot(root string, dt *dtNode) {
	if !isIOS27Root(root) || !isAirTree(dt) {
		return
	}
	p, err := readDeviceProfile(root)
	if err != nil {
		return
	}
	applyDeviceProfile(dt, p)
}

func applyDeviceProfile(dt *dtNode, p deviceProfile) {
	product := findDTNode(dt, "product")
	if product == nil {
		return
	}
	for name, value := range map[string][]byte{
		"product-name":            cstrProp(p.ProductName),
		"product-description":     cstrProp(p.ProductName),
		"model-number":            cstrProp(p.ModelNumber),
		"region-info":             cstrProp(p.Region),
		"regulatory-model-number": cstrProp(p.Regulatory),
	} {
		setDTProp(product, name, value)
	}
}
