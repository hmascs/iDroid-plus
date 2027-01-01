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
	phone13ProMaxDevice   = "iPhone14,3"
	phoneSE3Device        = "iPhone14,6"
	phone14ProDevice      = "iPhone15,2"
	phone14ProMaxDevice   = "iPhone15,3"
	phonePlus272CacheUUID = "50317d8edd1b3226985df060333cf2b0"
	phonePlus273CacheUUID = "bf6eaaa4390638738546ac1172baa088"

	phone13ProMax272CacheUUID = "9216d71d64583b30b77bb73678dda7e3"
	phone13ProMax273CacheUUID = "a5df7408f36f348c9c4b8572552a1cda"
	phoneSE3272CacheUUID      = "d0201b0c89bd3868b80b8c628d0e9554"
	phoneSE3273CacheUUID      = "e53ca3bf77543291923970b88429d3f6"
	phone14Pro272CacheUUID    = "151c628e9a733f69bd303fa1faf475d8"
	phone14Pro273CacheUUID    = "9a6c5fc6a1163dceb82ed8e3f62471ac"
	phone14ProMax272CacheUUID = "c1e57989673e3dd387464e4af5aa8f06"
	phone14ProMax273CacheUUID = "d9255924305f35ddb9c519dc5605e825"

	phone13ProMax18CacheUUID = "e62e079c8c2535b096f805ddbfee7e0e"
	phoneSE318CacheUUID      = "938f9be94b9c3e9888f4e852c788361c"
	phone14Pro18CacheUUID    = "f4396c5037793662affa0d6fa3e22fd5"
	phone14ProMax18CacheUUID = "f4396c5037793662affa0d6fa3e22fd5"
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
	phone13ProMaxDevice: {
		phone18Build: {phone18Version, phone13ProMax18CacheUUID, firmwareSet{
			ipswSize: 9224154822, systemImage: "043-19235-102.dmg.aea", systemSize: 7046430720,
			cryptexImage: "043-19315-102.dmg.aea", cryptexSize: 1677721600,
			appCryptexImage: "043-18958-102.dmg", appCryptexSize: 16777216,
			deviceTree: "DeviceTree.d64ap.im4p", deviceTreeSize: 48301,
		}},
		phone272Build: {phone272Version, phone13ProMax272CacheUUID, firmwareSet{
			ipswSize: 11548936426, systemImage: "141-09734-223.dmg.aea", systemSize: 8522825728,
			cryptexImage: "141-10360-236.dmg.aea", cryptexSize: 2415919104,
			appCryptexImage: "141-08824-252.dmg", appCryptexSize: 16777216,
			deviceTree: "DeviceTree.d64ap.im4p", deviceTreeSize: 48941,
		}},
		phoneBuild: {phoneVersion, phone13ProMax273CacheUUID, firmwareSet{
			ipswSize: 11679003014, systemImage: "141-82079-108.dmg.aea", systemSize: 8589934592,
			cryptexImage: "141-81368-113.dmg.aea", cryptexSize: 2483027968,
			appCryptexImage: "141-82350-115.dmg", appCryptexSize: 16777216,
			deviceTree: "DeviceTree.d64ap.im4p", deviceTreeSize: 48941,
		}},
	},
	phoneSE3Device: {
		phone18Build: {phone18Version, phoneSE318CacheUUID, firmwareSet{
			ipswSize: 8847873997, systemImage: "043-19022-102.dmg.aea", systemSize: 6710886400,
			cryptexImage: "043-19575-102.dmg.aea", cryptexSize: 1677721600,
			appCryptexImage: "043-18958-102.dmg", appCryptexSize: 16777216,
			deviceTree: "DeviceTree.d49ap.im4p", deviceTreeSize: 47684,
		}},
		phone272Build: {phone272Version, phoneSE3272CacheUUID, firmwareSet{
			ipswSize: 11104859103, systemImage: "141-08816-224.dmg.aea", systemSize: 8120172544,
			cryptexImage: "141-09479-234.dmg.aea", cryptexSize: 2415919104,
			appCryptexImage: "141-08824-252.dmg", appCryptexSize: 16777216,
			deviceTree: "DeviceTree.d49ap.im4p", deviceTreeSize: 48315,
		}},
		phoneBuild: {phoneVersion, phoneSE3273CacheUUID, firmwareSet{
			ipswSize: 11234903380, systemImage: "141-82506-107.dmg.aea", systemSize: 8187281408,
			cryptexImage: "141-81412-114.dmg.aea", cryptexSize: 2483027968,
			appCryptexImage: "141-82350-115.dmg", appCryptexSize: 16777216,
			deviceTree: "DeviceTree.d49ap.im4p", deviceTreeSize: 48312,
		}},
	},
	phone14ProDevice: {
		phone18Build: {phone18Version, phone14Pro18CacheUUID, firmwareSet{
			ipswSize: 9335078348, systemImage: "043-18532-102.dmg.aea", systemSize: 7113539584,
			cryptexImage: "043-18771-102.dmg.aea", cryptexSize: 1677721600,
			appCryptexImage: "043-18958-102.dmg", appCryptexSize: 16777216,
			deviceTree: "DeviceTree.d73ap.im4p", deviceTreeSize: 50046,
		}},
		phone272Build: {phone272Version, phone14Pro272CacheUUID, firmwareSet{
			ipswSize: 11595753374, systemImage: "141-10354-223.dmg.aea", systemSize: 8522825728,
			cryptexImage: "141-09733-235.dmg.aea", cryptexSize: 2415919104,
			appCryptexImage: "141-08824-252.dmg", appCryptexSize: 16777216,
			deviceTree: "DeviceTree.d73ap.im4p", deviceTreeSize: 50817,
		}},
		phoneBuild: {phoneVersion, phone14Pro273CacheUUID, firmwareSet{
			ipswSize: 11725902755, systemImage: "141-82255-107.dmg.aea", systemSize: 8589934592,
			cryptexImage: "141-81192-114.dmg.aea", cryptexSize: 2483027968,
			appCryptexImage: "141-82350-115.dmg", appCryptexSize: 16777216,
			deviceTree: "DeviceTree.d73ap.im4p", deviceTreeSize: 50813,
		}},
	},
	phone14ProMaxDevice: {
		phone18Build: {phone18Version, phone14ProMax18CacheUUID, firmwareSet{
			ipswSize: 9312270690, systemImage: "043-19426-102.dmg.aea", systemSize: 7113539584,
			cryptexImage: "043-19185-102.dmg.aea", cryptexSize: 1677721600,
			appCryptexImage: "043-18958-102.dmg", appCryptexSize: 16777216,
			deviceTree: "DeviceTree.d74ap.im4p", deviceTreeSize: 51570,
		}},
		phone272Build: {phone272Version, phone14ProMax272CacheUUID, firmwareSet{
			ipswSize: 11569906998, systemImage: "141-09780-223.dmg.aea", systemSize: 8522825728,
			cryptexImage: "141-10350-235.dmg.aea", cryptexSize: 2415919104,
			appCryptexImage: "141-08824-252.dmg", appCryptexSize: 16777216,
			deviceTree: "DeviceTree.d74ap.im4p", deviceTreeSize: 52387,
		}},
		phoneBuild: {phoneVersion, phone14ProMax273CacheUUID, firmwareSet{
			ipswSize: 11699962064, systemImage: "141-80994-107.dmg.aea", systemSize: 8589934592,
			cryptexImage: "141-82070-113.dmg.aea", cryptexSize: 2483027968,
			appCryptexImage: "141-82350-115.dmg", appCryptexSize: 16777216,
			deviceTree: "DeviceTree.d74ap.im4p", deviceTreeSize: 52386,
		}},
	},
}

