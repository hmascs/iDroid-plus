// SPDX-License-Identifier: GPL-3.0-or-later

// AppleKeyStore reference-key (selector 43 / 0x2b) stand-in backed by the software SEP
// device root: ciphertexts are authenticated envelopes bound to the protection class and the
// ref-key's key id (legacy plaintext-tagged envelopes remain readable). Handles DER-encoded
// ref-key operations (create, encrypt, decrypt, wrap, unwrap, create-and-encrypt,
// create-and-wrap, delete) while refusing passcode/biometry/user-presence ACL constraints and
// passcode-only protection classes when no passcode is set.
//
// Interface provenance: selector 43 ("o"/"bc"/"kt"/"kv"/"id"/"rk"/"ed"/"d" DER layout and
// 32 KiB OOL replies) follows observed iOS 27.2.1 (24B156) libaks / securityd IOKit calls;
// AKS error codes, key classes, ACL operation keys, and 0x01 boolean encoding follow Apple's
// open-source Security (SecKeybagSupport.c, SecDbKeychainItemV7.m, SecAccessControl.m,
// der_boolean.c).
//
// Separated from kernel/iokit.cpp so the DER codec and policy rules can be unit-tested
// standalone (tests/host/akstest.cpp).
#pragma once
#include <fcntl.h>
#include <limits.h>
#include <sys/file.h>
#include <sys/random.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

#include "aks_crypto.h"
#include "aks_ec.h"
#include "sep.h"

