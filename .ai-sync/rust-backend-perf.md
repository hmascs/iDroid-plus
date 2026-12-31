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

---

# Round 2 — contract equivalence, one encode per frame, and the arm64 image

Everything below ran on this branch on a 2-core x86 box with libjpeg-turbo 3.2.3 built
from source (`/opt/libjpeg-turbo`, static + shared), a 1170×2532 panel source at 30 fps,
and the arm64 runner in GitHub Actions for the image.

## 1. Contract equivalence against the Python panel

`docker/web-panel/contract.py` starts a fake panel source and both panels (the Rust binary
and `docker/web-panel.py`), sends the same request list over raw sockets, and compares
status codes, `Content-Type`, body hashes, `Content-Length`, the MJPEG boundary, decodability
of the first part, and the JSON field set:

```
LD_LIBRARY_PATH=/opt/libjpeg-turbo/lib64 python3 docker/web-panel/contract.py --json /tmp/contract.json
→ 24/26 checks match
documented differences:
  - server header: 'web-panel' vs 'BaseHTTP/0.6 Python/3.12.11'
  - /api/metrics absent on the Python panel: status 404 (the route is new)
```

Two real incompatibilities were found by that script and fixed in the Rust panel:

- **404/503 bodies.** The Python panel inherits `BaseHTTPRequestHandler.error_message_format`,
  so a 404 is `<!DOCTYPE HTML>` / `Error code:` / `Message:` / `Error code explanation:`,
  with `Content-Type: text/html;charset=utf-8` (**no space**). The Rust panel answered
  `HTTP Status 404 - Not Found` with `text/html; charset=utf-8` (with a space). A viewer that
  parses the error body, or a proxy that matches the content type literally, sees a different
  document. `error_body()` is now a byte-for-byte copy of the Python template, `explain()`
  carries the Python explanation strings for 400/403/404/413/431/501/503, and the content
  type lost its space.
- **`/api/status.frames` is a counter**, not a per-response value, so the script compares every
  other field strictly and excludes `frames`. That is a script-side fix, not a panel change.

## 2. Frontend audit (read-only)

`docker/web-panel/viewer.html` consumes the stream as `<img id="screen" src="/stream.mjpg">`
and polls `/api/status` once a second. It has **no** `onerror` handler, no 503 branch and no
reconnect logic. So a refused viewer is a broken image until the user reloads, and a dropped
stream stays frozen with no retry. Nothing in the frontend was touched; the backend carries
the whole burden, which is why the default viewer cap is 8 rather than 4, why the cap is
configurable, why a refusal is logged at a limited rate, and why the write timeout dropped
from 20 s to 5 s (a suspended tab gives its slot back in 5 s, not 20 s).

## 3. Encoding and broadcast

The panel already encodes **once per frame** and hands out `Arc<Vec<u8>>`: `State.jpeg` holds
`Option<Arc<Vec<u8>>>` plus `jpeg_seq`, and every `stream_mjpeg` viewer clones the `Arc` and
writes the same part buffer (`Content-Length` is fixed per part, so a shared `Bytes` would not
help the socket write). With no consumer in the last 2 s the encoder skips encoding entirely.

Measured proof, `encoded_during` in `bench.py` (frames encoded inside a 10 s window at 30 fps):

| viewers | frames encoded in 10 s | interpretation |
|---|---|---|
| 1 | 300 | one encode per frame |
| 4 | 300 | one encode per frame, not four |
| 8 | 299–300 | still one per frame |
| 12 | 299 (4 refused) | still one per frame |

The **gap** was the catch-up path: a viewer that connects to a static screen re-encodes if the
last JPEG is older than the last frame, so N viewers arriving together encoded N times.
`Bridge.catchup: Mutex<()>` now single-flights it — the winner re-checks freshness inside the
lock, the losers take its `Arc`.

## 4. The matrix (same box, same source, `bench.py sweep --impl rust|python`)

```
rust   1 viewer : 29.9 fps, P50 33.3, P95 36.1, P99 38.9 ms, first frame  85 ms, RSS  44 MB, 1040 KiB/s
rust   4 viewers: 29.7 fps, P50 33.3, P95 36.4, P99 40.3 ms, first frame 123 ms, RSS  55 MB, 4126 KiB/s
rust   8 viewers: 29.2 fps, P50 33.3, P95 35.9, P99 76.5 ms, first frame 117 ms, RSS 115 MB, 8100 KiB/s
rust  12 viewers: 27.9 fps, P50 33.3, P95 35.0, P99 43.3 ms, 4 refused,     RSS 210 MB
python 1 viewer : 19.2 fps, P50 57.7, P95 64.9, P99 76.9 ms, first frame 3 ms,  RSS  82 MB,  637 KiB/s
python 8 viewers: 19.0 fps, P50 58.1, P95 63.9, P99 66.7 ms,                 RSS  83 MB, 5040 KiB/s
python 12       : 18.4 fps, P50 57.0, P95 61.7, P99 63.7 ms,                 RSS  84 MB, 7328 KiB/s
```

