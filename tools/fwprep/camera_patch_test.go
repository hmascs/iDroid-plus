// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"math"
	"testing"
)

func patchAt(t *testing.T, patches []codePatch, addr uint64) codePatch {
	t.Helper()
	for _, p := range patches {
		if p.addr == addr {
			return p
		}
	}
	t.Fatalf("no camera patch at %#x", addr)
	return codePatch{}
}

func TestCameraContinuousZoomPatches(t *testing.T) {
	bits := func(v float64) (uint32, uint32) {
		b := math.Float64bits(v)
		return uint32(b), uint32(b >> 32)
	}
	for _, tc := range []struct {
		build  string
		layout cameraLayout
	}{
		{phone272Build, camera272},
		{phoneBuild, camera273},
	} {
		// Both rear lenses: the wide-dual factor feeds continuous zoom and the
		// triple maximum-zoom stubs scale by wideDual * teleDisplay.
		p := cameraPatchParams{present: true, ultra: true, ultraDisplay: 0.6, tele: true, teleDisplay: 2.5}
		patches := tc.layout.cameraCapabilityPatches(p)
		wideSwitch := patchAt(t, patches, tc.layout.wideDualSwitch.addr)
		if len(wideSwitch.words) != 2 ||
			wideSwitch.words[0] != branch(tc.layout.wideDualSwitch.addr, tc.layout.wideDualStub.addr) ||
			wideSwitch.words[1] != 0xD65F03C0 {
			t.Fatalf("%s: wide-dual switch patch = %#v", tc.build, wideSwitch.words)
		}
		wideStub := patchAt(t, patches, tc.layout.wideDualStub.addr)
		lo, hi := bits(1 / 0.6)
		if len(wideStub.words) != 4 || wideStub.words[0] != 0x5C000040 ||
			wideStub.words[1] != 0xD65F03C0 || wideStub.words[2] != lo || wideStub.words[3] != hi {
			t.Fatalf("%s: wide-dual stub = %#v", tc.build, wideStub.words)
		}
		for _, site := range []cameraSite{tc.layout.videoStub, tc.layout.photoStub} {
			stub := patchAt(t, patches, site.addr)
			lo, hi := bits(2.5 / 0.6)
			if len(stub.words) != 8 || stub.words[1] != 0x5C000061 ||
				stub.words[2] != 0x1E610800 || stub.words[3] != 0xD65F03C0 ||
				stub.words[4] != lo || stub.words[5] != hi ||
				stub.words[6] != 0xD503201F || stub.words[7] != 0xD503201F {
				t.Fatalf("%s: triple max stub at %#x = %#v", tc.build, site.addr, stub.words)
			}
		}

		// Telephoto without the ultra wide: no wide-dual override, and the
		// maximum-zoom scale is just the telephoto display factor.
		p = cameraPatchParams{present: true, tele: true, teleDisplay: 3}
		patches = tc.layout.cameraCapabilityPatches(p)
		for _, site := range []cameraSite{tc.layout.wideDualSwitch, tc.layout.wideDualStub} {
			for _, q := range patches {
				if q.addr == site.addr {
					t.Fatalf("%s: unexpected wide-dual patch at %#x without ultra wide", tc.build, site.addr)
				}
			}
		}
		stub := patchAt(t, patches, tc.layout.videoStub.addr)
		lo, hi = bits(3)
		if stub.words[4] != lo || stub.words[5] != hi {
			t.Fatalf("%s: tele-only max scale = %#x:%#x", tc.build, stub.words[5], stub.words[4])
		}

		// Ultra wide without telephoto: the wide-dual factor is still needed for
		// continuous zoom between the ultra wide and wide cameras.
		p = cameraPatchParams{present: true, ultra: true, ultraDisplay: 0.5}
		patches = tc.layout.cameraCapabilityPatches(p)
		wideStub = patchAt(t, patches, tc.layout.wideDualStub.addr)
		lo, hi = bits(2)
		if wideStub.words[2] != lo || wideStub.words[3] != hi {
			t.Fatalf("%s: ultra-only wide-dual stub = %#x:%#x", tc.build, wideStub.words[3], wideStub.words[2])
		}
		for _, site := range []cameraSite{tc.layout.videoStub, tc.layout.photoStub} {
			for _, q := range patches {
				if q.addr == site.addr {
					t.Fatalf("%s: unexpected triple max stub at %#x without telephoto", tc.build, site.addr)
				}
			}
		}
	}
}
