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

---

# Round 3 — drop-frame viewers, a link that heals, and 8 viewers in 33 MB

x86-64, libjpeg-turbo 3.2.3 from source, 1170×2532 source at 30 fps, 2 cores; arm64 from
CI only. The branch was merged with `origin/main` (`44626256` had already merged the previous
round of this branch; `b0920e2f` brings in the 2499 docs) before this round was pushed.

## 1. One copy of the viewer page

`docker/web-panel/viewer.html` is gone. `docker/web-panel/build.rs` extracts the `HTML_PAGE`
string from `docker/web-panel.py` (the panel that still runs as the fallback) into
`$OUT_DIR/viewer.html`, and `src/main.rs` includes that. The fallback panel is the single copy;
the two cannot drift because there is nothing to drift. `served_page_matches_the_python_panel`
re-reads `docker/web-panel.py` and compares byte for byte (5002 bytes). The Dockerfile copies
`docker/web-panel.py` into the builder stage for `build.rs`.

## 2. Streaming: skip whole parts, cut only a half-written one

`stream_mjpeg` now writes on a non-blocking socket and checks room *before* starting a part:
`SO_SNDBUF` minus queued bytes (`TIOCOUTQ`, via libc; `libc` was already in `Cargo.lock` as a
turbojpeg-sys dependency, now a direct one).

- A viewer with less free space than one whole part is **skipped** to the newest frame
  (`frames_skipped`, one log line per 100). Nothing was written, so the wire stays aligned to
  part boundaries and the viewer can resume with a complete frame.
- A part that fits the process but not the free space, and cannot be checked that way (a part
  larger than the whole send buffer, `--send-buffer-kb`), goes through the partial-write path.
  If a part has already sent some bytes and then makes no progress for `--write-timeout`, the
  stream is cut (`write_timeouts`, logged rate-limited) — a truncated part cannot be resumed.
- The JPEG is written straight from the shared `Arc<Vec<u8>>` (header buffer, JPEG slice,
  `\r\n`): no per-viewer copy of the frame at all any more.
- A skipped viewer is never written to, so it would never notice its tab closed; a non-blocking
  `recv(MSG_PEEK)` every 200 ms (and every 1 s while idle in the frame wait) returns its slot.
  Without this, ten reconnects left 5 slots behind; with it, 1 (measured).

`--send-buffer-kb` (default 256) bounds the kernel send buffer per stream.

probe_stream.py (`--seconds 10`, final binary):

| case | result |
|---|---|
| stall: 4 tabs never read + 1 real | real 30.0 fps, 300 parts, 0 bad; skipped 1140, write timeouts 0, disconnects 0, viewers left 5 |
| recover: one tab stops reading 3 s, resumes | 225 parts, 0 bad, no broken stream; gap 3017 ms (its pause), then 30.0 fps; skipped 75, timeouts 0 |
| partial: `--send-buffer-kb 16 --jpeg-quality 95` (part 102 KB > buffer) | 2 tabs that read 1 KB and stop are cut (write timeouts 2); real viewer 297 parts, 0 bad |

Every part in all three cases is checked to start `FFD8`, end `FFD9`, have its exact
`Content-Length`, end in `\r\n`, and be followed by a boundary or nothing.

The bench `sweep --slow 4` row now shows the same: real viewer 30.1 fps, skipped 1148,
write timeouts 0, viewers left 0 after the tabs close.

## 3. Panel link self-healing

`panel_loop` sets a read timeout (`--source-timeout`, default 5 s, range 1..600) on the link;
a read timeout (half record, wedged kernel) is handled exactly like a closed link. Retries back
off 200 ms → 400 → … capped at 5 s, reset after a session that lasted ≥ 1 s, logged at a
limited rate (`source_reconnects` counts re-established links). This replaces the fixed 1 s
sleep that retried forever with no bound on a silent link.

probe_source.py (fake kernel link with a fault switch, `--source-timeout 2`, one real viewer
attached throughout):

| phase | reconnect | viewer after |
|---|---|---|
| link closed + not listening 3 s | 3.01 s after it returns | 30.0 fps |
| 16-byte FRAME header + 1000 bytes, then silence | 2.53 s (timeout 2 s + backoff 0.4 s) | 30.0 fps |
| link closed + not listening 10 s (longer than the write timeout) | 1.09 s after it returns | 30.0 fps |

