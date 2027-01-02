# SPDX-License-Identifier: GPL-3.0-or-later
# Runs unmodified iOS (arm64e) natively on an arm64 Linux Docker host via ikernel
# (including Apple Silicon Macs via OrbStack, Docker Desktop, or Colima).
# Contains no Apple firmware: on first start, entrypoint.sh downloads the required
# IPSW members into /data (or uses a local *.ipsw placed in /data/firmware).
#
# Build locally:
#   docker build -t idroid .
#   # or: docker compose up --build
#
# Run (requires arm64 Linux >= 5.13 or Apple Silicon Docker VM, >= 8 GB RAM allocated to Docker, ~40 GB disk):
#   docker run --rm -it --platform linux/arm64 --security-opt seccomp=unconfined \
#     -p 127.0.0.1:8080:8080 -v idroid-data:/data ghcr.io/tiann/idroid:latest
# Then open http://127.0.0.1:8080 (set -p 127.0.0.1:27042:27042 for tools/panel.py).
#
# Optional macOS/Xcode-built guest components (mounted read-only under /opt/idroid/guest/):
#   -v ./build/guest-dns/idroid-dns:/opt/idroid/guest/idroid-dns:ro               (Network.framework DNS)
#   -v ./build/guest-audio/iDroidAudio.driver:/opt/idroid/guest/iDroidAudio.driver:ro  (PCM audio on :27043)
#   -v ./build/guest-installer/idroid-installd:/opt/idroid/guest/idroid-installd:ro    (.ipa installer)

FROM gcc:14 AS ikernel-builder
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends cmake ninja-build && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY CMakeLists.txt ./
COPY kernel ./kernel
# kernel/codesign_der.h encodes entitlements with the installer's encoder.
COPY guest/installer/adhoc_sign.h ./guest/installer/
RUN cmake -S . -B /build -G Ninja -DCMAKE_BUILD_TYPE=RelWithDebInfo \
 && cmake --build /build \
 && strip /build/ikernel