Rust holds 30 fps flat from 1 to 8 viewers (the Python panel is 19 fps and sags with more
viewers); the 12-viewer row is the cap working, not a slowdown. CPU per viewer goes
87 % → 22 % → 11 % as viewers share the single encode. RSS per viewer is the cost: ~9 MB of
per-stream buffers, capped by the viewer limit. Stack size was cut to 256 KiB per viewer
thread, which took the 8-viewer peak from 145 MB to 115 MB (`MALLOC_ARENA_MAX=2` was tried and
made no difference).

Slow clients (`/tmp/stall_probe.py`, write timeout 3 s, 640×1400 source):

```
 0– 9 s  viewers=5 conns=6 timeouts=0 disconnects=0, real viewer 30.0 fps
10.2 s   viewers=1 conns=2 timeouts=4 disconnects=0
```

Four tabs that connect and never read are dropped **by the write timeout**, exactly four
timeouts and zero disconnects, and the real viewer keeps 30 fps throughout. Ten reloads in a
row leave `viewers=1, conns=2` behind — one thread still finishing its last write.

Two measurement bugs, both fixed in `bench.py`: `source` accepted one client only (the second
panel got no frames and looked like it was refusing), and the stalled phase reported the
cumulative counter, so it borrowed drops from earlier phases; it now reports the delta.

## 5. Configuration and observability

`main()` resolves flags over environment over defaults, clamps every range, prints the result
at startup and exits 2 on an unknown flag:

| flag | env | default | range |
|---|---|---|---|
| `--max-viewers` | `IDROID_WEB_PANEL_MAX_VIEWERS` | 8 | 1..64 |
| `--write-timeout` | `IDROID_WEB_PANEL_WRITE_TIMEOUT` | 5 s | 1..600 |
| `--jpeg-quality` | `IDROID_WEB_PANEL_JPEG_QUALITY` | 82 | 1..100 |
| `--viewer-width` | `IDROID_WEB_PANEL_VIEWER_WIDTH` | 720 | 160..4096 |
| `--listen-port` | `IDROID_WEB_PORT` | 18080 | — |

`/api/metrics` keeps every field it had and adds `impl`, `conns`, `queued`, `encode_ms_last`,
`encode_ms_avg`, `encode_count`, `write_timeouts`, `write_timeout_s`, `viewer_disconnects`,
`viewer_width`, `jpeg_quality`. Three bugs came out of the metrics work:

- `CONNS` underflowed to `18446744073709551567` — `ConnGuard` only decremented on drop.
- 4 suspended tabs held all 8 slots for the full 20 s write timeout, so real viewers got 503;
  the default is now 5 s.
- `write_timeouts` counted every closed stream (a reload is `EPIPE`, not a timeout), which made
  the limit look like it was dropping healthy tabs. Now split into `write_timeouts` and
  `viewer_disconnects`.

Refusals and timeouts log at a limited rate (first 3, then every 100th); the error bodies carry
no paths, no environment and no version.

## 6. arm64 image in CI

`.github/workflows/docker.yml`, `ubuntu-24.04-arm`, base images pinned by digest
(`debian:trixie-slim@sha256:faa19aad…`, `rust:1-bookworm@sha256:2c873f08…`). On a non-push
event the workflow builds and loads `idroid:ci` and then checks:

- `ldd /usr/local/bin/web-panel` → `linux-vdso.so.1 / libgcc_s.so.1 / libc.so.6`, no
  turbojpeg (statically linked, on real arm64).
- `docker/web-panel.py` present and executable, `python3 -c "import PIL"` works (so
  `python3-pil` in `trixie-slim` is real, not assumed).
- Container smoke with host networking and a live source: `/api/status` answers with
  `width 1170 height 2532`, `/frame.jpg` is `image/jpeg 200` and decodes with Pillow inside the
  image, `/nope` is 404, `bench.py hammer --connections 9 --read 0` gives `200=8 503=1`, metrics
  agree (`refused_viewers 1`, `impl: rust`), and `SIGTERM` exits 0 with a shutdown line.
- `IDROID_WEB_PANEL_IMPL`: `bogus` refuses to start, `python` and `auto`-without-the-binary
  print the fallback line, and `python3 web-panel.py` runs directly and answers `/api/status`.

