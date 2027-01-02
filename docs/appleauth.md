# Apple Account (iAuth)

The fork's own Apple ID implementation (Anisette, Store hooks, FairPlay, `sapd`) was
removed before this port (`8203077c`, `cd252a19`, `e409c03e`). Apple Account support is
being brought in from the upstream project
[tiann/iauth](https://github.com/tiann/iauth) v0.9.0 (commit `52fdb79`,
GPL-3.0-or-later), in phases.

## Sources in this tree

`guest/appleauth/` holds the upstream sources as they are ported:

| File | Upstream role |
| --- | --- |
| `auth_compat.mm` | `AuthCompat.dylib`: AuthKit / Apple Account / Keychain / CDP / MobileActivation / App Store / AMS / Mescal hooks and local-daemon clients |
| `function_hooks.mm`, `function_hooks.h` | C hooks for AuthCompat: keychain `akpu`/`SecAccessControl` remap, FairPlay short-circuits |
| `idroid_anisetted.mm` | local Anisette / KBSYNC / SAP-200 daemon (`127.0.0.1:6969`) |
| `idroid_fairplayd.mm` | offline FairPlay IPA decryption daemon (`127.0.0.1:6968`) |
| `idroid_importer.m` | the iAuth authorization importer app (`AppleAuthImporter.app`) |
| `idroid_nacd.mm` | device-side NAC daemon (`127.0.0.1:19836`, `POST /absinthe-sign`; Unicorn ARM64 runs AppleAccount 26A434 qualification) |
| `jbroot.h`, `daemon_setup.h`, `local_request_guard.h` | shared headers |

`idroid_nacd.mm` (device-side NAC, `127.0.0.1:19836`, `POST /absinthe-sign`) is in the
tree (`t0b4od`). It runs Unicorn ARM64 with AppleAccount 26A434, extracted on demand from
Apple's official restore archive and SHA-256 verified. `build.sh` compiles it and ships
the `dev.idroid.ext.nacd.plist` launch job.

Also vendored from upstream: `selftest.m`, `selftest.entitlements`, `DEBIAN/control`
(the package version), `pkg/` (launchd plists, TweakInject filter, importer app
resources), `patches/apple-auth-per-dsid.patch`, `scripts/pack_deb.py`, and the upstream
`build.sh`, `build_deps.sh` and `fetch_deps.sh` (adapted so the sources sit directly in
`guest/appleauth/`). The gateway into iDroid+ is the directory itself: put any ported
`.mm`/`.m`/`.h` file there and add it to the file list in `build.sh`.

## Building

Needs macOS with Xcode (iOS SDK 27.0+), `cmake`, `curl`, `python3` and `git`.

```sh
guest/appleauth/build.sh
```

The first run fetches the pinned dependencies into `guest/appleauth/deps/` and builds
their static libraries under `guest/appleauth/build/deps/`:

