// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"os"
	"path/filepath"
	"testing"

	"github.com/blacktop/go-plist"
)

func writeDeviceProfileVersion(t *testing.T, root, version, build string) {
	t.Helper()
	dir := filepath.Join(root, "System/Library/CoreServices")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	raw, err := plist.Marshal(map[string]string{
		"ProductName": "iPhone OS", "ProductVersion": version, "ProductBuildVersion": build,
	}, plist.XMLFormat)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "SystemVersion.plist"), raw, 0o644); err != nil {
		t.Fatal(err)
	}
}

func registryNodeProps(t *testing.T, reg value, nodeName string) map[string]string {
	t.Helper()
	var want map[string]string
	var walk func(value)
	walk = func(v value) {
		node, children, ok := registryNodes(v)
		if !ok {
			return
		}
		if name, _ := node.get("name"); name == vStr(nodeName) {
			props, _ := node.get("props")
			d, _ := props.(vDict)
			out := map[string]string{}
			for _, e := range d {
				if b, ok := e.v.(vData); ok {
					out[e.k] = cstr(b)
				}
			}
			want = out
		}
		for _, child := range children {
			walk(child)
		}
	}
	walk(reg)
	if want == nil {
		t.Fatalf("no registry node %q", nodeName)
	}
	return want
}

