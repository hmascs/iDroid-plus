# rust-backend-perf — the web panel backend, in Rust, measured

Branch: `ai-sync/rust-backend-perf` (based on main `1cdac941`). Owner: ai-sync-coordinator.
Scope: **backend only** — the panel service, its build, CI and site publishing. No frontend
file is touched: `docker/web-panel/viewer.html`, `site/**` and the Java/Kotlin app are unchanged.

## Goal

Replace the Python web panel with a Rust one that keeps every HTTP route, status code and
error body the viewer already used, measure the difference instead of asserting it, and make
the change reversible at runtime.

## Status

Done on this branch, rebuilt and re-measured after rebasing onto main `1cdac941`:

| # | Item | State |
|---|------|-------|
| 1 | Rust panel merged (`67397a03`, `1ce11765`) | in the tree, builds, tests pass |
| 2 | Graceful shutdown, viewer cap, write timeout, `/api/metrics`, per-viewer buffer | done, verified at runtime |
| 3 | `docker/web-panel.py` kept as a runtime fallback (`IDROID_WEB_PANEL_IMPL`) | done, python path exercised |
| 4 | arm64 build fix (turbojpeg lib path was x86-only) | done, **not** built here (no docker) |
| 5 | Site built and checked in CI instead of uploading `site/` | done, build passes locally |
| 6 | Duplicate "2498 delivery" commit | resolved by rebase, see below |
| 7 | `gpu-display-robust` integrated | done, cross-compiles |

## What changed

- `docker/web-panel/src/main.rs` — the panel service.
  - `MAX_VIEWERS = 8` with `ViewerGuard` / `enter_viewer` (CAS); over the limit a viewer gets
    `503 too many viewers` rather than a stream that never starts.
  - `SIGINT`/`SIGTERM` only set an atomic flag; `accept()` polls it, in-flight responses finish
    and `main` returns 0. Before, the process died at 143.
  - `WRITE_TIMEOUT = 20s` on the viewer socket: a suspended tab no longer pins a writer thread.
  - `/api/metrics` — additive JSON (uptime, frames in/encoded/coalesced, viewers, refused
    viewers, bytes out). The existing routes (`/`, `/api/status`, `/frame.jpg`,
    `/stream.mjpg`) keep their paths, methods, fields, status codes and error bodies.
  - `stream_mjpeg` reuses one part buffer per viewer instead of allocating a `Vec` per frame.
- `docker/web-panel/bench.py` — new: a synthetic panel source (FRAME records at a set rate), a
  stream viewer that reports fps and inter-frame P50/P95/max, and a stalled-viewer flood.
- `docker/entrypoint.sh` — `IDROID_WEB_PANEL_IMPL=rust|python|auto` (auto prefers Rust and says
  so when it falls back); an unknown value fails the container instead of guessing.
- `Dockerfile` — the Rust stage, plus: the turbojpeg library/header are linked into
  `/opt/turbojpeg` from `/usr/lib/$(gcc -dumpmachine)`, because the hard-coded
  `/usr/lib/x86_64-linux-gnu` could not work on the arm64 runner `docker.yml` builds on; the
  build fails with a clear message if the static archive is missing; `cargo test` runs before
  the strip; the runtime image keeps `python3-pil` for the fallback.
- `scripts/build-site.py` — the `<html>` tag is matched by pattern (site/index.html spells it
  `<html lang="en" data-lang="en">`, which the exact-string match rejected), and a page that
  writes its own `<head>` gets the site AdSense snippet so the `ads.txt` seller is on every page.
- `.github/workflows/site.yml` — builds with `build-site.py` (which validates hreflang,
  JSON-LD, AdSense, and every internal link and picture), uploads `_site`, deploys only from
  main; a pull request builds without publishing.
- `gpu/host/display_out.hpp` (+23/−1, from `gpu-display-robust`) — `image_available()` waited
  forever on a release the app never confirms (ANR), freezing the picture; now a bounded 500 ms
  wait that recycles the oldest `AImage` and counts the drop.

## Verification (this machine: linux x86_64, 2 cores, 3 GB; no docker, no arm64 host)

Rust panel, with the same libjpeg-turbo as the baseline run on this box:

```
cd docker/web-panel && cargo build --release --locked   # 7.55 s
cargo test --release --locked                            # 2 passed
  encode_frame total: 20.74 ms  (476523 bytes jpeg)   # before rebuilding turbojpeg with SIMD
  encode_frame total: 16.38 ms                        # after, same 1170x2532 -> 720 input
  strip_and_resize:    9.96 ms -> 12.47 ms            # 5 row threads on 2 cores
```

End to end against the same synthetic source (1170x2532 at 30 fps, 10 s of `/stream.mjpg`),
`docker/web-panel/bench.py` on both implementations:

| | Rust panel | `docker/web-panel.py` |
|---|---|---|
| frames delivered | 301 | 268 |
| viewer fps | **30.0** | 26.7 |
| inter-frame P50 | 33.3 ms | 38.0 ms |
| inter-frame P95 | 34.9 ms | 42.1 ms |
| worst gap | 41.3 ms | 51.7 ms |
| JPEG payload | 1045 KiB/s, 34.7 KiB/frame | 889 KiB/s, 33.2 KiB/frame |
| server RSS | 26 MB → 36 MB | 118 MB |
| CPU over 13 s wall | 7.15 s | 8.98 s |
| `SIGTERM` exit code | **0** (in-flight writes finish) | 143 (killed) |
| `/api/metrics` | 200 JSON | 404 (route does not exist there) |