// Each supported phone cache uses the image addresses of the corresponding
// 14 layout, with the few data references and relocated sites recorded below.
func cacheLayout(id string) string {
	switch id {
	case phone13ProMax18CacheUUID, phoneSE318CacheUUID, phone18CacheUUID:
		return phone18CacheUUID
	case phone14Pro18CacheUUID:
		return phone14Pro18CacheUUID
	case phoneCacheUUID, "9216d71d64583b30b77bb73678dda7e3", "d0201b0c89bd3868b80b8c628d0e9554",
		"151c628e9a733f69bd303fa1faf475d8", "c1e57989673e3dd387464e4af5aa8f06",
		phonePlus272CacheUUID:
		return phoneCacheUUID
	case phone273CacheUUID, "a5df7408f36f348c9c4b8572552a1cda", "e53ca3bf77543291923970b88429d3f6",
		"9a6c5fc6a1163dceb82ed8e3f62471ac", "d9255924305f35ddb9c519dc5605e825",
		phonePlus273CacheUUID:
		return phone273CacheUUID
	}
	return id
}

// phoneCacheSpec is one iPhone cache's differences from the corresponding 14
// table: Objective-C strings that moved between caches, the SpringBoard key
// slots (27.3 and the SE3 27.2 cache), and the relocated H264SW site. sums
// holds the SHA-256 of the firmware bytes at sites whose source words differ
// from the 14 layout.
type phoneCacheSpec struct {
	base      string
	icon      iconLayout
	poster    posterLayout
	sbDisplay uint64
	sbOrigin  uint64
	h264Addr  uint64
	sums      map[uint64]string
}

