// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/blacktop/go-plist"
)

func TestAirKeepsFirmwareMediaProfile(t *testing.T) {
	dt := identityTree(map[string]string{"model": phoneModel, "compatible": "D27AP", "target-type": "D27", "target-sub-type": "D27AP"})
	product := identityTree(map[string]string{"name": "product", "unique-model": "D27AP", "product-id": "original"})
	arm := identityTree(map[string]string{"name": "arm-io", "compatible": "arm-io,t8110"})
	dt.children = []*dtNode{product, arm}
	applyPhoneSpoof(dt)
	for _, tc := range []struct {
		node      *dtNode
		key, want string
	}{
		{dt, "model", airModel}, {dt, "compatible", "D27AP"}, {dt, "target-type", "D27"}, {dt, "target-sub-type", "D27AP"},
		{product, "unique-model", "D27AP"}, {product, "product-id", "original"}, {product, "product-name", "iPhone Air"},
		{arm, "compatible", "arm-io,t8110"},
	} {
		if got, _ := tc.node.prop(tc.key); cstr(got) != tc.want {
			t.Errorf("%s = %q, want %q", tc.key, got, tc.want)
		}
	}
	for _, k := range []string{"chip-id", "board-id"} {
		if !bytes.Equal(airFills[k], fills[k]) {
			t.Errorf("changed %s", k)
		}
	}
}

func TestPhoneSpoofOnlyOnIOS27Roots(t *testing.T) {
	writeVersion := func(root, version, build string) {
		t.Helper()
		dir := filepath.Join(root, "System/Library/CoreServices")
		if err := os.MkdirAll(dir, 0o755); err != nil {
			t.Fatal(err)
		}
		raw, err := plist.Marshal(map[string]string{"ProductVersion": version, "ProductBuildVersion": build}, plist.XMLFormat)
		if err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(dir, "SystemVersion.plist"), raw, 0o644); err != nil {
			t.Fatal(err)
		}
	}
	for _, tc := range []struct {
		model, board, target, version, build, want string
	}{
		{phoneModel, "D27AP", "D27", "27.2.1", "24B156", airModel},
		{phoneModel, "D27AP", "D27", "27.3.1", "24C101", airModel},
		{phoneModel, "D27AP", "D27", "18.6.2", "22G100", phoneModel},
		{phonePlusDevice, "D28AP", "D28", "27.2.1", "24B156", airModel},
		{phonePlusDevice, "D28AP", "D28", "27.3.1", "24C101", airModel},
		{phonePlusDevice, "D28AP", "D28", "18.6.2", "22G100", phonePlusDevice},
	} {
		root := t.TempDir()
		writeVersion(root, tc.version, tc.build)
		dt := identityTree(map[string]string{"model": tc.model, "compatible": tc.board, "target-type": tc.target})
		product := identityTree(map[string]string{"name": "product", "unique-model": tc.board,
			"product-id": "original", "product-name": tc.model})
		dt.children = []*dtNode{product}
		applyPhoneSpoofForRoot(root, dt)
		if got, _ := dt.prop("model"); cstr(got) != tc.want {
			t.Errorf("%s %s (%s): model = %q, want %q", tc.model, tc.version, tc.build, cstr(got), tc.want)
		}
		if got, _ := dt.prop("compatible"); cstr(got) != tc.board {
			t.Errorf("%s %s: compatible = %q, want %q", tc.model, tc.version, cstr(got), tc.board)
		}
		if got, _ := product.prop("unique-model"); cstr(got) != tc.board {
			t.Errorf("%s %s: product unique-model = %q, want %q", tc.model, tc.version, cstr(got), tc.board)
		}
		wantProduct := tc.model
		if strings.HasPrefix(tc.version, "27.") {
			wantProduct = airProductName
		}
		if got, _ := product.prop("product-name"); cstr(got) != wantProduct {
			t.Errorf("%s %s: product-name = %q, want %q", tc.model, tc.version, cstr(got), wantProduct)
		}
	}
}