func TestDeviceProfileChangesSalesIdentityButKeepsAirRootModel(t *testing.T) {
	root := t.TempDir()
	writeDeviceProfileVersion(t, root, "27.3.1", "24C101")
	dir := filepath.Join(root, registryDir)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	dt := identityTree(map[string]string{
		"model": phoneModel, "compatible": "D27AP", "target-type": "D27",
		"model-number": "", "region-info": "", "regulatory-model-number": "",
	})
	dt.children = []*dtNode{identityTree(map[string]string{"name": "product"})}
	if err := os.WriteFile(filepath.Join(dir, registryTree), encodeDT(dt), 0o644); err != nil {
		t.Fatal(err)
	}
	airCN, _ := findDeviceProfile("air-cn")
	if err := writeDeviceProfile(root, airCN); err != nil {
		t.Fatal(err)
	}
	if changed, err := refreshRegistry(root, ""); err != nil || !changed {
		t.Fatalf("refreshRegistry = %v, %v; want true, nil", changed, err)
	}
	reg, err := readRegistry(filepath.Join(dir, registryFile))
	if err != nil {
		t.Fatal(err)
	}
	tree := registryNodeProps(t, reg, "device-tree")
	if tree["model"] != airModel {
		t.Errorf("device-tree model = %q, want %q", tree["model"], airModel)
	}
	product := registryNodeProps(t, reg, "product")
	for k, want := range map[string]string{
		"product-name": "iPhone Air", "model-number": "MG364CH",
		"region-info": "CH/A", "regulatory-model-number": "A3518",
	} {
		if product[k] != want {
			t.Errorf("product %s = %q, want %q", k, product[k], want)
		}
	}

	pro, _ := findDeviceProfile("pro17-cn")
	if err := writeDeviceProfile(root, pro); err != nil {
		t.Fatal(err)
	}
	if err := os.Remove(filepath.Join(dir, registryStamp)); err != nil {
		t.Fatal(err)
	}
	if changed, err := refreshRegistry(root, ""); err != nil || !changed {
		t.Fatalf("refreshRegistry after switch = %v, %v; want true, nil", changed, err)
	}
	reg, err = readRegistry(filepath.Join(dir, registryFile))
	if err != nil {
		t.Fatal(err)
	}
	tree = registryNodeProps(t, reg, "device-tree")
	if tree["model"] != airModel {
		t.Errorf("device-tree model after switch = %q, want %q", tree["model"], airModel)
	}
	product = registryNodeProps(t, reg, "product")
	for k, want := range map[string]string{
		"product-name": "iPhone 17 Pro", "model-number": "MG8T4CH",
		"region-info": "CH/A", "regulatory-model-number": "A3524",
	} {
		if product[k] != want {
			t.Errorf("product %s after switch = %q, want %q", k, product[k], want)
		}
	}
	identity, err := os.ReadFile(filepath.Join(dir, identityFile))
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Contains(identity, []byte("machine="+airModel+"\n")) {
		t.Errorf("identity = %q, want machine=%s", identity, airModel)
	}

	// The same registry version must rebuild after the profile changes.
	if err := os.WriteFile(filepath.Join(dir, registryStamp), []byte("23\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	if changed, err := refreshRegistry(root, ""); err != nil || !changed {
		t.Fatalf("v23 upgrade refreshRegistry = %v, %v; want true, nil", changed, err)
	}
}

func readTestPlist(t *testing.T, path string) map[string]any {
	t.Helper()
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var doc map[string]any
	if _, err := plist.Unmarshal(raw, &doc); err != nil {
		t.Fatalf("%s: %v", path, err)
	}
	return doc
}

func TestEnableSiriAIPreparesPreferencesFlagsAndEligibility(t *testing.T) {
	root := t.TempDir()
	writeDeviceProfileVersion(t, root, "27.3.1", "24C101")
	identityDir := filepath.Join(root, registryDir)
	if err := os.MkdirAll(identityDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(identityDir, identityFile), []byte("machine=iPhone18,4\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	container := filepath.Join(root, "private/var/containers/Data/System/11111111-2222-3333-4444-555555555555")
	if err := os.MkdirAll(container, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := writePlist(filepath.Join(container, mcmMetadataFile), map[string]any{
		"MCMMetadataIdentifier": "com.apple.eligibilityd",
	}); err != nil {
		t.Fatal(err)
	}
	airCN, _ := findDeviceProfile("air-cn")
	if err := enableSiriAI(root, airCN); err != nil {
		t.Fatal(err)
	}

	prefs := readTestPlist(t, filepath.Join(root, assistantBackedupPrefs))
	if v, ok := prefs["Enable Offline Mode For Apple Intelligence"].(bool); !ok || v {
		t.Errorf("Enable Offline Mode For Apple Intelligence = %#v, want false", prefs["Enable Offline Mode For Apple Intelligence"])
	}
	if got := prefs["Session Language"]; got != "zh-CN" {
		t.Errorf("Session Language = %#v, want zh-CN", got)
	}
	if got := prefs["SiriLanguageCode"]; got != "zh-CN" {
		t.Errorf("SiriLanguageCode = %#v, want zh-CN", got)
	}
	if got := prefs["siriAIOverride"]; got != true {
		t.Errorf("siriAIOverride = %#v, want true", got)
	}
	if got := prefs["siriAIInChinaMainland"]; got != true {
		t.Errorf("siriAIInChinaMainland = %#v, want true", got)
	}

	flow := readTestPlist(t, filepath.Join(root, siriPrefsDomain, "IntelligenceFlow.plist"))
	for _, flag := range []string{"Campo", "Linwood", "LinwoodChinaMainland"} {
		m, _ := flow[flag].(map[string]any)
		if en, _ := m["Enabled"].(bool); !en {
			t.Errorf("IntelligenceFlow %s = %#v, want Enabled true", flag, flow[flag])
		}
	}
	siri := readTestPlist(t, filepath.Join(root, siriPrefsDomain, "Siri.plist"))
	for _, flag := range []string{
		"assistant_engine", "assisted_linwood", "linwood_override", "Campo", "Linwood", "LinwoodChinaMainland",
	} {
		m, _ := siri[flag].(map[string]any)
		if en, _ := m["Enabled"].(bool); !en {
			t.Errorf("Siri flag %s = %#v, want Enabled true", flag, siri[flag])
		}
	}

	overridePath := filepath.Join(container, eligibilityOverrides)
	raw, err := os.ReadFile(overridePath)
	if err != nil {
		t.Fatal(err)
	}
	var archive map[string]any
	if _, err := plist.Unmarshal(raw, &archive); err != nil {
		t.Fatalf("eligibility override archive: %v", err)
	}
	if archive["$archiver"] != "NSKeyedArchiver" {
		t.Errorf("$archiver = %#v", archive["$archiver"])
	}
	if top, _ := archive["$top"].(map[string]any); top == nil {
		t.Errorf("$top = %#v, want dictionary", archive["$top"])
	} else if root, ok := top["root"].(plist.UID); !ok || root != plist.UID(1) {
		t.Errorf("$top.root = %#v (%T), want plist.UID(1)", top["root"], top["root"])
	}
	objs, _ := archive["$objects"].([]any)
	if len(objs) < 16 {
		t.Fatalf("eligibility archive objects = %d, want 16", len(objs))
	}
	seen := map[uint64]bool{}
	for _, o := range objs {
		if n, ok := o.(uint64); ok && (n == 122 || n == 155 || n == 96 || n == 4) {
			seen[n] = true
		}
	}
	for _, n := range []uint64{122, 155, 96, 4} {
		if !seen[n] {
			t.Errorf("eligibility archive missing value %d", n)
		}
	}

	fallback := readTestPlist(t, filepath.Join(root, "private/var/db/os_eligibility/eligibility.plist"))
	if _, ok := fallback["OS_ELIGIBILITY_DOMAIN_SIRI_MODE"]; !ok {
		t.Errorf("fallback eligibility cache = %#v", fallback)
	}
}

func TestEnableSiriAISeedsFreshEligibilityContainer(t *testing.T) {
	root := t.TempDir()
	writeDeviceProfileVersion(t, root, "27.3.1", "24C101")
	dir := filepath.Join(root, registryDir)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, identityFile), []byte("machine=iPhone18,4\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	airHK, _ := findDeviceProfile("air-hk")
	if err := enableSiriAI(root, airHK); err != nil {
		t.Fatal(err)
	}
	container := filepath.Join(root, "private/var/containers/Data/System", "E117D3C0-5C72-4B3A-9E05-2F0D8B1C7A42")
	meta := readTestPlist(t, filepath.Join(container, mcmMetadataFile))
	if meta["MCMMetadataIdentifier"] != "com.apple.eligibilityd" {
		t.Errorf("seeded metadata = %#v", meta)
	}
	if _, err := os.Stat(filepath.Join(container, eligibilityOverrides)); err != nil {
		t.Fatalf("override in seeded container: %v", err)
	}
	prefs := readTestPlist(t, filepath.Join(root, assistantBackedupPrefs))
	if prefs["Session Language"] != "en-US" {
		t.Errorf("global Session Language = %#v, want en-US", prefs["Session Language"])
	}
	flow := readTestPlist(t, filepath.Join(root, siriPrefsDomain, "IntelligenceFlow.plist"))
	if m, _ := flow["LinwoodChinaMainland"].(map[string]any); m == nil || m["Enabled"] != false {
		t.Errorf("global LinwoodChinaMainland = %#v, want Enabled false", flow["LinwoodChinaMainland"])
	}
	if got := prefs["siriAIInChinaMainland"]; got != false {
		t.Errorf("global siriAIInChinaMainland = %#v, want false", got)
	}
	siri := readTestPlist(t, filepath.Join(root, siriPrefsDomain, "Siri.plist"))
	if m, _ := siri["LinwoodChinaMainland"].(map[string]any); m == nil || m["Enabled"] != false {
		t.Errorf("global Siri LinwoodChinaMainland = %#v, want Enabled false", siri["LinwoodChinaMainland"])
	}
}

// Turning the Siri AI switch off must take back what enableSiriAI seeded: the switch
// otherwise leaves a previously forced Siri AI state in place.
func TestDisableSiriAIRemovesSeededState(t *testing.T) {
	root := t.TempDir()
	writeDeviceProfileVersion(t, root, "27.3.1", "24C101")
	identityDir := filepath.Join(root, registryDir)
	if err := os.MkdirAll(identityDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(identityDir, identityFile), []byte("machine=iPhone18,4\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	container := filepath.Join(root, "private/var/containers/Data/System/11111111-2222-3333-4444-555555555555")
	if err := os.MkdirAll(container, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := writePlist(filepath.Join(container, mcmMetadataFile), map[string]any{
		"MCMMetadataIdentifier": "com.apple.eligibilityd",
	}); err != nil {
		t.Fatal(err)
	}
	airCN, _ := findDeviceProfile("air-cn")
	if err := enableSiriAI(root, airCN); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(container, eligibilityOverrides)); err != nil {
		t.Fatalf("precondition: override missing after enable: %v", err)
	}
	if err := disableSiriAI(root); err != nil {
		t.Fatal(err)
	}
	prefs := readTestPlist(t, filepath.Join(root, assistantBackedupPrefs))
	for _, key := range siriAIPrefKeys {
		if _, ok := prefs[key]; ok {
			t.Errorf("assistant pref %q survived disable", key)
		}
	}
	for _, name := range []string{"IntelligenceFlow.plist", "Siri.plist"} {
		doc := readTestPlist(t, filepath.Join(root, siriPrefsDomain, name))
		for _, key := range siriAIFlagKeys {
			if _, ok := doc[key]; ok {
				t.Errorf("%s key %q survived disable", name, key)
			}
		}
	}
	if _, err := os.Stat(filepath.Join(container, eligibilityOverrides)); !os.IsNotExist(err) {
		t.Errorf("override still present after disable (err=%v)", err)
	}
	for _, rel := range []string{
		"private/var/db/os_eligibility/eligibility.plist",
		"private/var/db/eligibilityd/eligibility.plist",
	} {
		if _, err := os.Stat(filepath.Join(root, rel)); !os.IsNotExist(err) {
			t.Errorf("%s still present after disable (err=%v)", rel, err)
		}
	}
}

// The App's Siri AI switch reaches fwprep as -siri-ai yes|no. It must not seed
// anything when off, and must take back an earlier seed.
func TestJobCmdSiriAISwitch(t *testing.T) {
	root := t.TempDir()
	writeDeviceProfileVersion(t, root, "27.3.1", "24C101")
	identityDir := filepath.Join(root, registryDir)
	if err := os.MkdirAll(identityDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(identityDir, identityFile), []byte("machine=iPhone18,4\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	airCN, _ := findDeviceProfile("air-cn")
	if err := writeDeviceProfile(root, airCN); err != nil {
		t.Fatal(err)
	}
	if err := jobCmd([]string{"-root", root, "-siri-ai", "no"}); err != nil {
		t.Fatalf("jobCmd -siri-ai no: %v", err)
	}
	if _, err := os.Stat(filepath.Join(root, assistantBackedupPrefs)); !os.IsNotExist(err) {
		t.Errorf("assistant prefs written with -siri-ai no (err=%v)", err)
	}
	if err := jobCmd([]string{"-root", root, "-siri-ai", "yes"}); err != nil {
		t.Fatalf("jobCmd -siri-ai yes: %v", err)
	}
	prefs := readTestPlist(t, filepath.Join(root, assistantBackedupPrefs))
	if prefs["siriAIOverride"] != true {
		t.Errorf("siriAIOverride with -siri-ai yes = %#v, want true", prefs["siriAIOverride"])
	}
	if err := jobCmd([]string{"-root", root, "-siri-ai", "no"}); err != nil {
		t.Fatalf("jobCmd -siri-ai no again: %v", err)
	}
	prefs = readTestPlist(t, filepath.Join(root, assistantBackedupPrefs))
	for _, key := range siriAIPrefKeys {
		if _, ok := prefs[key]; ok {
			t.Errorf("assistant pref %q survived jobCmd -siri-ai no", key)
		}
	}
}