**Green:** run [52994338430](https://github.com/hmascs/iDroid-plus/actions/runs/52994338430)
on `09029fc8`, and again [52995118248](https://github.com/hmascs/iDroid-plus/actions/runs/52995118248)
on the tip `e8c27e06` — `ubuntu-24.04-arm`, every step passed both times. Evidence from the run:

```
ldd /usr/local/bin/web-panel → linux-vdso.so.1, libgcc_s.so.1, libc.so.6   (no turbojpeg)
libturbojpeg0-dev 1:2.1.5-2 arm64 static libturbojpeg.a linked at build time
{"connected": true, "power": true, "width": 1170, "height": 2532, "frames": 1}
frame.jpg image/jpeg 200 ; Pillow inside the image: decodes (1170, 2532) RGB
{"impl": "rust", ... "conns": 1, "queued": 0, "encode_ms_avg": 12.36, "max_viewers": 8,
 "write_timeout_s": 5, "viewer_width": 720, "jpeg_quality": 82}
hammer: 9 connections, read=0: 200=8 503=1 error=0     (refused_viewers 1)
[web-panel] shutting down after 4.35s: 131 frame(s) in, 129 encoded, 0 still attached
State.ExitCode 0 after SIGTERM ; python panel said: {"connected": false, ...} (served)
```

The image build and the container smoke passed on every attempt; only the entrypoint step
failed, four times, on its own assertions — it waited for `/api/status` under the entrypoint
(which ends by `exec`-ing `ikernel`, and `ikernel` exits in ~20 ms without a real rootfs), then
grepped for the fallback's "listening on" line, which a block-buffered Python print cannot
deliver before the container dies. It now checks what the entrypoint selected and proves the
panel serves by starting it directly. `PYTHONUNBUFFERED=1` was added to the runtime image so a
fallback's startup lines survive an early exit.

## 7. Site, GPU and the duplicate 2498 commit (re-checked this round)

- `scripts/build-site.py` with a token: `83 pages of 41, latest release 0.15.1`. Every page has
  exactly one `adsbygoogle.js`, no leftover `<!--#` or `{{` markers, `index.html` is
  `<html lang="en" data-lang="en">` and `zh/index.html` is `<html lang="zh-Hans" data-lang="zh">`.
  `site.yml` builds with `--out _site`, uploads it, and deploys only when the event is not a
  pull request.
- `gpu/host/display_out.hpp` carries the bounded wait (`kReleaseStallMs = 500`) from
  `gpu-display-robust`; `gpu/host/gpu-host.cpp` cross-compiles with the NDK
  (`aarch64-linux-android33-clang++ -std=c++17 -O2 -Wall -Wextra -Werror`, 840544 bytes). The
  2496 records were not brought back.
- The duplicate "2498" commit is not on the remote branch: its history holds main's `cbdda432`
  and no second delivery commit. `git diff origin/main..HEAD -- .ai-sync ENGINEERING.md` shows
  additions only, no modifications to anyone else's records.

## 8. Frontend files on this branch

`docker/web-panel/viewer.html` is new as a *file*, but not new as content: it is the 5002-byte
HTML blob that `docker/web-panel.py` embeds, moved out so the Rust panel can serve the same
document from disk. Byte comparison against the Python source string: identical, 5002 = 5002.
No markup, no style, no script, no copy changed. Nothing else under `site/**`, no `.java` and
no `.kt` in the diff against main.

## 9. Housekeeping that turned up in the diff

`cargo build` inside `docker/web-panel` left a `target-static/` directory, and 294 of its files
(54 MB, including a 2 MB binary and cargo fingerprints) had been committed. The crate
`.gitignore` only listed `target/`, so the second output directory walked past it. They are
untracked now (history is not rewritten — the objects stay there, nothing force-pushed) and
`target-static/` plus `.cargo/` are ignored. The diff against main went from 312 files to 18.

## 10. Commits in this round

`ba3cfd9c` contract script + error bodies + catch-up single-flight + flags + metrics + sweep +
pinned digests + CI smoke · `91c79677` view counter fix, 5 s write timeout, CI quoting ·
`b4ff403c` 256 KiB viewer stacks, sweep drain, in-image decode · `6b68802e` entrypoint check by
log · `2406293f` unbuffered fallback logs, serve the old panel · `f757e19b` timeouts vs
disconnects, per-phase deltas · `09029fc8` green arm64 CI · `ce8410d8` this record ·
`e8c27e06` drop the 54 MB of tracked build output.

## Unverified, or true only on this box

- Every performance number is x86-64, turbojpeg 3.2.3 from source, one box with the panel
  source on the same CPU. The arm64 image is built and smoke-tested in CI, **not** benchmarked;
  no number here should be read as an arm64 or phone figure.
- No real `ikernel` rootfs runs in CI, so the smoke proves the panel and the routes, not the
  panel-plus-kernel combination. A phone run is still the only end-to-end evidence.
- `viewer.html` has no reconnect path (frontend is out of scope). A viewer refused with 503, or
  one dropped after a write timeout, stays broken until reload. The backend mitigates it
  (8 slots, 5 s, limited-rate logs) but cannot fix it from this side.
- "Slow viewer loses old frames" is implemented as "a viewer that accepts nothing for the write
  timeout is disconnected", not as "skip frames and keep serving it". Frame skipping would need
  a client-side resync that the current viewer does not do.
