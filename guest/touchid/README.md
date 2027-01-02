# guest/touchid — Mesa Touch ID plugin (`libBKDM1.dylib`)

Ported from [`iola1999/hackios-redmi-k90-annibale`](https://github.com/iola1999/hackios-redmi-k90-annibale)
(`hackios-xnu-userland/userland/src/services/`, commit `fe9f47e9`), MIT licensed — the
licence text is in `LICENSE.hackios-redmi-k90-annibale`.

Files:

| file | origin | local changes |
| --- | --- | --- |
| `bkdm1_mesa.m` | K90 `userland/src/services/bkdm1_mesa.m` | header comment; define `__osLog`/`__osLogTrace` locally (no data-symbol dependency on BiometricSupport); widen the `aks_get_device_state` buffer to 128 bytes for newer iOS structs |
| `bkdm1_private.h`, `bkdm1_policy.h`, `bkdm1_alignment.h` | K90 | none |
| `bkdm1_catacomb.inc`, `bkdm1_trace.inc` | K90 | none |
| `annibale_fp.h` | K90 | none (ABI duplicated by `kernel/biometric.h`, kept in sync by `tests/host/biometrictest.cpp`) |

What changes versus K90 is not the plugin but the device it talks to: iDroid has no
QFS4008 sensor or QTEE trustlet, so `/dev/annibale-fp` is implemented in `kernel/bsd.cpp`
on top of `kernel/biometric.h`:

- "touch" / "match" = Android `BiometricPrompt` shown by the app (`BiometricHost`, over
  `biometric.sock` next to the guest root);
- enrolled templates = the software SEP `sbio` endpoint (template id = identity UUID);
- a successful `for_unlock` match arms the one-shot keybag `BioUnlocked` token (`sls=7`).

Build: `scripts/build-touchid.sh` (macOS with Xcode, iOS SDK), then `scripts/build-apk.sh`
copies it into the APK as `assets/touchid/libBKDM1.dylib`; `GuestFiles` installs it to
`/usr/lib/libBKDM1.dylib` inside the guest. See `docs/touch-id.md`.
