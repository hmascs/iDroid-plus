// SPDX-License-Identifier: GPL-3.0-or-later
//
// Where the bootstrap this package is installed in lives. The same binaries go into both
// packages, so no path under the bootstrap may be written down as a constant:
//   rootless (iphoneos-arm64)   /var/jb
//   RootHide (iphoneos-arm64e)  /private/var/containers/Bundle/Application/.jbroot-<16 hex>
//
// Plain C, usable from C, Objective-C and Objective-C++.
#pragma once

#include <dlfcn.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define IDROID_ROOTLESS_ROOT "/var/jb"

// Length of the part of `path` that ends with a RootHide root's directory, or 0 if it has none.
static inline size_t idroid_roothide_prefix(const char *path) {
  static const char kName[] = "/.jbroot-";
  const size_t kNameLen = sizeof(kName) - 1;
  const size_t kHexLen = 16;
  if (!path || path[0] != '/') return 0;
  for (const char *at = strstr(path, kName); at; at = strstr(at + 1, kName)) {
    const char *hex = at + kNameLen;
    if (strspn(hex, "0123456789abcdefABCDEF") != kHexLen) continue;
    if (hex[kHexLen] == '/' || hex[kHexLen] == '\0') return (size_t)(hex + kHexLen - path);
  }
  return 0;
}

// The root for a binary at `image`. `env` is iDroid's IDROID_JB_ROOT, for an image that
// was copied out of its root. Returns a string the caller owns.
static inline char *idroid_jbroot_for(const char *image, const char *env) {
  size_t n = idroid_roothide_prefix(image);
  if (n) return strndup(image, n);
  n = idroid_roothide_prefix(env);
  if (n && env[n] == '\0') return strndup(env, n);
  return strdup(IDROID_ROOTLESS_ROOT);
}

// `relative` ("/tmp/x.log") under this binary's root. The string is never freed: hooked
// processes may still log while they exit, so keep it in a static pointer.
static inline const char *idroid_jbpath(const char *relative) {
  Dl_info info;
  memset(&info, 0, sizeof(info));
  const char *image = dladdr((const void *)&idroid_jbroot_for, &info) ? info.dli_fname : NULL;
  char *root = idroid_jbroot_for(image, getenv("IDROID_JB_ROOT"));
  if (!root) return relative;
  const size_t cap = strlen(root) + strlen(relative) + 1;
  char *out = (char *)malloc(cap);
  if (out) snprintf(out, cap, "%s%s", root, relative);
  free(root);
  return out ? out : relative;
}