The offer rate is 30 fps, so Rust keeps up and Python falls behind by 3.3 fps: that is the
difference between coalescing a pending frame and queueing one per viewer.

Stalled viewers, 12 at once, never reading (`bench.py hammer --read 0`):

| | Rust | Python |
|---|---|---|
| 200 / 503 / error | **8 / 4 / 0** | 12 / 0 / 0 |
| a normal viewer afterwards | 29.9 fps, P50 33.3 ms | 28.7 fps, P50 34.5 ms |
| server after the flood | alive, `refused_viewers: 4` | alive, 12 blocked writers |
| `SIGTERM` | 0, logs `shutting down after 11.2 s: 318 frame(s) in, 244 encoded, 4 coalesced away` | 143 |

GPU path, after the rebase, with NDK r29 (`aarch64-linux-android33-clang++`, `-std=c++17 -O2
-Wall -Wextra -Werror`): `gpu/host/gpu-host.cpp` compiles, `/tmp/gpu-host-rebased.o` (840544 B).
Host-side display tests (system g++ 11, `-std=c++20`): framepacetest, swapimagestest,
displaygatetest, displayrefreshtest, displayeventstest — all build and run green.

Site, `GITHUB_TOKEN` in the environment only:
`python3 scripts/build-site.py --out /tmp/site-out --releases /tmp/releases.json` →
`83 pages of 41, latest release 0.15.1`, exit 0, `check()` (links, pictures, JSON-LD, hreflang,
AdSense, `ads.txt`) passing. Before the fix it stopped at `/: no <html lang="en">` and then at
`/index.html: no AdSense script`.

## ANR: how to confirm the picture no longer freezes (needs a device)

1. Build and flash the app, open a guest app that keeps drawing (Settings, or a game), and wait
   for the display to be live.
2. Freeze the app's confirmation of a release so the buffer ring fills: `adb shell kill -STOP
   $(adb shell pidof <guest app>)` — the composer stops returning `AImage`s.
3. Watch the screen and `adb logcat -s idroid`: the picture must keep updating, the drop
   counters must climb, and at most five `dropped` lines appear — no "waiting for release"
   stall, no watchdog. On the previous code the picture froze until the app was resumed.
4. `adb shell kill -CONT <pid>` — drawing resumes within one frame, no restart needed.
5. Regression: with the app stopped for over a minute and then resumed, the ring refills and
   `dropped` stops climbing; the log must not show repeated `AImage_deleteAsync` failures.

## Unverified / risks

- **No docker and no arm64 host here**: the `webpanel-builder` stage, the static turbojpeg link
  (`TURBOJPEG_STATIC=1`) and the arm64 image were **not** built. They are reviewed, and the
  arm64 path is what `docker.yml` (`runs-on: ubuntu-24.04-arm`) will exercise. My local build
  links turbojpeg dynamically against `/opt/libjpeg-turbo` (3.2.3, rebuilt with SIMD after
  `nasm` was built from source; `apt-get` cannot reach the archive from this box).
- The numbers above are this 2-core x86 box, not the arm64 image: use them for the Rust/Python
  ratio, not as an absolute expectation. The image also gets SIMD turbojpeg statically, which
  is why the absolute encode time here (16 ms) is not a target.
- `debian:trixie-slim` (main moved there) with `python3-pil` for the fallback: assumed
  available in trixie, not installed here.
- Site: the CI path itself (setup-python, `GITHUB_TOKEN` in the workflow) has not run on
  GitHub; only the local build with a token has.
- Java/Kotlin: unchanged, and not compilable here anyway (JRE only, no SDK).

## Overlap and handoff

- `Dockerfile` and `docker/entrypoint.sh`: mine on this branch; main moved the runtime image to
  `debian:trixie-slim` and I rebased onto that. Anyone else touching the Dockerfile should build
  on this version.
- `scripts/build-site.py` + `.github/workflows/site.yml` are the P1 that `wiring-review` reported
  (the site was uploaded as-is; the build had drifted from the sources). Fixed on the backend
  side only — no `site/**` template or copy was edited. **Handed over: ready to merge**, and
  `wiring-review` should not duplicate the `build-site.py` fix.
- `gpu/host/display_out.hpp` came from `gpu-display-robust`; the merge kept main's records
  byte for byte (`.ai-sync/apk-sign.md`, `ENGINEERING.md` identical to main).

## The duplicate "2498 delivery" commit

`4fb2781b` was my earlier `pull --rebase` flattening main's merge commit `cbdda432` into a
second "deliver 0.14.1 (2498)" commit with identical content. Nothing was force-pushed: while
rebasing this branch onto `1cdac941` I dropped it (`git rebase --skip`), and also dropped
`1cd0bb15`, which only carried a pre-2496 copy of `.ai-sync/apk-sign.md` and `ENGINEERING.md`
that main has since superseded. Neither carried a code change, so the tree is unaffected. If a
branch still points at `4fb2781b`, cherry-pick nothing: it can be deleted, and `git log
--cherry-pick` will show it as already applied.

## Next

- Run the arm64 image build once a docker host is available; check `nasm`/SIMD in the stage
  output and that `ldd /usr/local/bin/web-panel` shows no turbojpeg.
- `docker/web-panel/bench.py` in CI behind a `workflow_dispatch`, so the numbers above stay
  reproducible instead of being a one-off.
- The Android process-cleanup match (`/libikernel.so` → `libikernel*.so`) is app-side Java in
  `Kernel.java`/`FirmwareInstall.java`: left alone here (backend-only scope, and it cannot be
  compiled on this machine). Pick it up on a branch that can build the app.