FROM golang:1.26 AS fwprep-builder
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends patch zlib1g-dev && rm -rf /var/lib/apt/lists/*
WORKDIR /src/tools/fwprep
COPY tools/fwprep/go.mod tools/fwprep/go.sum ./
RUN go mod download
COPY tools/fwprep ./
RUN CGO_ENABLED=1 ./with-apfs.sh build -trimpath -ldflags="-s -w" -o /build/fwprep . \
 && MODS="$(go env GOMODCACHE)" \
 && { \
      echo "== Go $(go env GOVERSION)"; cat "$(go env GOROOT)/LICENSE"; echo; \
      if [ -f aea/LICENSE ]; then echo "== tools/fwprep/aea"; cat aea/LICENSE; echo; fi; \
      go version -m /build/fwprep | awk '$1 == "dep" { print $2, $3 }' | while read -r mod ver; do \
        dir="$MODS/$(echo "$mod" | sed 's/[A-Z]/!&/g' | tr 'A-Z' 'a-z')@$ver"; \
        lic="$(ls "$dir"/LICENSE* "$dir"/LICENCE* "$dir"/COPYING* "$dir"/UNLICENSE* 2>/dev/null | head -n 1)"; \
        echo "== $mod $ver"; \
        if [ -n "$lic" ]; then cat "$lic"; else echo "(no license file: https://pkg.go.dev/$mod@$ver)"; fi; \
        echo; \
      done; \
    } > /build/NOTICES.txt

FROM rust:1-bookworm@sha256:2c873f08f668851095c2df73442a1a3097ba696d5a3ad46b05b52b69cf6b2e19 AS webpanel-builder
# The web viewer decodes, downscales and JPEG-encodes every panel frame;
# libjpeg-turbo is linked statically so the runtime image needs no shared
# library of its own for it.
#
# turbojpeg-sys does not read pkg-config: it wants the library and header in
# fixed places. The paths Debian installs them to differ per architecture
# (/usr/lib/x86_64-linux-gnu on amd64, /usr/lib/aarch64-linux-gnu on arm64), so
# they are linked into one architecture-neutral prefix here — the arm64 build in
# .github/workflows/docker.yml runs this same stage.
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends libturbojpeg0-dev \
 && rm -rf /var/lib/apt/lists/* \
 && multiarch="$(gcc -dumpmachine)" \
 && if [ ! -f "/usr/lib/$multiarch/libturbojpeg.a" ]; then \
      echo "libturbojpeg0-dev has no static libturbojpeg.a for $multiarch"; exit 1; \
    fi \
 && mkdir -p /opt/turbojpeg/lib /opt/turbojpeg/include \
 && ln -sfn "/usr/lib/$multiarch/libturbojpeg.a" /opt/turbojpeg/lib/libturbojpeg.a \
 && ln -sfn /usr/include/turbojpeg.h /opt/turbojpeg/include/turbojpeg.h
WORKDIR /src/docker/web-panel
COPY docker/web-panel ./
# build.rs extracts the viewer page from the Python panel (one copy in the tree),
# so the builder stage needs it next to the crate.
COPY docker/web-panel.py /src/docker/web-panel.py
ENV TURBOJPEG_SOURCE=explicit \
    TURBOJPEG_LIB_DIR=/opt/turbojpeg/lib \
    TURBOJPEG_INCLUDE_DIR=/opt/turbojpeg/include \
    TURBOJPEG_STATIC=1
RUN cargo test --release --locked && cargo build --release --locked && strip target/release/web-panel

# trixie, as the image moved to on main: the Rust panel stage rides along.
# Pinned by digest: a moving `trixie-slim` once changed the runtime under a build that
# had already passed. Bump the digest in the same commit that re-runs the smoke job.
FROM debian:trixie-slim@sha256:faa19aad47c2bab02ff384beff2e98af8a452d6a089015a639b502e123d48979
# python3-pil is what the previous (Python) panel needs: it ships alongside the Rust one
# as the fallback IDROID_WEB_PANEL_IMPL=python selects, so the switch back never depends
# on a rebuild.
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends \
      ca-certificates \
      zlib1g \
      python3 \
      python3-pil \
      tini \
    && rm -rf /var/lib/apt/lists/*

COPY --from=ikernel-builder /build/ikernel /usr/local/bin/ikernel
COPY --from=fwprep-builder /build/fwprep /usr/local/bin/fwprep
COPY --from=webpanel-builder /src/docker/web-panel/target/release/web-panel /usr/local/bin/web-panel
COPY --from=fwprep-builder /build/NOTICES.txt /usr/share/doc/idroid/NOTICES.txt
COPY LICENSE /usr/share/doc/idroid/LICENSE
# The Unicode data in ikernel.
COPY kernel/gen/UNICODE-LICENSE.txt /usr/share/doc/idroid/UNICODE-LICENSE.txt
COPY tools/panel.py /opt/idroid/tools/panel.py
COPY docker/ /opt/idroid/docker/
RUN chmod +x /opt/idroid/docker/entrypoint.sh /opt/idroid/docker/fetch-firmware.py /opt/idroid/docker/web-panel.py /opt/idroid/tools/panel.py

# The Python fallback prints its startup lines; without this they stay in a pipe
# buffer and are lost when the container stops early.
ENV PYTHONUNBUFFERED=1 \
    IDROID_DATA=/data \
    IDROID_DEVICE=iPhone14,7 \
    IDROID_PANEL_BIND=0.0.0.0 \
    IDROID_PANEL_PORT=27042 \
    IDROID_WEB_PORT=8080 \
    IDROID_REFRESH=60

VOLUME ["/data"]
EXPOSE 8080 27042 27043

ENTRYPOINT ["/usr/bin/tini", "-g", "--", "/opt/idroid/docker/entrypoint.sh"]