Across all of it: 578 parts, 0 bad, `viewer_disconnects` 0, `write_timeouts` 0,
`source_reconnects` 3, `connected` true at the end. Viewers stay attached through the outage
and simply get no new frames.

## 4. Memory: where the ~9 MB per viewer came from, and what replaced it

`mem_probe` (RSS via /proc, 1170×2532 source, one viewer added every 1.5 s):

| viewers | before this round | after |
|---|---|---|
| 0 | 0.6 MB | 0.5 MB |
| 1 | 56.9 MB | 33.7 MB |
| 8 | 80.9 MB (and 115 MB in the sweep) | 33.8 MB (sweep: 32.8 / 32.9 / 55.7 at 1 / 4 / 8) |

Cause, found by measuring rather than guessing: `ensure_fresh_jpeg` ran its catch-up encode on
the **viewer's** thread. That path allocates a 3.4 MiB RGB scratch buffer and a JPEG vec; after
the first large free glibc raises its mmap threshold, so those freed blocks stay in that
thread's own arena for as long as the thread lives — ~9 MiB per viewer that had done a catch-up.
(`MALLOC_ARENA_MAX=2` was tried last round and did nothing; `mallopt(M_MMAP_THRESHOLD)` made RSS
spikier, not lower — both dropped.)

Fix: the catch-up encode is now done by the **encoder thread** (it already owns the resize
scratch and the thread-local turbojpeg compressor). `ensure_fresh_jpeg` sets
`catchup_wanted` and waits for `jpeg_seq >= seq` (2 s cap); the encoder loop polls with a 50 ms
timeout between frames and serves the request. Also `--frame-pool` (default 2, was a fixed 4):
the raw-frame pool is now explicit, 3 buffers are live at once (receive / queue / archive) —
that is the remaining ~33 MB: 3 × 11.8 MB of raw frame buffers.

Budget: `--mem-budget-mb` (default 256) and `--per-viewer-mb` (default 2, an over-estimate of
what a stream costs) refuse a new viewer with the same 503 body as the slot limit.
Checked: `--mem-budget-mb 16 --per-viewer-mb 8` + `bench.py hammer --connections 3` →
`200=2 503=1`, `refused_viewers 1`.

## 5. New flags and metrics (all additive; old fields unchanged)

| flag | env | default | range |
|---|---|---|---|
| `--mem-budget-mb` | `IDROID_WEB_PANEL_MEM_BUDGET_MB` | 256 | 16..65536 |
| `--per-viewer-mb` | `IDROID_WEB_PANEL_PER_VIEWER_MB` | 2 | 1..64 |
| `--source-timeout` | `IDROID_WEB_PANEL_SOURCE_TIMEOUT` | 5 s | 1..600 |
| `--stall-evict` | `IDROID_WEB_PANEL_STALL_EVICT` | 0 (never) | 0..3600 |
| `--send-buffer-kb` | `IDROID_WEB_PANEL_SEND_BUFFER_KB` | 256 | 16..8192 |
| `--frame-pool` | `IDROID_WEB_PANEL_FRAME_POOL` | 2 | 0..16 |

`/api/metrics` adds `frames_skipped`, `source_reconnects`, `mem_budget_mb`,
`viewer_charge_mb`, `source_timeout_s`, `stall_evict_s`, `send_buffer_kb`, `frame_pool`.
`contract.py`: still 24/26 (same two documented differences).

**Trade-off to know:** with drop-frame, a suspended tab is skipped rather than disconnected, so
it keeps its slot (up to `max_viewers`) until it closes or `--stall-evict SECONDS` is set. That
is what "only cut on a half-written part" implies; set `--stall-evict 30` where tabs leak
(8 suspended tabs = 8 slots, new viewers get 503). Default 0 follows the requested rule.

## 6. CI

`docker.yml` gains `ci_soak.py` in the container after the smoke: `--network host`, runs
bench.py sweep inside the image for 1/4/8 viewers × 10 s, two stalled tabs + one real viewer,
ten reconnects; asserts fps ≥ 20, refused 0, RSS < 150 MB, one encode per frame, stalled tabs
cost no write timeouts and leave no slots, reconnects leak ≤ 2. Locally (x86):

