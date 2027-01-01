// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"maps"
	"strings"
)

// The phone's iOS identity as an iPhone Air (Hong Kong / global A3517 model), from
// Apple's 27.2.1 (24B156) DeviceTree.d23ap.im4p: the root and product identity
// properties MobileGestalt and UIKit read, and the syscfg values iBoot fills in for
// an A3517 (sales region ZA/A, regulatory model A3517).
const (
	airModel         = "iPhone18,4" // ProductType
	airProductName   = "iPhone Air"
	airRegulatory    = "A3517"
	airRegionInfo    = "ZA/A"
	airModelNumber   = "MG2P4ZP" // 256GB Sky Blue Hong Kong A3517 part number
	airProductIDHex  = "5e62cc977f8444a6357259c1786bcc79a8c0f956"
	airFallbackModel = "iPhone17,1"
	airChromeID      = "com.apple.dt.devicekit.chrome.phone12"
)

// airFills are the syscfg placeholders iBoot fills for an iPhone Air A3517. The
// per-installation serial, MLB, ECID and MACs are overlaid by applyIdentityFills.
var airFills = func() map[string][]byte {
	f := maps.Clone(fills)
	maps.Copy(f, map[string][]byte{
		"region-info":             []byte(airRegionInfo + "\x00"),
		"model-number":            []byte(airModelNumber + "\x00"),
		"regulatory-model-number": []byte(airRegulatory + "\x00"),
	})
	return f
}()

func findDTNode(n *dtNode, name string) *dtNode {
	if v, ok := n.prop("name"); ok && cstr(v) == name {
		return n
	}
	for _, c := range n.children {
		if r := findDTNode(c, name); r != nil {
			return r
		}
	}
	return nil
}

func setDTProp(n *dtNode, name string, value []byte) {
	for i := range n.props {
		if n.props[i].name == name {
			n.props[i].value = value
			n.props[i].placeholder = false
			return
		}
	}
	n.props = append(n.props, dtProp{name: name, value: value})
}

func cstrProp(s string) []byte { return []byte(s + "\x00") }

// Keep the firmware board, SoC and product-id. Media services select board-specific
// resources such as CMCapture.framework/D27 (iPhone 14) or D28 (14 Plus) even when the
// sales model changes.
func applyPhoneSpoof(dt *dtNode) {
	m, _ := dt.prop("model")
	if cstr(m) != phoneModel && cstr(m) != phonePlusDevice {
		return
	}
	setDTProp(dt, "model", cstrProp(airModel))
	product := findDTNode(dt, "product")
	if product == nil {
		return
	}
	for name, value := range map[string][]byte{
		"sub-product-type":           cstrProp(airModel),
		"fdr-product-type":           cstrProp(airModel),
		"product-name":               cstrProp(airProductName),
		"product-description":        cstrProp(airProductName),
		"compatible-device-fallback": cstrProp(airFallbackModel),
		"chrome-identifier":          cstrProp(airChromeID),
		"device-perf-memory-class":   u32(12),
		"graphics-featureset-class":  cstrProp("APPLE10"),
		"graphics-featureset-fallbacks": cstrProp(
			"APPLE9:APPLE8:APPLE7:APPLE6:APPLE5:APPLE4:APPLE3:APPLE3v1:APPLE2:APPLE1:GLES2,0"),
	} {
		setDTProp(product, name, value)
	}
	// The Air advertises Personal Translator in its product node; the iPhone 14
	// tree does not have the property at all.
	if _, ok := product.prop("supports-personal-translator"); !ok {
		setDTProp(product, "supports-personal-translator", u32(1))
	}
}

func isAirTree(dt *dtNode) bool {
	m, _ := dt.prop("model")
	return strings.TrimSpace(cstr(m)) == airModel
}

// applyPhoneSpoofForRoot limits the iPhone Air sales identity to iOS 27 phone
// roots of both supported models (D27AP iPhone 14 and D28AP iPhone 14 Plus). Their
// trees are shared with the older 18.6.2 system slot, which keeps its original model
// identity; roots without a readable SystemVersion (unit-test fixtures) also keep the
// original identity.
func applyPhoneSpoofForRoot(root string, dt *dtNode) {
	version, _, err := systemRelease(root)
	if err != nil || !strings.HasPrefix(version, "27.") {
		return
	}
	applyPhoneSpoof(dt)
}
