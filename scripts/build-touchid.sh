#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later

# Builds guest/touchid/libBKDM1.dylib: the Mesa Touch ID plugin that Apple's signed
# /usr/libexec/biometrickitd loads with "-module 1". It is the K90 plugin (MIT, see
# guest/touchid/LICENSE.hackios-redmi-k90-annibale) driving iDroid's virtual
# /dev/annibale-fp (kernel/biometric.h) instead of the QFS4008 driver; see docs/touch-id.md.
# guest/touchid/stubs holds K90's BiometricSupport/BiometricKit .tbd stubs so the private
# classes link without -undefined dynamic_lookup (rejected for shared-cache eligible dylibs).
# Output: build/guest-touchid/libBKDM1.dylib
set -e
cd "$(dirname "$0")/.."
SDK="${IOS_SDK:-$(xcrun --sdk iphoneos --show-sdk-path)}"
O=build/guest-touchid
mkdir -p "$O"

xcrun -sdk iphoneos clang -arch arm64e -isysroot "$SDK" \
  -miphoneos-version-min="${IOS_DEPLOYMENT_TARGET:-27.0}" \
  -Os -fobjc-arc -fblocks -dynamiclib -Wall -Wextra \
  -Iguest/touchid -Fguest/touchid/stubs -install_name /usr/lib/libBKDM1.dylib \
  -framework Foundation -framework IOKit -framework BiometricSupport -framework BiometricKit -lobjc \
  guest/touchid/bkdm1_mesa.m -o "$O/libBKDM1.dylib"
codesign -f -s - "$O/libBKDM1.dylib" 2>/dev/null || true

# Both entry points biometrickitd dlsym()s must be exported (T, not t/U).
for sym in _BKDMInitialize _BKDMTerminate; do
  if ! xcrun -sdk iphoneos nm -gU "$O/libBKDM1.dylib" | grep -q " ${sym}$"; then
    echo "build-touchid.sh: missing exported symbol ${sym}" >&2
    exit 1
  fi
done
ls -l "$O/libBKDM1.dylib"