func phoneSpec272(typeID, render uint64, sums map[uint64]string) phoneCacheSpec {
	l := icon272
	l.typeID = typeID
	p := poster272
	p.render = render
	return phoneCacheSpec{base: phoneCacheUUID, icon: l, poster: p, sums: sums}
}

func phoneSpec273(typeID, render uint64, sums map[uint64]string) phoneCacheSpec {
	l := icon273
	l.typeID = typeID
	p := poster273
	p.render = render
	return phoneCacheSpec{base: phone273CacheUUID, icon: l, poster: p, sums: sums}
}

func loadRefAt(pc, target uint64, base, reg uint32) (uint32, uint32) {
	page, _ := adrpAdd(pc, base, target)
	return page, 0xF9400000 | uint32((target&4095)/8)<<10 | base<<5 | reg
}

// springBoardSnapshotPatch pairs the display name and origin X keys at the
// function's two store sites. start is the first patch site.
func springBoardSnapshotPatch(start, displayKey, originKey uint64) []uint32 {
	page, d12 := loadRefAt(start+8, displayKey, 11, 12)
	_, d13 := loadRefAt(start+8, originKey, 11, 13)
	return []uint32{0xA925ABA8, 0xA928DBA9, page, d12, d13, 0xF940018C, 0xF94001AD, 0xA926B7AC}
}

var (
	phone14Pro272Spec = phoneSpec272(0x1f62ae180, 0x1f54431b6, map[uint64]string{
		0x1c2059ed8: "343540eccda8749d44bd843810c4f756be4299e2ab1e44fa1a74193f0e95f4e7",
		0x226a19290: "ee1bfbdd914f006ddc253600450d9620c3533ab7c6d4d675813da2984f959bd3",
	})
	phone14Pro273Spec = phoneSpec273(0x1f65ebde0, 0x1f636f2e0, map[uint64]string{
		0x21f7971a0: "ba6b507701a2df3e00e1d5f6aa819c44d2adb08e4cb4ffcc36577f682118807f",
		0x22a90df84: "d8580a5d032e67524d6e73f8054e349e4abc7fa986d7585e1a78a18ca30e775d",
		0x22a90dfc4: "6ac52eb8c6f44f71afabfb3a0f2a1ee56140ef8fd4dffe738a9bfa4475e4a1c9",
		0x1c30caed8: "d4a2595e129428aa53217f66e2f26de897e167e47a45fad175358f9360591d7c",
		0x22c8c2ec8: "41ecc1c5fb81e7417f1918c74e1fd26053ae76b7b2e35e285ac8c540d99cfca6",
		0x22a1de2cc: "7d6ede1c64efd273725dcc519513c3f2db9c14943956cc86840d73258ffee6dc",
	})
)