- [apple-auth](https://github.com/apple-auth/apple-auth) v0.1.3 (`98c862f7`, MIT) plus
  `patches/apple-auth-per-dsid.patch` (per-DSID Store V1 `X-Apple-MD` support)
- [WindySha/iOSStore](https://github.com/WindySha/iOSStore/) (`9883225c`, MIT; NAC and
  FairPlay subsets)
- [Unicorn](https://github.com/unicorn-engine/unicorn) 2.1.1 (`d568885d`,
  GPL-2.0-or-later; aarch64 only, patched for iOS arm64 strict W^X)
- [MbedTLS](https://github.com/Mbed-TLS/mbedtls) 3.6.2 (Apache-2.0)

The script ad-hoc signs the binaries, lints the plists and produces both package
layouts:

- `guest/appleauth/out/dev.idroid.ext.appleauth_<version>_iphoneos-arm64.deb` — Rootless
  (files under `/var/jb`)
- `guest/appleauth/out/dev.idroid.ext.appleauth_<version>_iphoneos-arm64e.deb` — RootHide
  (files at the bootstrap root)

The dependencies are not committed; `guest/appleauth/.gitignore` keeps `deps/`, `build/`
and `out/` out of the tree. `.github/workflows/appleauth.yml` runs the same build on the
`xcode-27` runner and uploads both packages as the `appleauth-debs` artifact.

## Installing

The package installs the upstream way, through the package environment (Irisin):

1. **Settings → 软件包环境**: install the Irisin bootstrap (RootHide, the default layout;
   Rootless uses the `iphoneos-arm64` package) and enable tweak injection.
2. In Irisin, add the repository <https://iauth.cc/>. It also indexes ElleKit, so the
   dependency resolves with it. Alternatively install a `.deb` from GitHub Releases or
   from the build above; when installing manually, install ElleKit first (RootHide:
   <https://apt.owngoal.dev>, Rootless: <https://ellekit.space>), then
   `dev.idroid.ext.appleauth`.
3. Restart iDroid. Daemons shipped by packages are picked up by `fwprep job -packages`
   at the next boot. `<jbroot>` is `/var/jb` for Rootless and a `.jbroot-*` directory for
   RootHide.

The package outside the APK is about 2.5 MB (RootHide 2,508,020 B, Rootless 2,508,126 B at
v0.9.0). At the first iCloud sign-in the device downloads and caches macOS's
`AppleAccount_26A434` (4,771,992 B, about 55 MB uncompressed) under
`<jbroot>/var/db/idroid-auth/`; no Apple binary is bundled. It is reused after that.

## Runtime layout

- **Daemons and ports**: `idroid-anisetted` `127.0.0.1:6969`, `idroid-nacd`
  `127.0.0.1:19836`, `idroid-fairplayd` `127.0.0.1:6968`. All loopback;
  requests with a browser `Origin`/`Sec-Fetch-Site`/non-loopback `Host` get 403.
- **Launch items**: `<jbroot>/Library/LaunchDaemons/dev.idroid.ext.{anisetted,nacd,fairplayd}.plist`
  and the TweakInject filter `<jbroot>/usr/lib/TweakInject/AuthCompat.plist` (which loads
  `AuthCompat.dylib` into the listed processes through ElleKit).
- **App**: `<jbroot>/Applications/AppleAuthImporter.app`.
- **State**: `<jbroot>/var/db/idroid-auth/` (`identity.json`, `gsa_profile.bin`,
  `store_profile.bin`, `md_<dsid>.bin`, `configurator_session.json`, optional
  `AppleAccount_26A434`, `fairplay/`).
- **Logs**: `<jbroot>/tmp/{anisetted,nacd,fairplayd,auth-compat}.log`, rotating at
  512 KB. Touching `<jbroot>/tmp/.run-auth-selftest` before boot runs
  `idroid-auth-selftest` 12 s after `idroid-anisetted` starts
  (`<jbroot>/tmp/auth-selftest.log`).

## Phases

1. **Package through Irisin (current)**: build the complete package (including
   `idroid_nacd.mm`) from the sources in `guest/appleauth/` and install it through Irisin
   exactly as upstream does. The official upstream .deb remains the fallback.
2. **Device verification**: after installing the in-tree package, check the three daemons
   and ports, the Apple Account sign-in flow, and the absence of NAC 400/-4411 errors.
3. **In-APK integration, only if chosen later**: stage the package's files under the
   guest root and register the jobs and State directories above. Nothing is in the APK
   today; a bundled package would add about the same 2.5 MB and still needs the 55 MB
   on-device cache on the first sign-in.

## Checking the build and the device

- After `guest/appleauth/build.sh`, the two `.deb` files, `dpkg-deb -c` (if available)
  and each embedded Mach-O's architecture are expected to match the upstream release:
  `idroid-anisetted`, `AuthCompat.dylib`, `idroid-auth-selftest` and
  `AppleAuthImporter.app` are `arm64e`; `idroid-fairplayd` and `idroid-nacd` are `arm64`
  non-PAC.
- On the device, after entering `iDroid` shell and installing the package:
  `dpkg -s dev.idroid.ext.appleauth` (in the bootstrap), the three launchd jobs
  (`ps`/`launchctl`), `curl http://127.0.0.1:6969/health`, ..., and the logs above.
  For the selftest, touch `<jbroot>/tmp/.run-auth-selftest`, restart and read
  `<jbroot>/tmp/auth-selftest.log`.
- The upstream Python tests in tiann/iauth (not vendored here) cover the jbroot lookup,
  the loopback guard, the tweak filter and the release repository.
