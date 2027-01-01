// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// A device tree root node carrying the given string properties, NUL-terminated
// as the firmware's are.
func identityTree(props map[string]string) *dtNode {
	dt := &dtNode{}
	for name, value := range props {
		dt.props = append(dt.props, dtProp{name: name, value: []byte(value + "\x00")})
	}
	return dt
}

// writeIdentity in a fresh root, returning the identity file's lines (nil when
// there is no file).
func writtenIdentity(t *testing.T, dt *dtNode) []string {
	t.Helper()
	dir := filepath.Join(t.TempDir(), registryDir)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := writeIdentity(dir, dt); err != nil {
		t.Fatal(err)
	}
	b, err := os.ReadFile(filepath.Join(dir, identityFile))
	if os.IsNotExist(err) {
		return nil
	}
	if err != nil {
		t.Fatal(err)
	}
	return strings.Split(strings.TrimSuffix(string(b), "\n"), "\n")
}

func TestWriteIdentityPhone(t *testing.T) {
	// The phone's root has no identity file: ikernel answers as it always has.
	// A file left by another system's root is removed, not kept.
	dir := filepath.Join(t.TempDir(), registryDir)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, identityFile)
	for _, dt := range []*dtNode{
		identityTree(map[string]string{"model": phoneModel}),
		identityTree(nil),
	} {
		// Seed a stale identity before each case: the phone case removes it,
		// so the empty-model case must not inherit that removal.
		if err := os.WriteFile(path, []byte("machine=Watch7,5\n"), 0o644); err != nil {
			t.Fatal(err)
		}
		if err := writeIdentity(dir, dt); err != nil {
			t.Fatal(err)
		}
		if _, err := os.Stat(path); !os.IsNotExist(err) {
			t.Fatalf("identity file kept for the phone: %v", err)
		}
	}
}

func TestWriteIdentityDevices(t *testing.T) {
	for _, c := range []struct {
		model, board, target string
		want                 []string
	}{
		{"Watch7,5", "Watch7,5", "Watch7,5", []string{
			"hostname=Apple-Watch",
			"panel_width=410", "panel_height=502", "panel_ppi=338",
		}},
		{"MacBookAir10,1", "MacBookAir10,1", "MacBookAir10,1", []string{
			"hostname=Mac",
			"panel_width=2560", "panel_height=1600", "panel_ppi=227",
		}},
		{"iPhone14,8", "D28AP", "D28", []string{
			"panel_width=1284", "panel_height=2778", "panel_ppi=458",
		}},
		{"iPhone14,3", "D64AP", "D64", []string{
			"panel_width=1284", "panel_height=2778", "panel_ppi=458",
		}},
		{"iPhone14,6", "D49AP", "D49", []string{
			"panel_width=750", "panel_height=1334", "panel_ppi=326",
		}},
		{"iPhone15,2", "D73AP", "D73", []string{
			"panel_width=1179", "panel_height=2556", "panel_ppi=460",
		}},
		{"iPhone15,3", "D74AP", "D74", []string{
			"panel_width=1290", "panel_height=2796", "panel_ppi=460",
		}},
		{"iPad14,1", "iPad14,1", "iPad14,1", []string{
			"hostname=iPad",
			"panel_width=1488", "panel_height=2266", "panel_ppi=326",
		}},
		// A model with no built-in panel on record gets no panel or hostname
		// lines: ikernel's defaults stand for those.
		{"iPhone99,1", "D99AP", "D99", nil},
	} {
		lines := writtenIdentity(t, identityTree(map[string]string{
			"model": c.model, "compatible": c.board, "target-type": c.target,
		}))
		want := append([]string{
			"machine=" + c.model, "board=" + c.board, "target_type=" + c.target,
		}, c.want...)
		if strings.Join(lines, "\n") != strings.Join(want, "\n") {
			t.Errorf("%s: identity %q, want %q", c.model, lines, want)
		}
	}
}

func TestWriteIdentitySystemVersion(t *testing.T) {
	root := t.TempDir()
	dir := filepath.Join(root, registryDir)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	coreServices := filepath.Join(root, "System/Library/CoreServices")
	if err := os.MkdirAll(coreServices, 0o755); err != nil {
		t.Fatal(err)
	}
	plist := `<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0">
<dict>
	<key>ProductVersion</key>
	<string>26.0</string>
	<key>ProductBuildVersion</key>
	<string>25A100</string>
</dict>
</plist>
`
	if err := os.WriteFile(filepath.Join(coreServices, "SystemVersion.plist"), []byte(plist), 0o644); err != nil {
		t.Fatal(err)
	}
	dt := identityTree(map[string]string{
		"model": "Watch7,1", "compatible": "Watch7,1", "target-type": "Watch7,1",
	})
	if err := writeIdentity(dir, dt); err != nil {
		t.Fatal(err)
	}
	b, err := os.ReadFile(filepath.Join(dir, identityFile))
	if err != nil {
		t.Fatal(err)
	}
	for _, line := range []string{"os_version=26.0", "os_build=25A100"} {
		if !strings.Contains(string(b), line+"\n") {
			t.Errorf("identity %q lacks %q", b, line)
		}
	}

	// A root whose SystemVersion.plist cannot be read still gets an identity,
	// without the version lines.
	if err := os.Remove(filepath.Join(coreServices, "SystemVersion.plist")); err != nil {
		t.Fatal(err)
	}
	if err := writeIdentity(dir, dt); err != nil {
		t.Fatal(err)
	}
	b, err = os.ReadFile(filepath.Join(dir, identityFile))
	if err != nil {
		t.Fatal(err)
	}
	for _, line := range []string{"os_version=", "os_build="} {
		if strings.Contains(string(b), line) {
			t.Errorf("identity %q kept a %s it could not read", b, line)
		}
	}
}