func TestWriteIdentityAirKeepsPhysicalPanel(t *testing.T) {
	for _, tc := range []struct {
		board, target, want string
	}{
		{"D27AP", "D27", "panel_width=1170\npanel_height=2532\npanel_ppi=460"},
		{"D28AP", "D28", "panel_width=1284\npanel_height=2778\npanel_ppi=458"},
	} {
		lines := strings.Join(writtenIdentity(t, identityTree(map[string]string{
			"model": airModel, "compatible": tc.board, "target-type": tc.target,
		})), "\n")
		for _, want := range []string{"machine=" + airModel, "board=" + tc.board, tc.want} {
			if !strings.Contains(lines, want) {
				t.Errorf("%s: identity %q lacks %q", tc.board, lines, want)
			}
		}
	}
}

func TestInstallRegistryAppliesAirIdentityOnIOS27(t *testing.T) {
	root := t.TempDir()
	dir := filepath.Join(root, "System/Library/CoreServices")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	raw, err := plist.Marshal(map[string]string{
		"ProductVersion": "27.2.1", "ProductBuildVersion": "24B156",
	}, plist.XMLFormat)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "SystemVersion.plist"), raw, 0o644); err != nil {
		t.Fatal(err)
	}
	treePath := filepath.Join(t.TempDir(), "DeviceTree")
	dt := identityTree(map[string]string{
		"model": phoneModel, "compatible": "D27AP", "target-type": "D27",
		"model-number": "", "region-info": "", "regulatory-model-number": "",
	})
	product := identityTree(map[string]string{"name": "product"})
	dt.children = []*dtNode{product}
	if err := os.WriteFile(treePath, encodeDT(dt), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := installRegistry(root, treePath); err != nil {
		t.Fatal(err)
	}
	reg, err := readRegistry(filepath.Join(root, registryDir, registryFile))
	if err != nil {
		t.Fatal(err)
	}
	var check func(value)
	found := 0
	check = func(v value) {
		node, children, ok := registryNodes(v)
		if !ok {
			return
		}
		if name, _ := node.get("name"); name == vStr("device-tree") {
			found++
			props, _ := node.get("props")
			d, _ := props.(vDict)
			get := func(k string) string {
				v, _ := d.get(k)
				b, _ := v.(vData)
				return cstr(b)
			}
			if get("model") != airModel || get("model-number") != airModelNumber || get("region-info") != airRegionInfo {
				t.Errorf("device-tree = model %q, model-number %q, region %q", get("model"), get("model-number"), get("region-info"))
			}
		}
		for _, child := range children {
			check(child)
		}
	}
	check(reg)
	if found == 0 {
		t.Fatal("no device-tree node in registry")
	}
	identity, err := os.ReadFile(filepath.Join(root, registryDir, identityFile))
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Contains(identity, []byte("machine="+airModel+"\n")) {
		t.Errorf("identity = %q, want machine=%s", identity, airModel)
	}
}

func TestUpgradeFromVersion22ReappliesAirIdentityWithoutNewFirmwareTree(t *testing.T) {
	root := t.TempDir()
	sv := filepath.Join(root, "System/Library/CoreServices")
	if err := os.MkdirAll(sv, 0o755); err != nil {
		t.Fatal(err)
	}
	raw, err := plist.Marshal(map[string]string{"ProductVersion": "27.3.1", "ProductBuildVersion": "24C101"}, plist.XMLFormat)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(sv, "SystemVersion.plist"), raw, 0o644); err != nil {
		t.Fatal(err)
	}
	dir := filepath.Join(root, registryDir)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, registryStamp), []byte("22\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	dt := identityTree(map[string]string{"model": phoneModel, "compatible": "D27AP", "target-type": "D27"})
	if err := os.WriteFile(filepath.Join(dir, registryTree), encodeDT(dt), 0o644); err != nil {
		t.Fatal(err)
	}
	if changed, err := refreshRegistry(root, ""); err != nil || !changed {
		t.Fatalf("refreshRegistry = %v, %v; want true, nil", changed, err)
	}
	stamp, err := os.ReadFile(filepath.Join(dir, registryStamp))
	if err != nil || string(stamp) != registryVersion {
		t.Fatalf("stamp = %q, %v; want %q", stamp, err, registryVersion)
	}
	identity, err := os.ReadFile(filepath.Join(dir, identityFile))
	if err != nil || !bytes.Contains(identity, []byte("machine="+airModel+"\n")) {
		t.Fatalf("identity = %q, %v; want machine=%s", identity, err, airModel)
	}
}