var phoneCacheSpecs = map[string]phoneCacheSpec{
	phone13ProMax272CacheUUID: phoneSpec272(0x1f62ae090, 0x1f54430dd, map[uint64]string{
		0x1c2059ed8: "d0286073f0603e01b85ab02db9f4c32e45e5376c7b3d0c7af8d1e3f257ddda40",
	}),
	phoneSE3272CacheUUID: func() phoneCacheSpec {
		s := phoneSpec272(0x1f5d4a368, 0x1f5447385, map[uint64]string{
			0x222ce8d5c: "c080fef79e315b5dc7c30aab2378eca97c8022a9c5607396c6833f3da807b84b",
			0x222d56470: "5eb63c6c34c6782470832fdfdab35f8fee507b13d8987ace9a784d9f84bbc7c0",
			0x2460e7c48: "d7220f3cc6ed767c2798a109054b2e06014a9ab514467421f0cd142280cdb8ed",
			0x227045778: "8b95c2002249b35a572815dee468b8e223b77e8330656d123b58c83d722aa8f5",
			0x2270457b8: "8a2e6e6ea7838c2b187389938b2d71857031f8b5a2e6f55a497fc1afed0edca2",
			0x1c2059ed8: "a980077430dda590e3507b560c2494dd802cc37175ed0a29c66e1db8ea8ba24c",
			0x229366cc8: "79885b6c6bad244e8325119b86d89305f5e2041d3327ba159fcff17395c45ca9",
			0x229366b38: "a60155d8385dce518edc8a8f69f4dd51219d3deffdf16ae8d8043ae464fe5e2a",
			0x229366b5c: "32fde86db19ee7010d9ddbe820edfa45f3e5183b76f676992467161d6941d278",
			0x226a19290: "3d0a5b066f71b01fbb5a1dd288c7cfd613cb4f8a5ddcc0d4b0688ab0e5ef3b7f",
			0x246032c48: "9b8402508b5fcaa482a2300aacc7bbe77762bd698de8c86b7de0ea0d67b7511c",
		})
		s.sbDisplay, s.sbOrigin = 0x268148ca0, 0x268148d08
		s.h264Addr = 0x246032c48
		return s
	}(),
	phone14Pro272CacheUUID:    phone14Pro272Spec,
	phone14ProMax272CacheUUID: phone14Pro272Spec,
	phone13ProMax273CacheUUID: phoneSpec273(0x1f638bcf0, 0x1f636f1f0, map[uint64]string{
		0x1c30caed8: "7ec5e63aa0e2f822dc659216ffa3156bcbb59ba2d55f1d7b658639f0807dc94a",
	}),
	phoneSE3273CacheUUID: func() phoneCacheSpec {
		s := phoneSpec273(0x1f64b0048, 0x1f63734c8, map[uint64]string{
			0x21f7971a0: "3a18b4e3c8a5d6a4fd8ea561ab4563726c22cf547e3f56487ba47c1bea5899e6",
			0x24b156c48: "4770ef8d518cd88ac5fa4498f21a4a6516e435b330f7d003cf85d2df2e6609ca",
			0x22a90df84: "7717d0bc7d0879db39715eac5abf516d9e78efb0661561b9ef8c3315303200d5",
			0x22a90dfc4: "42580e2b8f292d07a1b23120e43c96147036b7a24339b410857606e7a8a19834",
			0x1c30caed8: "7956625f2bea86fee9c619cdb72ba9ab5c4ca853d940bec73e0a6b859d2075e5",
			0x22c8c2ec8: "92fd474519cebba6893a38e59a6fbd2c21a796dc62b6f6922fa59843d8bc4679",
			0x22a1de2cc: "c431e85e41402ed80b4a9243759994e9f4afa61cef0353660a140e2323028cb1",
			0x24b09dc48: "9b8402508b5fcaa482a2300aacc7bbe77762bd698de8c86b7de0ea0d67b7511c",
		})
		s.sbDisplay, s.sbOrigin = 0x2681213d0, 0x268121450
		s.h264Addr = 0x24b09dc48
		return s
	}(),
	phone14Pro273CacheUUID:    phone14Pro273Spec,
	phone14ProMax273CacheUUID: phone14Pro273Spec,
}

// phoneCachePatches returns a new cache's patch table with its own data
// references, sums and relocated sites. ok is false for the original 14 caches.
func phoneCachePatches(id string) ([]codePatch, bool) {
	spec, ok := phoneCacheSpecs[id]
	if !ok {
		return nil, false
	}
	base := codePatches
	if spec.base == phone273CacheUUID {
		base = phone273CodePatches()
	}
	out := append([]codePatch(nil), base...)
	for i := range out {
		p := &out[i]
		if spec.h264Addr != 0 {
			if spec.base == phoneCacheUUID && p.addr == 0x2460E7C48 {
				p.addr = spec.h264Addr
			}
			if spec.base == phone273CacheUUID && p.addr == 0x24B156C48 {
				p.addr = spec.h264Addr
			}
		}
		switch p.addr {
		case 0x1C2059ED8, 0x1C30CAED8:
			p.words = layeredIconCacheAt(spec.icon)
		case posterPC, 0x21F7971A0:
			p.words = posterSnapshotAt(spec.poster)
		case 0x227045778, 0x22A90DF84:
			if spec.sbDisplay != 0 {
				p.words = springBoardSnapshotPatch(p.addr, spec.sbDisplay, spec.sbOrigin)
			}
		}
		if s, ok := spec.sums[p.addr]; ok {
			p.sum = s
		}
	}
	return out, true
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