// A phone's identity names the kernel version only for a system older than the one
// ikernel reports by itself.
func TestWriteIdentityOlderPhone(t *testing.T) {
	for _, tc := range []struct{ model, board, target, build, version, panel string }{
		{phoneModel, "D27AP", "D27", "22G100", "18.6.2", ""},
		{phoneModel, "D27AP", "D27", "24B156", "27.2.1", ""},
		{"iPhone14,8", "D28AP", "D28", "22G100", "18.6.2",
			"panel_width=1284\npanel_height=2778\npanel_ppi=458"},
	} {
		build, version := tc.build, tc.version
		root := t.TempDir()
		dir := filepath.Join(root, registryDir)
		coreServices := filepath.Join(root, "System/Library/CoreServices")
		for _, d := range []string{dir, coreServices} {
			if err := os.MkdirAll(d, 0o755); err != nil {
				t.Fatal(err)
			}
		}
		plist := `<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0"><dict><key>ProductVersion</key><string>` + version + `</string><key>ProductBuildVersion</key><string>` + build + `</string></dict></plist>`
		if err := os.WriteFile(filepath.Join(coreServices, "SystemVersion.plist"), []byte(plist), 0o644); err != nil {
			t.Fatal(err)
		}
		dt := identityTree(map[string]string{"model": tc.model, "compatible": tc.board, "target-type": tc.target})
		if err := writeIdentity(dir, dt); err != nil {
			t.Fatal(err)
		}
		b, err := os.ReadFile(filepath.Join(dir, identityFile))
		if err != nil {
			t.Fatal(err)
		}
		want := []string{"machine=" + tc.model, "board=" + tc.board, "target_type=" + tc.target,
			"os_version=" + version, "os_build=" + build}
		if tc.panel != "" {
			want = append(want, tc.panel)
		}
		if kernel := kernelVersions[build]; kernel != "" {
			want = append(want, "kern_version="+kernel)
		} else if strings.Contains(string(b), "kern_version=") {
			t.Errorf("%s %s: identity %q names a kernel version for a system ikernel knows", tc.model, build, b)
		}
		for _, line := range want {
			if !strings.Contains(string(b), line+"\n") {
				t.Errorf("%s %s: identity %q lacks %q", tc.model, build, b, line)
			}
		}
	}
}

func TestWriteIdentityPropertyStrings(t *testing.T) {
	// compatible is a list of NUL-separated strings; the board is the first.
	// Bytes after a property's first NUL are not part of its value.
	dt := &dtNode{props: []dtProp{
		{name: "model", value: []byte("Watch7,3\x00trailing")},
		{name: "compatible", value: []byte("Watch7,3\x00AppleARM\x00")},
		{name: "target-type", value: []byte("Watch7,3\x00")},
	}}
	lines := writtenIdentity(t, dt)
	want := []string{
		"machine=Watch7,3", "board=Watch7,3", "target_type=Watch7,3",
		"hostname=Apple-Watch",
		"panel_width=352", "panel_height=430", "panel_ppi=326",
	}
	if strings.Join(lines, "\n") != strings.Join(want, "\n") {
		t.Errorf("identity %q, want %q", lines, want)
	}
}

func TestWriteIdentityIOS18KernelVersion(t *testing.T) {
	root := t.TempDir()
	dir := filepath.Join(root, "System/Library/Caches/idroid")
	coreServices := filepath.Join(root, "System/Library/CoreServices")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(coreServices, 0o755); err != nil {
		t.Fatal(err)
	}
	plist := `<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0">
<dict><key>ProductVersion</key><string>18.6.2</string>
<key>ProductBuildVersion</key><string>22G100</string></dict>
</plist>
`
	if err := os.WriteFile(filepath.Join(coreServices, "SystemVersion.plist"), []byte(plist), 0o644); err != nil {
		t.Fatal(err)
	}
	dt := identityTree(map[string]string{
		"model": "iPhone15,3", "compatible": "D74AP", "target-type": "D74",
	})
	if err := writeIdentity(dir, dt); err != nil {
		t.Fatal(err)
	}
	b, err := os.ReadFile(filepath.Join(dir, identityFile))
	if err != nil {
		t.Fatal(err)
	}
	for _, line := range []string{
		"os_version=18.6.2", "os_build=22G100",
		"kern_version=Darwin Kernel Version 24.6.0: Tue Jul 15 21:54:59 PDT 2025; root:xnu-11417.140.69~16/RELEASE_ARM64_T8110",
		"panel_width=1290", "panel_height=2796", "panel_ppi=460",
	} {
		if !strings.Contains(string(b), line+"\n") {
			t.Errorf("identity %q lacks %q", b, line)
		}
	}
}
