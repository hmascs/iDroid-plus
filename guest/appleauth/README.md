# Vendored iAuth Apple ID sources

These files are copied verbatim from **tiann/iauth v0.9.0** (commit
`52fdb79`, GPL-3.0-or-later) as the upstream baseline for the gradual
Apple ID port into iDroid+ (`t09phr`, plus `t0b4od` for the NAC daemon).
The upstream SPDX headers are kept.

| File | Upstream purpose |
| --- | --- |
| `auth_compat.mm` | AuthCompat.dylib: AuthKit / Apple Account / Keychain / CDP / MobileActivation / App Store / AMS / Mescal hooks and local-daemon clients (including the NAC client `fetch_nac_relay_sig`). |
| `function_hooks.mm` | C hooks for AuthCompat: keychain akpu/SecAccessControl remap, FairPlay Mach/XPC short-circuit. |
| `idroid_anisetted.mm` | Local Anisette / KBSYNC / SAP-200 daemon (127.0.0.1:6969). |
| `idroid_fairplayd.mm` | Offline FairPlay IPA decryption daemon (127.0.0.1:6968). |
| `idroid_importer.m` | iAuth authorization importer app (`AppleAuthImporter.app`). |
| `idroid_nacd.mm` | On-device Absinthe/NAC daemon (127.0.0.1:19836, `POST /absinthe-sign`): Unicorn ARM64 runs AppleAccount 26A434, extracted on demand from Apple's pinned restore IPSW and SHA-256 verified. |
| `function_hooks.h`, `jbroot.h`, `daemon_setup.h`, `local_request_guard.h` | Shared headers used by the sources above. |

Build and packaging inputs are adapted from the same upstream version and
live beside the sources: `build.sh`, `build_deps.sh`, `fetch_deps.sh`,
`DEBIAN/control`, `pkg/` (launchd plists, TweakInject filter and the
importer app resources), `patches/apple-auth-per-dsid.patch`,
`scripts/pack_deb.py`, `selftest.m` and `selftest.entitlements`
(`td4g72`). Run `guest/appleauth/build.sh` on macOS with Xcode; see
`docs/appleauth.md`.

The fork's own Apple ID implementation (`guest/anisette`,
`guest/storehooks`, `guest/fpdec`, `tools/sapd` and the Android-side
`Sapd`/`Store*` classes) was deleted first in `8203077c`/`cd252a19`/
`e409c03e` (delete-before-port order). This directory is the replacement
source baseline; wiring it into the build and replacing any remaining
fork-only paths comes next (only after `t4ctpn` commits, to avoid
conflicts with in-flight kernel edits).