```
python3 docker/web-panel/ci_soak.py --seconds 8
1 viewer 29.9 fps RSS 32.8 MB | 4 viewers 30.1 fps RSS 32.9 MB | 8 viewers 30.1 fps RSS 32.9 MB
2 stalled + 1 real: 30.1 fps, skipped 456, write timeouts 0, viewers left 0
10 reconnects: viewers left 1, conns left 2 ; ci_soak: ok
```

**Green on arm64:** run
[53001150206](https://github.com/hmascs/iDroid-plus/actions/runs/53001150206) on `33ef62ca`
(`ubuntu-24.04-arm`, image build, static-turbojpeg check, endpoints, 503, SIGTERM, entrypoint
and the new soak all passed). The arm64 container soak, from that run's log:

```
sweep: rust 1 viewer(s): 30.1 fps, P50 33.3, P95 34.1 ms, RSS 34.8 MB, refused 0, encode 9.04 ms avg
sweep: rust 4 viewer(s): 30.1 fps, P50 33.3, P95 34.1 ms, RSS 34.9 MB, refused 0, encode 9.06 ms avg
sweep: rust 8 viewer(s): 30.0 fps, P50 33.3, P95 34.0 ms, RSS 35.0 MB, refused 0, encode 9.07 ms avg
sweep: rust 2 stalled + 1 real: real viewer 30.0 fps, refused 0, skipped 574, write timeouts 0, viewers left 0
sweep: rust 10 reconnects: 10 served, viewers left 1, conns left 2
ci_soak: ok
```

The same run's earlier steps: `ldd /usr/local/bin/web-panel` → vdso / libgcc_s / libc only
(no turbojpeg), `frame.jpg image/jpeg 200` decoded by the image's Pillow, `hammer: 9
connections, read=0: 200=8 503=1`, `IDROID_WEB_PANEL_IMPL` switch checks, SIGTERM exit 0.
arm64 encodes the same 720-wide frame in ~9 ms against ~15 ms on the x86 box here (turbojpeg
NEON plus the runner's CPU). The merge commit `b0920e2f` is the same tree plus main's 2499
docs.

## 7. Site, GPU, and the old webpanel-perf-rust branch

- **site.yml runs:** the real runs are on main:
  [52994845112](https://github.com/hmascs/iDroid-plus/actions/runs/52994845112) (push, build
  success, deploy success), also 52939379057, 50596407637, 50110445266 (success) and
  50030786829 (failure, before the site build checks). `event=pull_request` runs of Site:
  **0** — main's workflow (still the old "upload `site/` directly" version) has no PR trigger
  at all, so "a PR only builds" has no run to point at until the branch's site.yml is merged.
  The branch version (`build-site.py --out _site`, `pull_request` trigger, deploy job with
  `if: github.event_name != 'pull_request'` and `needs: build`) was checked by YAML parse and
  locally: 83 pages, 1 AdSense script per page, no leftover markers, `lang` per mode.
- **webpanel-perf-rust:** main already contains its work as `67397a03` and `1ce11765` (the
  encoder decoupling); this branch is built on top of that, so nothing from it should be
  merged again. `origin/ai-sync/webpanel-perf-rust` (`0e03e3f1`) is not an ancestor of this
  branch and is not needed; its record `.ai-sync/webpanel-perf-rust.md` is left untouched.
- **gpu-display-robust:** unchanged from last round — only `gpu/host/display_out.hpp`
  (`kReleaseStallMs = 500`, +23/−1), no 2496 records; NDK cross-compile of `gpu-host.cpp`
  passed. The ANR real-device steps live in `.ai-sync/gpu-display-robust.md` and remain to be
  run on hardware (no Android device or rootfs here).

## 8. Commits this round

`33ef62ca` web-panel drop-frame/self-heal/flat-memory/page-from-python (+ probes, ci_soak,
bench changes, Dockerfile) · `b0920e2f` merge origin/main (2499 docs).

## Unverified / risks

- arm64 soak: the new CI step has not run before this record; the x86 result above is local.
- No real kernel: the fake link in probe_source is the only source that drops and half-writes;
  a real `ikernel` restart is untested here.
- A partial-part timeout still ends the stream and `viewer.html` has no reconnect (frontend out
  of scope) — that viewer needs a reload. With the drop-frame default, a half-written stall
  needs the viewer to have taken 1..N-1 bytes of a part and then stop for the full write timeout.
- With `--send-buffer-kb 16` (the partial test) the healthy viewer works but every part is
  written in many small writes; that setting is for the test, not a recommendation.