namespace idroid::aks {

// AppleKeyStore / IOKit return codes (verified against securityd's error mapping).
constexpr int32_t kReturnSuccess = 0;
constexpr int32_t kReturnError = static_cast<int32_t>(0xe00002bc);
constexpr int32_t kReturnBadArgument = static_cast<int32_t>(0xe00002c2);
constexpr int32_t kReturnUnsupported = static_cast<int32_t>(0xe00002c7);
constexpr int32_t kReturnNotFound = static_cast<int32_t>(0xe00002f0);
constexpr int32_t kReturnPolicyError = static_cast<int32_t>(0xe007c008);
constexpr int32_t kReturnPolicyInvalid = static_cast<int32_t>(0xe007c009);
constexpr int32_t kReturnDecodeError = static_cast<int32_t>(0xe007c013);
constexpr int32_t kReturnCredentialNotFound = static_cast<int32_t>(0xe007c01a);
// 23G90/24B156 contract: wrong passcode is kIOReturnNotReadable, which MobileKeyBag
// converts to its passcode-failed result; unresolved ACM handles fail closed.
constexpr int32_t kReturnWrongPasscode = static_cast<int32_t>(0xe00002ce);
constexpr int32_t kReturnNotPermitted = static_cast<int32_t>(0xe00002e2);

// libaks kAKSVerifyPassword (selector 42) packed input:
//   [u32 count][u32 slot0Len][slot0 bytes padded to 4B]
//   [optional u32 slot1Len][slot1 bytes (16B ACM reference)]
struct VerifySecretRequest {
  std::vector<uint8_t> secret;
  bool has_acm_handle = false;
  uint8_t acm_handle[16] = {};
};

inline int32_t parse_verify_request(const uint8_t* in, size_t len, VerifySecretRequest& out) {
  out = VerifySecretRequest{};
  if (!in || len < 8) return kReturnBadArgument;
  auto word = [&](size_t at) {
    uint32_t v = 0;
    memcpy(&v, in + at, 4);
    return v;
  };
  const uint32_t count = word(0);
  if (count < 1 || count > 8) return kReturnBadArgument;
  const uint32_t slot0_len = word(4);
  constexpr uint32_t kMaxSecret = 128;
  if (slot0_len > kMaxSecret) return kReturnBadArgument;
  const size_t padded0 = (static_cast<size_t>(slot0_len) + 3u) & ~size_t{3};
  if (8 + padded0 > len) return kReturnBadArgument;
  out.secret.assign(in + 8, in + 8 + slot0_len);
  if (count >= 2) {
    const size_t at = 8 + padded0;
    if (at + 4 > len) return kReturnBadArgument;
    const uint32_t slot1_len = word(at);
    if (slot1_len > 128 || at + 4 + slot1_len > len) return kReturnBadArgument;
    if (slot1_len == 16) {
      out.has_acm_handle = true;
      memcpy(out.acm_handle, in + at + 4, 16);
    }
  }
  return kReturnSuccess;
}

// Protection class WhenPasscodeSetThisDeviceOnly (key_class_akpu): unavailable without a passcode.
constexpr uint32_t kKeyClassAkpu = 12;

// Software ref-key types: symmetric (key_type_sym = 0) plus NIST P-256 EC keys
// (key_type_ec = 4 and its compact variant 5).  Physical SEP attestation (6) and KEM
// (Kyber/ML-KEM) key types remain unsupported.
constexpr int64_t kKeyTypeSym = 0;
constexpr int64_t kKeyTypeEcP256 = 4;
constexpr int64_t kKeyTypeEcP256Compact = 5;
inline bool is_ec_key_type(int64_t kt) {
  return kt == kKeyTypeEcP256 || kt == kKeyTypeEcP256Compact;
}

// Internal envelope markers for software ref-keys. With a loaded aks.key, ciphertexts use the
// reference/upstream IDR2 ChaCha20-Poly1305 envelope so existing and reference-created Data
// volumes stay interoperable; the SEP envelope (sep::seal) and legacy plaintext IDRC remain
// readable as fallbacks.
constexpr uint32_t kRefKeyMagic = 0x4b524449u;     // 'IDRK'
constexpr uint32_t kWrappedKeyMagicLegacy = 0x574b4449u;  // 'IDKW': legacy plaintext wrap
constexpr uint32_t kLegacyCipherMagic = 0x43524449u;  // 'IDRC'：旧纯标记密文（只读兼容）
constexpr uint32_t kRefCipherMagicLegacy = kLegacyCipherMagic;
constexpr uint32_t kRefCipherMagic = 0x32524449u;  // 'IDR2': 旧版 aks.key ChaCha20 密文
constexpr size_t kMasterKeySize = 32;
constexpr size_t kRefKeyIdSize = 16;
constexpr size_t kRefKeyIdFieldSize = 4 + kRefKeyIdSize;
constexpr size_t kLegacyCipherHeaderSize = 4 + 4 + kRefKeyIdSize;
constexpr size_t kRefNonceSize = 12;
constexpr size_t kRefTagSize = 16;
constexpr size_t kCipherHeaderSize = 4 + 4 + kRefKeyIdSize + kRefNonceSize;
constexpr size_t kCipherOverhead = kCipherHeaderSize + kRefTagSize;

using RandomFn = bool (*)(uint8_t* dst, size_t len);

inline bool default_random(uint8_t* dst, size_t len) {
  size_t done = 0;
  while (done < len) {
    const ssize_t n = getrandom(dst + done, len - done, 0);
    if (n < 0) {
      if (errno == EINTR) continue;
      return false;
    }
    if (n == 0) return false;
    done += static_cast<size_t>(n);
  }
  return true;
}

inline bool is_nonzero_key(const uint8_t key[kMasterKeySize]) {
  uint8_t acc = 0;
  for (size_t i = 0; i < kMasterKeySize; ++i) acc |= key[i];
  return acc != 0;
}

// Process-wide persistent per-installation AKS master key, loaded once before the first fork
// from <root_parent>/aks.key (mode 0600, outside the guest rootfs). Kept compatible with the
// reference/upstream AppleKeyStore envelope formats so a Data volume created there (or by an
// older iDroid+ build) keeps its wrapped class keys and ref-key ciphertexts readable.
inline uint8_t g_master_key[kMasterKeySize]{};
inline bool g_master_key_ready = false;

namespace key_store {

enum class LoadResult { kOk, kNotFound, kMalformed, kIoError };

inline std::string parent_dir_of(const char* path) {
  if (!path || !*path) return {};
  char resolved[PATH_MAX];
  std::string d = (realpath(path, resolved) != nullptr) ? std::string(resolved) : std::string(path);
  while (d.size() > 1 && d.back() == '/') d.pop_back();
  const size_t slash = d.find_last_of('/');
  if (slash == std::string::npos) return ".";
  if (slash == 0) return "/";
  d.resize(slash);
  return d;
}

inline LoadResult read_key_file(const std::string& path, uint8_t out[kMasterKeySize]) {
  int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
  if (fd < 0) return errno == ENOENT ? LoadResult::kNotFound : LoadResult::kIoError;
  uint8_t buf[kMasterKeySize + 1];
  size_t total = 0;
  for (;;) {
    const ssize_t n = read(fd, buf + total, sizeof buf - total);
    if (n > 0) {
      total += static_cast<size_t>(n);
      if (total > kMasterKeySize) {
        close(fd);
        crypto::secure_zero(buf, sizeof buf);
        return LoadResult::kMalformed;
      }
      continue;
    }
    if (n == 0) break;
    if (errno == EINTR) continue;
    int err = errno;
    close(fd);
    crypto::secure_zero(buf, sizeof buf);
    errno = err;
    return LoadResult::kIoError;
  }
  close(fd);
  if (total != kMasterKeySize || !is_nonzero_key(buf)) {
    crypto::secure_zero(buf, sizeof buf);
    return LoadResult::kMalformed;
  }
  memcpy(out, buf, kMasterKeySize);
  crypto::secure_zero(buf, sizeof buf);
  return LoadResult::kOk;
}

using DirSyncFn = bool (*)(const std::string& dir);

inline bool fsync_dir(const std::string& dir) {
  int dfd = open(dir.c_str(), O_RDONLY | O_DIRECTORY | O_CLOEXEC);
  if (dfd < 0) return false;
  int rc = fsync(dfd);
  int err = rc == 0 ? 0 : errno;
  if (close(dfd) != 0 && rc == 0) {
    rc = -1;
    err = errno;
  }
  if (rc != 0) errno = err;
  return rc == 0;
}

inline bool write_key_atomic(const std::string& dst, const uint8_t key[kMasterKeySize],
                             DirSyncFn sync_dir = fsync_dir) {
  std::string tmpl = dst + ".tmp.XXXXXX";
  std::vector<char> tmp(tmpl.begin(), tmpl.end());
  tmp.push_back('\0');
  int fd = mkstemp(tmp.data());
  if (fd < 0) return false;
  (void)fchmod(fd, 0600);
  size_t off = 0;
  while (off < kMasterKeySize) {
    const ssize_t w = write(fd, key + off, kMasterKeySize - off);
    if (w < 0) {
      if (errno == EINTR) continue;
      int err = errno;
      close(fd);
      unlink(tmp.data());
      errno = err;
      return false;
    }
    off += static_cast<size_t>(w);
  }
  const bool synced = (fsync(fd) == 0);
  const int sync_err = synced ? 0 : errno;
  const bool closed = (close(fd) == 0);
  const int close_err = closed ? 0 : errno;
  if (!synced || !closed) {
    unlink(tmp.data());
    errno = !synced ? sync_err : close_err;
    return false;
  }
  if (rename(tmp.data(), dst.c_str()) != 0) {
    int err = errno;
    unlink(tmp.data());
    errno = err;
    return false;
  }
  const std::string dir = parent_dir_of(dst.c_str());
  if (dir.empty() || !sync_dir(dir)) return false;
  return true;
}

inline int acquire_lock(const std::string& lock_path) {
  int fd = open(lock_path.c_str(), O_CREAT | O_RDWR | O_CLOEXEC, 0600);
  if (fd < 0) return -1;
  (void)fchmod(fd, 0600);
  while (flock(fd, LOCK_EX) != 0) {
    if (errno == EINTR) continue;
    int err = errno;
    close(fd);
    errno = err;
    return -1;
  }
  return fd;
}

inline void release_lock(int fd) {
  if (fd < 0) return;
  (void)flock(fd, LOCK_UN);
  close(fd);
}

inline bool ensure_key_in_dir(const std::string& dir, uint8_t out[kMasterKeySize], RandomFn rng,
                              bool* created, DirSyncFn sync_dir = fsync_dir) {
  if (created) *created = false;
  if (dir.empty() || dir == "/") return false;
  const std::string key_path = dir + "/aks.key";
  const std::string lock_path = dir + "/.aks.key.lock";

  LoadResult st = read_key_file(key_path, out);
  if (st == LoadResult::kOk) {
    if (!sync_dir(dir)) {
      const int err = errno;
      crypto::secure_zero(out, kMasterKeySize);
      errno = err;
      return false;
    }
    return true;
  }
  if (st != LoadResult::kNotFound) {
    if (st == LoadResult::kMalformed) errno = EINVAL;
    return false;
  }
  int lock_fd = acquire_lock(lock_path);
  if (lock_fd < 0) return false;
  st = read_key_file(key_path, out);
  if (st == LoadResult::kOk) {
    if (!sync_dir(dir)) {
      const int err = errno;
      release_lock(lock_fd);
      crypto::secure_zero(out, kMasterKeySize);
      errno = err;
      return false;
    }
    release_lock(lock_fd);
    return true;
  }
  if (st != LoadResult::kNotFound) {
    const int err = (st == LoadResult::kMalformed) ? EINVAL : errno;
    release_lock(lock_fd);
    errno = err;
    return false;
  }
  uint8_t fresh[kMasterKeySize];
  for (int tries = 0; tries < 4; ++tries) {
    if (!rng(fresh, sizeof fresh)) {
      const int err = errno;
      release_lock(lock_fd);
      crypto::secure_zero(fresh, sizeof fresh);
      errno = err;
      return false;
    }
    if (is_nonzero_key(fresh)) break;
  }
  if (!is_nonzero_key(fresh) || !write_key_atomic(key_path, fresh, sync_dir)) {
    const int err = errno;
    release_lock(lock_fd);
    crypto::secure_zero(fresh, sizeof fresh);
    errno = err;
    return false;
  }
  release_lock(lock_fd);
  memcpy(out, fresh, sizeof fresh);
  crypto::secure_zero(fresh, sizeof fresh);
  if (created) *created = true;
  return true;
}

}  // namespace key_store

inline bool master_key_ready() { return g_master_key_ready; }

inline void set_master_key_for_test(const uint8_t key[kMasterKeySize]) {
  memcpy(g_master_key, key, kMasterKeySize);
  g_master_key_ready = is_nonzero_key(g_master_key);
}

inline void reset_master_key_for_test() {
  crypto::secure_zero(g_master_key, sizeof g_master_key);
  g_master_key_ready = false;
}

inline bool init_master_key(const char* root, const char* scratch = nullptr,
                            RandomFn rng = default_random, bool* created = nullptr,
                            key_store::DirSyncFn sync_dir = key_store::fsync_dir) {
  if (created) *created = false;
  reset_master_key_for_test();
  const std::string home = key_store::parent_dir_of(root);
  if (scratch && *scratch) {
    if (!home.empty() && home != "/") {
      uint8_t existing[kMasterKeySize];
      const auto st = key_store::read_key_file(home + "/aks.key", existing);
      if (st == key_store::LoadResult::kOk) {
        if (!sync_dir(home)) {
          const int err = errno;
          crypto::secure_zero(existing, sizeof existing);
          errno = err;
          return false;
        }
        memcpy(g_master_key, existing, kMasterKeySize);
        crypto::secure_zero(existing, sizeof existing);
        g_master_key_ready = true;
        return true;
      }
      if (st != key_store::LoadResult::kNotFound) {
        if (st == key_store::LoadResult::kMalformed) errno = EINVAL;
        return false;
      }
    }
    uint8_t scratch_key[kMasterKeySize];
    if (key_store::ensure_key_in_dir(scratch, scratch_key, rng, created, sync_dir)) {
      memcpy(g_master_key, scratch_key, kMasterKeySize);
      crypto::secure_zero(scratch_key, sizeof scratch_key);
      g_master_key_ready = true;
      return true;
    }
    return false;
  }
  uint8_t key[kMasterKeySize];
  if (!key_store::ensure_key_in_dir(home, key, rng, created, sync_dir)) return false;
  memcpy(g_master_key, key, kMasterKeySize);
  crypto::secure_zero(key, sizeof key);
  g_master_key_ready = true;
  return true;
}

inline const uint8_t* active_master_key(const uint8_t* explicit_key) {
  if (explicit_key) return is_nonzero_key(explicit_key) ? explicit_key : nullptr;
  return g_master_key_ready ? g_master_key : nullptr;
}

// ---- minimal canonical ASN.1 DER reader & writer -------------------------------------------

struct DerView {
  const uint8_t* data = nullptr;
  size_t len = 0;
};

constexpr uint8_t kTagBool = 0x01;
constexpr uint8_t kTagInt = 0x02;
constexpr uint8_t kTagOctet = 0x04;
constexpr uint8_t kTagUtf8 = 0x0c;
constexpr uint8_t kTagSeq = 0x30;
constexpr uint8_t kTagSet = 0x31;

inline bool read_tlv(DerView in, uint8_t& tag, DerView& val, size_t& elem_len) {
  if (!in.data || in.len < 2) return false;
  tag = in.data[0];
  size_t off = 2;
  size_t body = in.data[1];
  if (body & 0x80) {
    const size_t n = body & 0x7f;
    if (n == 0 || n > 4 || in.len < 2 + n) return false;
    if (in.data[2] == 0) return false;  // reject non-minimal length
    body = 0;
    for (size_t i = 0; i < n; ++i) body = (body << 8) | in.data[2 + i];
    if (body < 0x80) return false;  // must use short form
    off = 2 + n;
  }
  if (body > in.len - off) return false;
  val = {in.data + off, body};
  elem_len = off + body;
  return true;
}

inline bool read_exact_tlv(DerView in, uint8_t expected_tag, DerView& val) {
  uint8_t tag = 0;
  size_t elem_len = 0;
  return read_tlv(in, tag, val, elem_len) && tag == expected_tag && elem_len == in.len;
}

inline bool read_bool(DerView in, bool& out) {
  DerView val;
  if (!read_exact_tlv(in, kTagBool, val) || val.len != 1) return false;
  if (val.data[0] == 0x00) { out = false; return true; }
  // Security's der_encode_boolean writes 0x01 for true; canonical DER writes 0xff.
  if (val.data[0] == 0xff || val.data[0] == 0x01) { out = true; return true; }
  return false;
}

inline bool read_int(DerView in, int64_t& out) {
  DerView val;
  if (!read_exact_tlv(in, kTagInt, val) || val.len == 0 || val.len > 8) return false;
  if (val.len > 1) {
    const bool redundant_zero = val.data[0] == 0x00 && (val.data[1] & 0x80) == 0;
    const bool redundant_ones = val.data[0] == 0xff && (val.data[1] & 0x80) != 0;
    if (redundant_zero || redundant_ones) return false;
  }
  uint64_t acc = (val.data[0] & 0x80) ? ~uint64_t{0} : 0;
  for (size_t i = 0; i < val.len; ++i) acc = (acc << 8) | val.data[i];
  out = static_cast<int64_t>(acc);
  return true;
}

inline bool str_eq(DerView s, const char* lit) {
  const size_t n = strlen(lit);
  return s.len == n && (n == 0 || memcmp(s.data, lit, n) == 0);
}

inline bool view_eq(DerView a, DerView b) {
  return a.len == b.len && (a.len == 0 || memcmp(a.data, b.data, a.len) == 0);
}

constexpr size_t kMaxDictEntries = 64;

// Walks a DER dictionary (SET of (UTF8String, value) SEQUENCE pairs). Validates framing of
// every entry and rejects duplicate keys or oversized dictionaries; returns false if malformed
// or if `fn` returns false.
template <typename Fn>
inline bool dict_walk(DerView dict, Fn&& fn) {
  DerView body;
  if (!read_exact_tlv(dict, kTagSet, body)) return false;
  DerView seen_keys[kMaxDictEntries];
  size_t seen_count = 0;
  size_t at = 0;
  while (at < body.len) {
    uint8_t entry_tag = 0;
    DerView entry_body;
    size_t entry_len = 0;
    if (!read_tlv({body.data + at, body.len - at}, entry_tag, entry_body, entry_len) ||
        entry_tag != kTagSeq)
      return false;
    uint8_t key_tag = 0, val_tag = 0;
    DerView key_str, val_body;
    size_t key_len = 0, val_len = 0;
    if (!read_tlv(entry_body, key_tag, key_str, key_len) || key_tag != kTagUtf8) return false;
    if (seen_count >= kMaxDictEntries) return false;
    for (size_t i = 0; i < seen_count; ++i)
      if (view_eq(seen_keys[i], key_str)) return false;
    seen_keys[seen_count++] = key_str;
    DerView val_slice{entry_body.data + key_len, entry_body.len - key_len};
    if (!read_tlv(val_slice, val_tag, val_body, val_len) || key_len + val_len != entry_body.len)
      return false;
    if (!fn(key_str, DerView{val_slice.data, val_len})) return false;
    at += entry_len;
  }
  return true;
}

inline bool dict_validate(DerView dict) {
  return dict_walk(dict, [](DerView, DerView) { return true; });
}

inline bool dict_find(DerView dict, const char* key, DerView& out_val) {
  bool found = false;
  out_val = {};
  const bool valid = dict_walk(dict, [&](DerView k, DerView v) {
    if (!found && str_eq(k, key)) {
      found = true;
      out_val = v;
    }
    return true;
  });
  return valid && found;
}

inline void write_tlv(std::vector<uint8_t>& out, uint8_t tag, const uint8_t* data, size_t len) {
  out.push_back(tag);
  if (len < 0x80) {
    out.push_back(static_cast<uint8_t>(len));
  } else {
    uint8_t buf[sizeof(size_t)];
    size_t n = 0;
    for (size_t tmp = len; tmp; tmp >>= 8) buf[n++] = static_cast<uint8_t>(tmp & 0xff);
    out.push_back(static_cast<uint8_t>(0x80 | n));
    while (n--) out.push_back(buf[n]);
  }
  if (len) out.insert(out.end(), data, data + len);
}

inline void write_int(std::vector<uint8_t>& out, int64_t v) {
  uint8_t buf[8];
  for (int i = 7; i >= 0; --i) {
    buf[i] = static_cast<uint8_t>(v & 0xff);
    v >>= 8;
  }
  size_t start = 0;
  while (start < 7) {
    const bool drop_zero = buf[start] == 0x00 && (buf[start + 1] & 0x80) == 0;
    const bool drop_ones = buf[start] == 0xff && (buf[start + 1] & 0x80) != 0;
    if (!drop_zero && !drop_ones) break;
    ++start;
  }
  write_tlv(out, kTagInt, buf + start, 8 - start);
}

inline void write_utf8(std::vector<uint8_t>& out, const char* s) {
  write_tlv(out, kTagUtf8, reinterpret_cast<const uint8_t*>(s), strlen(s));
}

inline void write_octet(std::vector<uint8_t>& out, const uint8_t* data, size_t len) {
  write_tlv(out, kTagOctet, data, len);
}

inline std::vector<uint8_t> make_dict_entry(const char* key, const uint8_t* val_der, size_t val_len) {
  std::vector<uint8_t> pair;
  write_utf8(pair, key);
  pair.insert(pair.end(), val_der, val_der + val_len);
  std::vector<uint8_t> seq;
  write_tlv(seq, kTagSeq, pair.data(), pair.size());
  return seq;
}

inline void write_dict(std::vector<uint8_t>& out, std::vector<std::vector<uint8_t>> entries) {
  // Canonical DER SET ordering: sort encoded SEQUENCE elements lexicographically.
  std::sort(entries.begin(), entries.end());
  std::vector<uint8_t> body;
  for (const auto& e : entries) body.insert(body.end(), e.begin(), e.end());
  write_tlv(out, kTagSet, body.data(), body.size());
}

// ---- ACL policy enforcement (passcode-backed constraints only; no biometry) ----------------

inline bool is_supported_acl_op(DerView k) {
  return str_eq(k, "dacl") || str_eq(k, "oe") || str_eq(k, "od") || str_eq(k, "odel") ||
         str_eq(k, "oc") || str_eq(k, "oa") || str_eq(k, "osgn") || str_eq(k, "ock") ||
         str_eq(k, "okd") || str_eq(k, "oke") || str_eq(k, "ovk") || str_eq(k, "oskc") ||
         str_eq(k, "oskc2") || str_eq(k, "oska") || str_eq(k, "osks") || str_eq(k, "osko") ||
         str_eq(k, "osk") || str_eq(k, "osa") || str_eq(k, "osc") || str_eq(k, "oga") ||
         str_eq(k, "oect") || str_eq(k, "oecd") || str_eq(k, "oece") || str_eq(k, "orwk") ||
         str_eq(k, "ow") || str_eq(k, "ouw");
}

// Evaluates one ACL operation entry: either a BOOLEAN grant, or a SET dictionary of
// constraints that must all hold:
//   "cup": BOOLEAN — device passcode required (true) or not (false);
//   "cpo": UTF8 policy name — DeviceOwnerAuthentication (biometrics fall back to the
//          passcode on this device) and DevicePasscode (SecAccessControl's devicePasscode
//          flag, a passcode-only requirement); WithBiometrics/WithWatch are unavailable here.
// Both passcode-backed constraints need a passcode set and the keybag unlocked; otherwise the
// entry is unsatisfied (kReturnPolicyError). "cbio" (biometry), "cob" (paired Watch) and
// "prp" (application password) are not modeled and stay unsatisfied, as do unknown keys.
// `valid` reports whether the entry is structurally a BOOLEAN or a constraint dictionary.
inline bool acl_entry_allows(DerView v, bool passcode_set, bool passcode_unlocked, bool& valid) {
  valid = true;
  bool b = false;
  if (read_bool(v, b)) return b;
  DerView body;
  if (!read_exact_tlv(v, kTagSet, body) || !dict_validate(v)) {
    valid = false;
    return false;
  }
  const bool pass_ok = passcode_set && passcode_unlocked;
  bool ok = true;
  dict_walk(v, [&](DerView k, DerView cv) {
    if (str_eq(k, "cup")) {
      bool need = false;
      if (!read_bool(cv, need)) {
        valid = false;
        return true;
      }
      if (need && !pass_ok) ok = false;
      return true;
    }
    if (str_eq(k, "cpo")) {
      bool need = false;
      if (read_bool(cv, need)) {
        if (need && !pass_ok) ok = false;
        return true;
      }
      DerView policy;
      if (read_exact_tlv(cv, kTagUtf8, policy) &&
          (str_eq(policy, "DeviceOwnerAuthentication") || str_eq(policy, "DevicePasscode"))) {
        if (!pass_ok) ok = false;
        return true;
      }
      ok = false;  // WithBiometrics / WithWatch 等：本设备不可用
      return true;
    }
    ok = false;  // cbio / cob / prp / 未知约束
    return true;
  });
  return ok;
}

// Validates a keybag protection class before use. Rejects values outside 32-bit unsigned range.
// kKeyClassAkpu (WhenPasscodeSetThisDeviceOnly) exists only once a passcode is set; on a
// passcode-less device it is reported NotFound, as before. Per Apple's documented
// accessibility of this class it is additionally available only while the device is unlocked:
// with a passcode set but the keybag locked (before the first unlock after boot, or after
// locking), access is refused with kReturnPolicyError until the keybag is unlocked again.
inline int32_t check_key_class(int64_t key_class, int32_t range_err, bool passcode_set = false,
                               bool passcode_unlocked = true) {
  if (key_class < 0 || key_class > 0xffffffffll) return range_err;
  if ((static_cast<uint32_t>(key_class) & 0x1fu) == kKeyClassAkpu) {
    if (!passcode_set) return kReturnNotFound;
    if (!passcode_unlocked) return kReturnPolicyError;
  }
  return kReturnSuccess;
}

// Extracts external data from a DER dict, rejecting conflicting "ed" and "ad" aliases.
inline bool find_external_data(DerView dict, DerView& out_ed) {
  DerView ed{}, ad{};
  const bool has_ed = dict_find(dict, "ed", ed);
  const bool has_ad = dict_find(dict, "ad", ad);
  if (has_ed && has_ad) return false;
  out_ed = has_ed ? ed : ad;
  return true;
}

// Checks whether `ed` (the external_data DER dictionary attached to a ref-key) permits `op`.
// Absent or empty `acl` is unconstrained (matching SecAccessControl's empty-ACL default).
// A non-empty `acl` must name at least one supported operation ("dacl", "oe", "od", "odel")
// whose entry is allowed (BOOLEAN true or all constraints in a dictionary satisfied); metadata
// alone (e.g. only "prp": false), unsupported operation keys, malformed entries, or unsatisfied
// constraints are refused with kReturnPolicyError. With `op == nullptr` (key creation) every
// operation entry must be allowed in the current keybag state; with an operation only the
// selected entry (or "dacl" when the operation is not named) must be allowed, while other
// entries are still validated structurally.
inline int32_t check_acl(DerView ed, const char* op, bool passcode_set = false,
                         bool passcode_unlocked = true) {
  if (!ed.data) return kReturnSuccess;
  // aks_params_set_data wraps external_data as an OCTET STRING containing the DER plist dict.
  DerView dict = ed;
  if (ed.len >= 2 && ed.data[0] == kTagOctet) {
    if (!read_exact_tlv(ed, kTagOctet, dict)) return kReturnPolicyInvalid;
    if (dict.len == 0) return kReturnSuccess;
  }
  if (!dict_validate(dict)) return kReturnPolicyInvalid;

  DerView acl;
  if (!dict_find(dict, "acl", acl)) return kReturnSuccess;
  if (!dict_validate(acl)) return kReturnPolicyInvalid;

  bool has_prp = false;
  bool has_prp_true = false;
  bool bad_prp = false;
  bool structure_bad = false;
  bool denied = false;
  bool unknown_key = false;
  size_t op_entries = 0;
  DerView op_constraint{};
  DerView dacl_constraint{};

  dict_walk(acl, [&](DerView k, DerView v) {
    if (str_eq(k, "prp")) {
      has_prp = true;
      bool req = false;
      if (!read_bool(v, req)) bad_prp = true;
      else if (req) has_prp_true = true;
      return true;
    }
    if (!is_supported_acl_op(k)) {
      unknown_key = true;
      return true;
    }
    ++op_entries;
    bool valid = true;
    const bool allowed = acl_entry_allows(v, passcode_set, passcode_unlocked, valid);
    if (!valid) structure_bad = true;
    if (op) {
      if (str_eq(k, op)) op_constraint = v;
      if (str_eq(k, "dacl")) dacl_constraint = v;
      return true;
    }
    if (!allowed) denied = true;  // 创建阶段：每个操作条目都须在当前状态下可用
    return true;
  });

  if (bad_prp) return kReturnPolicyInvalid;
  if (has_prp_true || unknown_key) return kReturnPolicyError;
  if (op_entries == 0) return has_prp ? kReturnPolicyError : kReturnSuccess;
  if (!op) {
    if (structure_bad || denied) return kReturnPolicyError;
    return kReturnSuccess;
  }
  if (structure_bad) return kReturnPolicyError;

  DerView chosen = op_constraint.data ? op_constraint : dacl_constraint;
  if (!chosen.data) return kReturnPolicyError;
  bool valid = true;
  const bool allowed = acl_entry_allows(chosen, passcode_set, passcode_unlocked, valid);
  return (valid && allowed) ? kReturnSuccess : kReturnPolicyError;
}

// ---- ref-key blob and cipher envelope helpers ----------------------------------------------

struct ParsedRefKey {
  int64_t key_class = 0;
  int64_t key_type = 0;
  uint8_t key_id[kRefKeyIdSize]{};
  DerView ed{};
  // EC ref-keys: uncompressed public point (0x04 || X || Y) and the sealed private-scalar
  // envelope (an OCTET STRING TLV) carried in rk.pub / rk.pd.
  DerView pub{};
  DerView pd{};
  bool has_rko = false;
  int64_t rko = 0;
};

inline int32_t parse_ref_key_blob(DerView blob, ParsedRefKey& parsed, bool passcode_set = false,
                                  bool passcode_unlocked = true, uint32_t akpu_epoch = 0) {
  if (!dict_validate(blob)) return kReturnDecodeError;
  DerView inner_rk;
  if (!dict_find(blob, "rk", inner_rk) || !dict_validate(inner_rk)) return kReturnDecodeError;

  DerView bc_der, kt_der, kv_der, id_der, id_bytes, kid_der, kid_bytes;
  int64_t kv = 0;
  if (!dict_find(inner_rk, "bc", bc_der) || !read_int(bc_der, parsed.key_class))
    return kReturnDecodeError;
  if (!dict_find(inner_rk, "kt", kt_der) || !read_int(kt_der, parsed.key_type))
    return kReturnDecodeError;
  if (!dict_find(inner_rk, "kv", kv_der) || !read_int(kv_der, kv) || kv != 1)
    return kReturnDecodeError;
  // Real Apple ref-key blobs name the 16-byte UUID "kid"; our legacy symmetric blobs use
  // "id" (IDRK magic + 16-byte id).  Accept both, preferring "kid" when present.
  if (dict_find(inner_rk, "kid", kid_der) && read_exact_tlv(kid_der, kTagOctet, kid_bytes) &&
      kid_bytes.len == kRefKeyIdSize) {
    memcpy(parsed.key_id, kid_bytes.data, kRefKeyIdSize);
  } else {
    if (!dict_find(inner_rk, "id", id_der) || !read_exact_tlv(id_der, kTagOctet, id_bytes) ||
        id_bytes.len != kRefKeyIdFieldSize)
      return kReturnDecodeError;
    uint32_t magic = 0;
    memcpy(&magic, id_bytes.data, 4);
    if (magic != kRefKeyMagic) return kReturnDecodeError;
    memcpy(parsed.key_id, id_bytes.data + 4, kRefKeyIdSize);
  }

  DerView rko_der;
  if (dict_find(inner_rk, "rko", rko_der)) {
    if (!read_int(rko_der, parsed.rko)) return kReturnDecodeError;
    if (parsed.rko & 0x40) return kReturnUnsupported;  // anonymous attestation unsupported
    parsed.has_rko = true;
  }

  DerView ed;
  if (!find_external_data(blob, ed)) return kReturnDecodeError;
  parsed.ed = ed;
  if (parsed.key_type != kKeyTypeSym && !is_ec_key_type(parsed.key_type))
    return kReturnUnsupported;
  if (is_ec_key_type(parsed.key_type)) {
    DerView pub_der, pd_der, pd_bytes;
    if (!dict_find(inner_rk, "pub", pub_der) ||
        !read_exact_tlv(pub_der, kTagOctet, parsed.pub))
      return kReturnDecodeError;
    // Compact P-256 public key is 32-byte x-only; accept uncompressed 65-byte blobs too.
    if (!(parsed.pub.len == 32 || (parsed.pub.len == 65 && parsed.pub.data[0] == 0x04)))
      return kReturnDecodeError;
    if (!dict_find(inner_rk, "pd", pd_der) ||
        !read_exact_tlv(pd_der, kTagOctet, pd_bytes))
      return kReturnDecodeError;
    parsed.pd = pd_der;  // full OCTET STRING TLV consumed by unseal_payload
  }
  if (const int32_t r =
          check_key_class(parsed.key_class, kReturnDecodeError, passcode_set, passcode_unlocked))
    return r;
  // akpu ref-key 与创建时的保护类密钥代次绑定：删除密码触发密钥销毁后，旧 blob 对
  // 加密与解密都失效（新 blob 携带新代次）。缺省字段按代次 0 处理以兼容旧 blob。
  if ((static_cast<uint32_t>(parsed.key_class) & 0x1fu) == kKeyClassAkpu) {
    DerView ae_der;
    int64_t ae = 0;
    if (dict_find(blob, "ae", ae_der)) {
      if (!read_int(ae_der, ae) || ae < 0 || ae > 0xffffffffll) return kReturnDecodeError;
    }
    if (static_cast<uint32_t>(ae) != akpu_epoch) return kReturnDecodeError;
  }
  return kReturnSuccess;
}

inline int32_t build_ref_key_blob(int64_t key_class, int64_t key_type, DerView ed,
                                  uint8_t key_id_out[kRefKeyIdSize], std::vector<uint8_t>& blob_out,
                                  RandomFn rng, bool passcode_set = false,
                                  bool passcode_unlocked = true, uint32_t akpu_epoch = 0) {
  if (key_type != kKeyTypeSym) return kReturnUnsupported;
  if (int32_t r = check_key_class(key_class, kReturnBadArgument, passcode_set, passcode_unlocked))
    return r;
  if (int32_t r = check_acl(ed, nullptr, passcode_set, passcode_unlocked)) return r;
  if (!rng(key_id_out, kRefKeyIdSize)) return kReturnError;

  uint8_t id_buf[kRefKeyIdFieldSize];
  memcpy(id_buf, &kRefKeyMagic, 4);
  memcpy(id_buf + 4, key_id_out, kRefKeyIdSize);

  std::vector<uint8_t> bc_der, kt_der, kv_der, id_der;
  write_int(bc_der, key_class);
  write_int(kt_der, key_type);
  write_int(kv_der, 1);  // version 1: aks_ref_key_decrypt sends ciphertext directly under "d"
  write_octet(id_der, id_buf, sizeof id_buf);

  std::vector<uint8_t> inner_rk;
  write_dict(inner_rk, {
                           make_dict_entry("bc", bc_der.data(), bc_der.size()),
                           make_dict_entry("kt", kt_der.data(), kt_der.size()),
                           make_dict_entry("kv", kv_der.data(), kv_der.size()),
                           make_dict_entry("id", id_der.data(), id_der.size()),
                       });

  std::vector<std::vector<uint8_t>> outer_entries;
  outer_entries.push_back(make_dict_entry("rk", inner_rk.data(), inner_rk.size()));
  if (ed.data) outer_entries.push_back(make_dict_entry("ed", ed.data, ed.len));
  if ((static_cast<uint32_t>(key_class) & 0x1fu) == kKeyClassAkpu) {
    std::vector<uint8_t> ae_der;
    write_int(ae_der, static_cast<int64_t>(akpu_epoch));
    outer_entries.push_back(make_dict_entry("ae", ae_der.data(), ae_der.size()));
  }

  blob_out.clear();
  write_dict(blob_out, std::move(outer_entries));
  return kReturnSuccess;
}

// ---- legacy AppleKeyStore formats (reference/upstream compatibility) ------------------------
// The reference/upstream implementation wraps class keys with AES-KW/KWP under a KEK derived
// from <root_parent>/aks.key and seals ref-key payloads with ChaCha20-Poly1305 under a subkey
// derived from that master key. Keep writing/reading those formats while aks.key exists so an
// existing Data volume and the reference build can open the same keybag and keychain entries.
inline void derive_wrap_kek(const uint8_t master_key[kMasterKeySize], int32_t keybag_handle,
                            uint32_t key_class, uint8_t kek_out[32]) {
  static constexpr char kLabel[] = "idroid-aks-wrap-v1";
  uint8_t msg[sizeof(kLabel) - 1 + 8];
  memcpy(msg, kLabel, sizeof(kLabel) - 1);
  crypto::store_le32(msg + sizeof(kLabel) - 1, static_cast<uint32_t>(keybag_handle));
  crypto::store_le32(msg + sizeof(kLabel) - 1 + 4, key_class);
  crypto::hmac_sha256(master_key, kMasterKeySize, msg, sizeof msg, kek_out);
}

inline int32_t legacy_wrap_key(int32_t keybag_handle, uint32_t key_class, const uint8_t* key,
                               size_t key_len, std::vector<uint8_t>& out,
                               const uint8_t* master_key = nullptr) {
  out.clear();
  if (!key || key_len == 0 || key_len > 64) return kReturnBadArgument;
  const uint8_t* mk = active_master_key(master_key);
  if (!mk) return kReturnError;
  uint8_t kek[32];
  derive_wrap_kek(mk, keybag_handle, key_class, kek);
  const bool ok = (key_len >= 16 && (key_len % 8) == 0)
                      ? crypto::aes256_kw_wrap(kek, key, key_len, out)
                      : crypto::aes256_kwp_wrap(kek, key, key_len, out);
  crypto::secure_zero(kek, sizeof kek);
  return ok ? kReturnSuccess : kReturnError;
}

inline int32_t legacy_unwrap_key(int32_t keybag_handle, uint32_t key_class,
                                 const uint8_t* wrapped, size_t wrapped_len,
                                 std::vector<uint8_t>& out,
                                 const uint8_t* master_key = nullptr) {
  out.clear();
  if (!wrapped || wrapped_len == 0 || wrapped_len > 72) return kReturnBadArgument;
  if (const uint8_t* mk = active_master_key(master_key)) {
    uint8_t kek[32];
    derive_wrap_kek(mk, keybag_handle, key_class, kek);
    bool ok = false;
    if (wrapped_len >= 24 && (wrapped_len % 8) == 0)
      ok = crypto::aes256_kw_unwrap(kek, wrapped, wrapped_len, out);
    if (!ok && wrapped_len >= 16 && (wrapped_len % 8) == 0)
      ok = crypto::aes256_kwp_unwrap(kek, wrapped, wrapped_len, out);
    crypto::secure_zero(kek, sizeof kek);
    if (ok && out.size() <= 64) return kReturnSuccess;
    out.clear();
  }
  return kReturnBadArgument;
}

inline void derive_ref_key(const uint8_t master_key[kMasterKeySize], int32_t keybag_handle,
                           uint32_t key_class, const uint8_t key_id[kRefKeyIdSize],
                           uint8_t subkey_out[32]) {
  static constexpr char kLabel[] = "idroid-aks-refkey-v1";
  uint8_t msg[sizeof(kLabel) - 1 + 8 + kRefKeyIdSize];
  memcpy(msg, kLabel, sizeof(kLabel) - 1);
  crypto::store_le32(msg + sizeof(kLabel) - 1, static_cast<uint32_t>(keybag_handle));
  crypto::store_le32(msg + sizeof(kLabel) - 1 + 4, key_class);
  memcpy(msg + sizeof(kLabel) - 1 + 8, key_id, kRefKeyIdSize);
  crypto::hmac_sha256(master_key, kMasterKeySize, msg, sizeof msg, subkey_out);
}

inline std::vector<uint8_t> build_ref_aad(int32_t keybag_handle, uint32_t key_class,
                                          const uint8_t key_id[kRefKeyIdSize], DerView ed) {
  std::vector<uint8_t> aad(4 + 4 + 4 + kRefKeyIdSize + 4 + ed.len);
  crypto::store_le32(aad.data() + 0, kRefCipherMagic);
  crypto::store_le32(aad.data() + 4, static_cast<uint32_t>(keybag_handle));
  crypto::store_le32(aad.data() + 8, key_class);
  memcpy(aad.data() + 12, key_id, kRefKeyIdSize);
  crypto::store_le32(aad.data() + 12 + kRefKeyIdSize, static_cast<uint32_t>(ed.len));
  if (ed.len) memcpy(aad.data() + 16 + kRefKeyIdSize, ed.data, ed.len);
  return aad;
}

inline uint32_t epoch_key_class(int64_t key_class, uint32_t akpu_epoch) {
  if ((static_cast<uint32_t>(key_class) & 0x1fu) == kKeyClassAkpu && akpu_epoch)
    return static_cast<uint32_t>(key_class) ^ (akpu_epoch * 0x9e3779b9u);
  return static_cast<uint32_t>(key_class);
}

inline int32_t seal_payload(const sep::RootKeys& root, int32_t keybag_handle, int64_t key_class,
                            const uint8_t key_id[kRefKeyIdSize], DerView ed, DerView plain,
                            std::vector<uint8_t>& cipher_der, RandomFn rng = default_random,
                            uint32_t akpu_epoch = 0) {
  cipher_der.clear();
  if (const uint8_t* mk = active_master_key(nullptr)) {
    uint8_t nonce[kRefNonceSize];
    if (!rng(nonce, sizeof nonce)) return kReturnError;
    const uint32_t cls32 = static_cast<uint32_t>(key_class);
    uint8_t subkey[32];
    derive_ref_key(mk, keybag_handle, cls32, key_id, subkey);
    const std::vector<uint8_t> aad = build_ref_aad(keybag_handle, cls32, key_id, ed);
    std::vector<uint8_t> env(kCipherOverhead + plain.len);
    crypto::store_le32(env.data() + 0, kRefCipherMagic);
    crypto::store_le32(env.data() + 4, cls32);
    memcpy(env.data() + 8, key_id, kRefKeyIdSize);
    memcpy(env.data() + 8 + kRefKeyIdSize, nonce, kRefNonceSize);
    uint8_t* ct_dst = env.data() + kCipherHeaderSize;
    uint8_t* tag_dst = env.data() + kCipherHeaderSize + plain.len;
    crypto::chacha20_poly1305_seal(subkey, nonce, aad.data(), aad.size(), plain.data, plain.len,
                                   ct_dst, tag_dst);
    crypto::secure_zero(subkey, sizeof subkey);
    write_octet(cipher_der, env.data(), env.size());
    return kReturnSuccess;
  }
  std::vector<uint8_t> bound(kRefKeyIdSize + plain.len);
  memcpy(bound.data(), key_id, kRefKeyIdSize);
  if (plain.len) memcpy(bound.data() + kRefKeyIdSize, plain.data, plain.len);
  sep::Drbg unused;
  std::vector<uint8_t> sealed;
  sep::seal(root, epoch_key_class(key_class, akpu_epoch), bound.data(), bound.size(), unused,
            sealed);
  write_octet(cipher_der, sealed.data(), sealed.size());
  return kReturnSuccess;
}

// Kept for existing host tests and callers that seal with the default handle and no ACL.
inline void seal_payload(const sep::RootKeys& root, int64_t key_class,
                         const uint8_t key_id[kRefKeyIdSize], DerView plain,
                         std::vector<uint8_t>& cipher_der, uint32_t akpu_epoch = 0) {
  (void)seal_payload(root, 0, key_class, key_id, DerView{}, plain, cipher_der, default_random,
                     akpu_epoch);
}

inline int32_t unseal_payload(const sep::RootKeys& root, int32_t keybag_handle,
                              const ParsedRefKey& rk, DerView cipher_der,
                              std::vector<uint8_t>& plain_der, uint32_t akpu_epoch = 0) {
  DerView env;
  if (!read_exact_tlv(cipher_der, kTagOctet, env) || env.len < 4) return kReturnDecodeError;
  const uint32_t magic = crypto::load_le32(env.data);
  if (magic == sep::kSealedMagic) {
    std::vector<uint8_t> bound;
    const int32_t r = sep::unseal(root, epoch_key_class(rk.key_class, akpu_epoch), env.data,
                                  env.len, bound);
    if (r != sep::kOk || bound.size() < kRefKeyIdSize ||
        memcmp(bound.data(), rk.key_id, kRefKeyIdSize) != 0)
      return kReturnDecodeError;
    plain_der.clear();
    write_octet(plain_der, bound.data() + kRefKeyIdSize, bound.size() - kRefKeyIdSize);
    return kReturnSuccess;
  }
  if (magic == kRefCipherMagic) {
    if (env.len < kCipherOverhead) return kReturnDecodeError;
    const uint32_t cls32 = crypto::load_le32(env.data + 4);
    if (cls32 != static_cast<uint32_t>(rk.key_class) ||
        memcmp(env.data + 8, rk.key_id, kRefKeyIdSize) != 0)
      return kReturnDecodeError;
    const uint8_t* mk = active_master_key(nullptr);
    if (!mk) return kReturnError;
    const uint8_t* nonce = env.data + 8 + kRefKeyIdSize;
    const size_t plain_len = env.len - kCipherOverhead;
    const uint8_t* ct = env.data + kCipherHeaderSize;
    const uint8_t* tag = ct + plain_len;
    uint8_t subkey[32];
    derive_ref_key(mk, keybag_handle, cls32, rk.key_id, subkey);
    const std::vector<uint8_t> aad = build_ref_aad(keybag_handle, cls32, rk.key_id, rk.ed);
    std::vector<uint8_t> plain(plain_len);
    const bool ok = crypto::chacha20_poly1305_open(subkey, nonce, aad.data(), aad.size(), ct,
                                                   plain_len, tag, plain.data());
    crypto::secure_zero(subkey, sizeof subkey);
    if (!ok) {
      crypto::secure_zero(plain.data(), plain.size());
      return kReturnDecodeError;
    }
    plain_der.clear();
    write_octet(plain_der, plain.data(), plain.size());
    crypto::secure_zero(plain.data(), plain.size());
    return kReturnSuccess;
  }
  if (magic != kLegacyCipherMagic || env.len < kLegacyCipherHeaderSize)
    return kReturnDecodeError;
  const uint32_t cls32 = crypto::load_le32(env.data + 4);
  if (cls32 != static_cast<uint32_t>(rk.key_class) ||
      memcmp(env.data + 8, rk.key_id, kRefKeyIdSize) != 0)
    return kReturnDecodeError;
  plain_der.clear();
  write_octet(plain_der, env.data + kLegacyCipherHeaderSize, env.len - kLegacyCipherHeaderSize);
  return kReturnSuccess;
}

// ---- software EC (P-256) reference-key helpers ---------------------------------------------
// EC ref-key blobs keep the same "IDRK" key id and kv=1 framing as symmetric blobs and add
// rk.pub (65-byte uncompressed point) and rk.pd (the sealed 32-byte private scalar).  The
// private scalar is sealed with the same SEP / ChaCha20 envelope as other payloads, bound to
// the key id, protection class and external data, so existing keybag semantics still apply.

inline void ec_build_ref_key_blob_from_material(int64_t key_class, int64_t key_type, DerView ed,
                                                const uint8_t key_id[kRefKeyIdSize],
                                                const uint8_t pub65[65],
                                                const std::vector<uint8_t>& cipher_der,
                                                std::vector<uint8_t>& blob_out,
                                                uint32_t akpu_epoch = 0, bool has_rko = false,
                                                int64_t rko = 0) {
  std::vector<uint8_t> bc_der, kt_der, kv_der, kid_der, pub_der;
  write_int(bc_der, key_class);
  write_int(kt_der, key_type);
  write_int(kv_der, 1);
  write_octet(kid_der, key_id, kRefKeyIdSize);
  write_octet(pub_der, pub65 + 1, 32);  // compact x-only public key (implicit even-y prefix)

  std::vector<std::vector<uint8_t>> inner_entries;
  inner_entries.push_back(make_dict_entry("bc", bc_der.data(), bc_der.size()));
  inner_entries.push_back(make_dict_entry("kt", kt_der.data(), kt_der.size()));
  inner_entries.push_back(make_dict_entry("kv", kv_der.data(), kv_der.size()));
  inner_entries.push_back(make_dict_entry("kid", kid_der.data(), kid_der.size()));
  inner_entries.push_back(make_dict_entry("pub", pub_der.data(), pub_der.size()));
  inner_entries.push_back(make_dict_entry("pd", cipher_der.data(), cipher_der.size()));
  if (has_rko) {
    std::vector<uint8_t> rko_der;
    write_int(rko_der, rko);
    inner_entries.push_back(make_dict_entry("rko", rko_der.data(), rko_der.size()));
  }
  std::vector<uint8_t> inner_rk;
  write_dict(inner_rk, std::move(inner_entries));

  std::vector<std::vector<uint8_t>> outer_entries;
  outer_entries.push_back(make_dict_entry("rk", inner_rk.data(), inner_rk.size()));
  if (ed.data) outer_entries.push_back(make_dict_entry("ed", ed.data, ed.len));
  if ((static_cast<uint32_t>(key_class) & 0x1fu) == kKeyClassAkpu) {
    std::vector<uint8_t> ae_der;
    write_int(ae_der, static_cast<int64_t>(akpu_epoch));
    outer_entries.push_back(make_dict_entry("ae", ae_der.data(), ae_der.size()));
  }
  blob_out.clear();
  write_dict(blob_out, std::move(outer_entries));
}

inline int32_t ec_build_ref_key_blob(const sep::RootKeys& root, int32_t keybag_handle,
                                     int64_t key_class, int64_t key_type, DerView ed,
                                     uint8_t key_id_out[kRefKeyIdSize],
                                     std::vector<uint8_t>& blob_out, RandomFn rng,
                                     bool passcode_set = false, bool passcode_unlocked = true,
                                     uint32_t akpu_epoch = 0, bool has_rko = false,
                                     int64_t rko = 0) {
  if (!is_ec_key_type(key_type)) return kReturnUnsupported;
  if (int32_t r = check_key_class(key_class, kReturnBadArgument, passcode_set, passcode_unlocked))
    return r;
  if (int32_t r = check_acl(ed, nullptr, passcode_set, passcode_unlocked)) return r;

  ec::Fp f;
  f.init();
  ec::U256 d{};
  uint8_t pub65[65];
  if (!ec::keygen(ec::p256_order(), f, rng, d, pub65)) return kReturnError;
  if (!rng(key_id_out, kRefKeyIdSize)) {
    crypto::secure_zero(&d, sizeof d);
    return kReturnError;
  }

  uint8_t priv_be[32];
  ec::to_be(d, priv_be);
  crypto::secure_zero(&d, sizeof d);

  std::vector<uint8_t> cipher_der;
  const int32_t sr =
      seal_payload(root, keybag_handle, key_class, key_id_out, ed,
                   DerView{priv_be, sizeof priv_be}, cipher_der, rng, akpu_epoch);
  crypto::secure_zero(priv_be, sizeof priv_be);
  if (sr) return sr;

  ec_build_ref_key_blob_from_material(key_class, key_type, ed, key_id_out, pub65, cipher_der,
                                      blob_out, akpu_epoch, has_rko, rko);
  return kReturnSuccess;
}

inline int32_t ec_private_scalar(const sep::RootKeys& root, int32_t keybag_handle,
                                 const ParsedRefKey& rk, uint32_t akpu_epoch, ec::U256& d) {
  if (!rk.pd.data) return kReturnDecodeError;
  std::vector<uint8_t> plain_der;
  const int32_t r = unseal_payload(root, keybag_handle, rk, rk.pd, plain_der, akpu_epoch);
  if (r) return r;
  DerView scalar;
  const bool ok = read_exact_tlv(DerView{plain_der.data(), plain_der.size()}, kTagOctet, scalar) &&
                  scalar.len == 32;
  if (ok) d = ec::from_be(scalar.data, 32);
  if (!plain_der.empty()) crypto::secure_zero(plain_der.data(), plain_der.size());
  if (!ok || ec::is_zero(d)) return kReturnDecodeError;
  return kReturnSuccess;
}

inline bool ec_public_from_scalar(const ec::U256& d, uint8_t pub65[65]) {
  ec::Fp f;
  f.init();
  return ec::public_key_from_scalar(f, d, pub65);
}

// SEP 侧 ref-key 吊销接口（由 iokit 层经 sks 端点桥接到 Enclave 的持久化墓碑环）。
// 返回 kReturnSuccess 表示允许，kReturnNotFound 表示该 key id 已被吊销。
struct RefKeyRegistry {
  virtual ~RefKeyRegistry() = default;
  virtual int32_t register_key(const uint8_t id[kRefKeyIdSize]) = 0;
  virtual int32_t check_key(const uint8_t id[kRefKeyIdSize]) = 0;
  virtual int32_t revoke_key(const uint8_t id[kRefKeyIdSize]) = 0;
};
// An operation name as it can be logged: the bytes come from the request, so only printable
// ASCII is kept, and a long one is cut. A guest that sends a newline in the name cannot then
// forge a line in the kernel log.
inline std::string printable_op(const std::string& op) {
  std::string out;
  for (char c : op) {
    if (out.size() == 16) {
      out += "...";
      break;
    }
    out += (c >= 0x20 && c < 0x7f) ? c : '?';
  }
  return out;
}

// Handles AppleKeyStore selector 43 (0x2b): input is a DER dictionary carrying operation "o"
// and operation parameters; output is written to `out`. `root` is the SEP device root that
// authenticates ref-key ciphertexts. When `registry` is non-null, created keys are admitted,
// encrypted/decrypted keys must not be revoked, and "odel" revokes the key id durably.
inline int32_t ref_key_method(const sep::RootKeys& root, int32_t keybag_handle,
                              const uint8_t* req_in, size_t in_len,
                              std::vector<uint8_t>& out, RandomFn rng = default_random,
                              bool passcode_set = false, bool passcode_unlocked = true,
                              RefKeyRegistry* registry = nullptr, uint32_t akpu_epoch = 0,
                              std::string* unsupported_op = nullptr,
                              std::string* request_op = nullptr) {
  out.clear();
  const DerView req{req_in, in_len};
  if (!dict_validate(req)) return kReturnBadArgument;

  DerView op_der, op_str;
  if (!dict_find(req, "o", op_der) || !read_exact_tlv(op_der, kTagUtf8, op_str))
    return kReturnBadArgument;
  if (request_op)
    request_op->assign(reinterpret_cast<const char*>(op_str.data), op_str.len);

  // Key signing-key selection (akd "osko"): sko=1 (system key operate), skt=1/2
  // (sym / EC key type) is satisfied by the software key store with an empty reply.
  if (str_eq(op_str, "osko")) {
    DerView sko_der, skt_der;
    int64_t sko = 0, skt = 0;
    if (!dict_find(req, "sko", sko_der) || !read_int(sko_der, sko))
      return kReturnBadArgument;
    if (!dict_find(req, "skt", skt_der) || !read_int(skt_der, skt))
      return kReturnBadArgument;
    if (sko == 1 && (skt == 1 || skt == 2)) return kReturnSuccess;
    return kReturnUnsupported;
  }

  if (str_eq(op_str, "oc")) {
    DerView bc_der, kt_der, ed_der;
    int64_t key_class = 0, key_type = 0;
    if (!dict_find(req, "bc", bc_der) || !read_int(bc_der, key_class)) return kReturnBadArgument;
    if (!dict_find(req, "kt", kt_der) || !read_int(kt_der, key_type)) return kReturnBadArgument;
    if (!find_external_data(req, ed_der)) return kReturnBadArgument;
    bool has_rko = false;
    int64_t rko = 0;
    {
      DerView rko_der;
      if (dict_find(req, "rko", rko_der)) {
        if (!read_int(rko_der, rko)) return kReturnBadArgument;
        if (rko & 0x40) return kReturnUnsupported;
        has_rko = true;
      }
    }
    uint8_t key_id[kRefKeyIdSize];
    int32_t r = kReturnUnsupported;
    if (is_ec_key_type(key_type)) {
      r = ec_build_ref_key_blob(root, keybag_handle, key_class, key_type, ed_der, key_id, out,
                                rng, passcode_set, passcode_unlocked, akpu_epoch, has_rko, rko);
    } else {
      r = build_ref_key_blob(key_class, key_type, ed_der, key_id, out, rng, passcode_set,
                             passcode_unlocked, akpu_epoch);
    }
    if (r) return r;
    if (registry) {
      const int32_t rr = registry->register_key(key_id);
      if (rr) { out.clear(); return rr; }
    }
    return kReturnSuccess;
  }

  // SecAccessControl names encrypt/wrap with kAKSKeyOpEncrypt ("oe") and decrypt/unwrap with
  // kAKSKeyOpDecrypt ("od"), so wrap/unwrap check the corresponding "oe"/"od" ACL entry.
  if (str_eq(op_str, "oe") || str_eq(op_str, "ow")) {
    DerView rk_der, data_der, plain;
    if (!dict_find(req, "rk", rk_der) || !dict_find(req, "d", data_der) ||
        !read_exact_tlv(data_der, kTagOctet, plain))
      return kReturnBadArgument;
    ParsedRefKey rk;
    if (int32_t r = parse_ref_key_blob(rk_der, rk, passcode_set, passcode_unlocked, akpu_epoch))
      return r;
    if (rk.key_type != kKeyTypeSym) return kReturnUnsupported;
    if (registry) {
      if (const int32_t rr = registry->check_key(rk.key_id)) return rr;
    }
    if (int32_t r = check_acl(rk.ed, "oe", passcode_set, passcode_unlocked)) return r;
    return seal_payload(root, keybag_handle, rk.key_class, rk.key_id, rk.ed, plain, out, rng,
                        akpu_epoch);
    return kReturnSuccess;
  }

  if (str_eq(op_str, "od") || str_eq(op_str, "ouw")) {
    DerView rk_der, data_der;
    if (!dict_find(req, "rk", rk_der) || !dict_find(req, "d", data_der)) return kReturnBadArgument;
    ParsedRefKey rk;
    if (int32_t r = parse_ref_key_blob(rk_der, rk, passcode_set, passcode_unlocked, akpu_epoch))
      return r;
    if (rk.key_type != kKeyTypeSym) return kReturnUnsupported;
    if (registry) {
      if (const int32_t rr = registry->check_key(rk.key_id)) return rr;
    }
    if (int32_t r = check_acl(rk.ed, "od", passcode_set, passcode_unlocked)) return r;
    return unseal_payload(root, keybag_handle, rk, data_der, out, akpu_epoch);
  }

  if (str_eq(op_str, "ocwe") || str_eq(op_str, "ocww")) {
    DerView bc_der, kt_der, data_der, plain, ed_der;
    int64_t key_class = 0, key_type = 0;
    if (!dict_find(req, "bc", bc_der) || !read_int(bc_der, key_class)) return kReturnBadArgument;
    if (!dict_find(req, "kt", kt_der) || !read_int(kt_der, key_type)) return kReturnBadArgument;
    if (!dict_find(req, "d", data_der) || !read_exact_tlv(data_der, kTagOctet, plain))
      return kReturnBadArgument;
    if (!find_external_data(req, ed_der)) return kReturnBadArgument;
    // Reject unsupported key types before ACL/RNG checks so kReturnUnsupported wins consistently.
    if (key_type != kKeyTypeSym) return kReturnUnsupported;
    if (int32_t r = check_acl(ed_der, "oe", passcode_set, passcode_unlocked)) return r;

    uint8_t key_id[kRefKeyIdSize];
    std::vector<uint8_t> blob_der, cipher_der;
    if (int32_t r = build_ref_key_blob(key_class, key_type, ed_der, key_id, blob_der, rng,
                                       passcode_set, passcode_unlocked, akpu_epoch))
      return r;
    if (registry) {
      if (const int32_t rr = registry->register_key(key_id)) return rr;
    }
    if (const int32_t sr = seal_payload(root, keybag_handle, key_class, key_id, ed_der, plain,
                                        cipher_der, rng, akpu_epoch))
      return sr;

    // aks_ref_key_create_and_{encrypt,wrap} expects a SEQUENCE of two OCTET STRINGs:
    // [0] ciphertext DER, [1] ref-key blob DER.
    std::vector<uint8_t> body;
    write_octet(body, cipher_der.data(), cipher_der.size());
    write_octet(body, blob_der.data(), blob_der.size());
    write_tlv(out, kTagSeq, body.data(), body.size());
    return kReturnSuccess;
  }

  // Delete: validates the blob, protection class, and delete ACL, then revokes the key id in
  // the SEP registry (when present) so the old blob and ciphertexts stop working everywhere.
  if (str_eq(op_str, "odel")) {
    DerView rk_der;
    if (!dict_find(req, "rk", rk_der)) return kReturnBadArgument;
    ParsedRefKey rk;
    if (int32_t r = parse_ref_key_blob(rk_der, rk, passcode_set, passcode_unlocked, akpu_epoch))
      return r;
    if (int32_t r = check_acl(rk.ed, "odel", passcode_set, passcode_unlocked)) return r;
    if (registry) return registry->revoke_key(rk.key_id);
    return kReturnSuccess;
  }

  // ECDSA signing over a caller-supplied digest: input { o:"osgn", rk, d:OCTET(digest) },
  // output OCTET STRING wrapping the DER-encoded SEQ { r, s }.
  if (str_eq(op_str, "osgn")) {
    DerView rk_der, data_der, digest;
    if (!dict_find(req, "rk", rk_der) || !dict_find(req, "d", data_der) ||
        !read_exact_tlv(data_der, kTagOctet, digest))
      return kReturnBadArgument;
    if (digest.len == 0 || digest.len > 128) return kReturnBadArgument;
    ParsedRefKey rk;
    if (int32_t r = parse_ref_key_blob(rk_der, rk, passcode_set, passcode_unlocked, akpu_epoch))
      return r;
    if (!is_ec_key_type(rk.key_type)) return kReturnUnsupported;
    if (registry) {
      if (const int32_t rr = registry->check_key(rk.key_id)) return rr;
    }
    if (int32_t r = check_acl(rk.ed, "osgn", passcode_set, passcode_unlocked)) return r;
    ec::U256 d{};
    if (int32_t r = ec_private_scalar(root, keybag_handle, rk, akpu_epoch, d)) return r;
    ec::Fp f;
    f.init();
    std::vector<uint8_t> sig;
    const bool ok =
        ec::sign_digest(ec::p256_order(), f, d, digest.data, digest.len, rng, sig);
    crypto::secure_zero(&d, sizeof d);
    if (!ok) return kReturnError;
    write_octet(out, sig.data(), sig.size());
    return kReturnSuccess;
  }

  // ECDH shared secret: input { o:"ock", rk, pub:OCTET(peer point) }, output OCTET STRING(32).
  if (str_eq(op_str, "ock")) {
    DerView rk_der, pub_der, peer;
    if (!dict_find(req, "rk", rk_der) || !dict_find(req, "pub", pub_der) ||
        !read_exact_tlv(pub_der, kTagOctet, peer))
      return kReturnBadArgument;
    ParsedRefKey rk;
    if (int32_t r = parse_ref_key_blob(rk_der, rk, passcode_set, passcode_unlocked, akpu_epoch))
      return r;
    if (!is_ec_key_type(rk.key_type)) return kReturnUnsupported;
    if (registry) {
      if (const int32_t rr = registry->check_key(rk.key_id)) return rr;
    }
    if (int32_t r = check_acl(rk.ed, "ock", passcode_set, passcode_unlocked)) return r;
    ec::U256 d{};
    if (int32_t r = ec_private_scalar(root, keybag_handle, rk, akpu_epoch, d)) return r;
    ec::Fp f;
    f.init();
    uint8_t shared[32];
    const bool ok = ec::ecdh(f, d, peer.data, peer.len, shared);
    crypto::secure_zero(&d, sizeof d);
    if (!ok) return kReturnBadArgument;
    write_octet(out, shared, sizeof shared);
    crypto::secure_zero(shared, sizeof shared);
    return kReturnSuccess;
  }

  // Verify that the sealed private scalar matches the public point in the blob.
  if (str_eq(op_str, "ovk")) {
    DerView rk_der;
    if (!dict_find(req, "rk", rk_der)) return kReturnBadArgument;
    ParsedRefKey rk;
    if (int32_t r = parse_ref_key_blob(rk_der, rk, passcode_set, passcode_unlocked, akpu_epoch))
      return r;
    if (!is_ec_key_type(rk.key_type)) return kReturnUnsupported;
    if (int32_t r = check_acl(rk.ed, "ovk", passcode_set, passcode_unlocked)) return r;
    ec::U256 d{};
    if (int32_t r = ec_private_scalar(root, keybag_handle, rk, akpu_epoch, d)) return r;
    uint8_t pub65[65];
    const bool ok = ec_public_from_scalar(d, pub65);
    crypto::secure_zero(&d, sizeof d);
    const bool match =
        ok && ((rk.pub.len == 32 && memcmp(pub65 + 1, rk.pub.data, 32) == 0) ||
               (rk.pub.len == 65 && memcmp(pub65, rk.pub.data, 65) == 0));
    if (!match) return kReturnDecodeError;
    return kReturnSuccess;
  }

  // Change the protection class of an EC ref-key, re-sealing the private scalar under the
  // new class while preserving key id, type, ACL and public point.
  if (str_eq(op_str, "oskc")) {
    DerView rk_der, bc_der;
    int64_t new_class = 0;
    if (!dict_find(req, "rk", rk_der) || !dict_find(req, "bc", bc_der) ||
        !read_int(bc_der, new_class))
      return kReturnBadArgument;
    ParsedRefKey rk;
    if (int32_t r = parse_ref_key_blob(rk_der, rk, passcode_set, passcode_unlocked, akpu_epoch))
      return r;
    if (!is_ec_key_type(rk.key_type)) return kReturnUnsupported;
    if (int32_t r = check_key_class(new_class, kReturnBadArgument, passcode_set, passcode_unlocked))
      return r;
    if (int32_t r = check_acl(rk.ed, "oskc", passcode_set, passcode_unlocked)) return r;
    ec::U256 d{};
    if (int32_t r = ec_private_scalar(root, keybag_handle, rk, akpu_epoch, d)) return r;
    uint8_t pub65[65];
    const bool pub_ok = ec_public_from_scalar(d, pub65);
    const bool match =
        pub_ok && ((rk.pub.len == 32 && memcmp(pub65 + 1, rk.pub.data, 32) == 0) ||
                   (rk.pub.len == 65 && memcmp(pub65, rk.pub.data, 65) == 0));
    if (!match) {
      crypto::secure_zero(&d, sizeof d);
      return kReturnDecodeError;
    }
    uint8_t priv_be[32];
    ec::to_be(d, priv_be);
    crypto::secure_zero(&d, sizeof d);
    std::vector<uint8_t> cipher_der;
    const int32_t sr =
        seal_payload(root, keybag_handle, new_class, rk.key_id, rk.ed,
                     DerView{priv_be, sizeof priv_be}, cipher_der, rng, akpu_epoch);
    crypto::secure_zero(priv_be, sizeof priv_be);
    if (sr) return sr;
    ec_build_ref_key_blob_from_material(new_class, rk.key_type, rk.ed, rk.key_id, pub65,
                                        cipher_der, out, akpu_epoch, rk.has_rko, rk.rko);
    return kReturnSuccess;
  }

  if (unsupported_op)
    unsupported_op->assign(reinterpret_cast<const char*>(op_str.data), op_str.len);
  return kReturnUnsupported;
}

}  // namespace idroid::aks
